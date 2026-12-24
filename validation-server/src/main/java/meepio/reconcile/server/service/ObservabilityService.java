package meepio.reconcile.server.service;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.model.Models.*;
import meepio.reconcile.api.model.ObservabilityModels.*;
import meepio.reconcile.api.model.StatisticsModels.*;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.server.monitoring.PlatformMetrics.Operation;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.mapper.ObservabilityMapper;
import meepio.reconcile.store.mapper.StatisticsMapper;
import meepio.reconcile.store.repository.RelationalStore;
import meepio.reconcile.web.security.RoleAuthorization;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

/** 在线结果查询与分析。只使用现有事实表，不改变执行链路，不创建客户端消息表。 */
public final class ObservabilityService {
  /** 单次统计实例上限，超限要求缩小时间窗；TODO OBS-01 用异步聚合替代大流量在线扫描。 */
  public static final int MAX_CASES = 5000;
  /** 异常规则投影上限，防止一个场景规则过多挤占内存。 */
  public static final int MAX_FAILURES = 20000;
  /** 最长在线时间跨度，单位毫秒。 */
  private static final long MAX_WINDOW = 7L * 24 * 60 * 60 * 1000;
  /** 小时聚合桶宽度，单位毫秒。 */
  private static final long HOUR_MS = 3600000L;
  /** 覆盖率数据侧投影上限；5000 实例最多允许 16 侧，另留容量边界。 */
  private static final int MAX_SIDE_SAMPLES = 100000;
  /** 只读事务和 Mapper 所属数据源。 */
  private final Database db;
  /** 复用现有实例读取授权。 */
  private final ValidationService service;
  /** 在线精确分析并发槽；复杂筛选和超大窗口会回退到该路径。 */
  private final Semaphore analysisSlots;
  /** 小时聚合查询并发槽；与在线分析隔离，避免看板请求互相挤占。 */
  private final Semaphore statisticsSlots;

  /** 兼容手工装配和既有测试；使用默认并发配置。 */
  public ObservabilityService(
      @Qualifier("platformDatabase") Database db, ValidationService service) {
    this(db, service, new ObservabilityProperties());
  }

  /** 构造只读服务并应用部署配置；Spring装配优先使用该构造方法。 */
  @Autowired
  public ObservabilityService(
      @Qualifier("platformDatabase") Database db,
      ValidationService service,
      ObservabilityProperties properties) {
    properties.validate();
    this.db = db;
    this.service = service;
    this.analysisSlots = new Semaphore(properties.getAnalysisConcurrency());
    this.statisticsSlots = new Semaphore(properties.getStatisticsConcurrency());
  }

  /** 查询有权限的一页实例；按二元游标翻页，避免 OFFSET 和额外 COUNT。 */
  public Page list(String principal, Query input) {
    return service
        .operationalMetrics()
        .measure(Operation.RESULT_LIST, () -> listInternal(principal, input));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Page listInternal(String principal, Query input) {
    Query q = validate(principal, input);
    return db.read(
        c -> {
          List<CaseRow> rows =
              db.mapper(ObservabilityMapper.class).cases(dataPrincipal(principal), q, q.limit + 1);
          Page page = new Page();
          boolean more = rows.size() > q.limit;
          page.rows.addAll(rows.subList(0, Math.min(q.limit, rows.size())));
          if (more) {
            CaseRow last = page.rows.get(page.rows.size() - 1);
            page.beforeCreatedAt = last.createdAt;
            page.beforeCaseId = last.caseId;
          }
          return page;
        });
  }

  /** 同一只读事务中加载各侧数据、实际/预期结果、处理历史和权限。 */
  public Detail detail(String principal, String caseId) {
    return service
        .operationalMetrics()
        .measure(Operation.RESULT_DETAIL, () -> detailInternal(principal, caseId));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Detail detailInternal(String principal, String caseId) {
    require(principal != null && !principal.trim().isEmpty(), "缺少认证主体");
    require(caseId != null && caseId.matches("[a-f0-9]{64}"), "实例标识格式错误");
    return db.read(
        c -> {
          RelationalStore store = new RelationalStore(db);
          CaseView cv = store.loadCase(caseId, false);
          if (cv == null) throw new ProtocolException(404, "实例不存在");
          service.authorizeRead(principal, cv);
          Detail detail = new Detail();
          detail.instance = cv;
          detail.summary = db.mapper(ObservabilityMapper.class).summary(caseId);
          detail.finding = store.finding(caseId);
          detail.canHandle = RoleAuthorization.canHandleData(principal, cv.appId);
          return detail;
        });
  }

  /** 对同一授权集合计算精确统计，容量超限不返回截断统计，不读取证据大字段。 */
  public Overview overview(String principal, Query input) {
    return service
        .operationalMetrics()
        .measure(Operation.RESULT_ANALYSIS, () -> overviewInternal(principal, input));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Overview overviewInternal(String principal, Query input) {
    Query q = validate(principal, input);
    q.beforeCreatedAt = null;
    q.beforeCaseId = null;
    if (!analysisSlots.tryAcquire()) throw new ProtocolException(429, "分析查询繁忙，请稍后重试");
    try {
      return db.read(
          c -> {
            ObservabilityMapper mapper = db.mapper(ObservabilityMapper.class);
            List<CaseRow> rows = mapper.cases(dataPrincipal(principal), q, MAX_CASES + 1);
            if (rows.size() > MAX_CASES)
              throw new ProtocolException(422, "时间窗内实例超过 5000 条，请缩小时间范围或增加筛选条件");
            Overview o = new Overview();
            o.generatedAt = System.currentTimeMillis();
            o.statisticsSource = "PRECISE";
            o.statisticsReady = true;
            o.readyThrough = q.toAt - 1L;
            o.fromAt = q.fromAt;
            o.toAt = q.toAt;
            o.requestedFromAt = q.fromAt;
            o.requestedToAt = q.toAt;
            o.total = rows.size();
            long width = Math.max(1, (q.toAt - q.fromAt + 23) / 24);
            for (long start = q.fromAt; start < q.toAt; start += width) {
              Bucket b = new Bucket();
              b.fromAt = start;
              b.toAt = Math.min(q.toAt, start + width);
              o.buckets.add(b);
            }
            List<String> ids = new ArrayList<>();
            for (CaseRow r : rows) {
              ids.add(r.caseId);
              increment(o.statuses, r.status);
              increment(o.validationTypes, r.validationType);
              if (r.resolution != null) increment(o.resolutions, r.resolution);
              Bucket b = o.buckets.get((int) ((r.createdAt - q.fromAt) / width));
              b.total++;
              increment(b.statuses, r.status);
            }
            o.compared =
                count(o.statuses, "MATCH") + count(o.statuses, "PASS") + count(o.statuses, "DIFF");
            o.differenceRate =
                o.compared == 0 ? null : (double) count(o.statuses, "DIFF") / o.compared;
            o.coverage = coverage(mapper, rows);
            if (!ids.isEmpty()) {
              List<FailureRow> failures = mapper.failures(ids, MAX_FAILURES + 1);
              if (failures.size() > MAX_FAILURES)
                throw new ProtocolException(422, "异常规则记录超过 20000 条，请缩小时间范围或增加筛选条件");
              Map<List<Object>, FailureGroup> groups = new LinkedHashMap<>();
              Map<List<Object>, Set<String>> cases = new HashMap<>();
              for (FailureRow f : failures) {
                if (f.reasonCode != null && f.reasonCode.trim().isEmpty()) f.reasonCode = null;
                List<Object> key =
                    Arrays.asList(f.planId, f.checkId, f.reasonCode, f.status, f.required);
                FailureGroup g = groups.get(key);
                if (g == null) {
                  g = new FailureGroup();
                  g.planId = f.planId;
                  g.checkId = f.checkId;
                  g.reasonCode = f.reasonCode;
                  g.status = f.status;
                  g.required = f.required;
                  groups.put(key, g);
                  cases.put(key, new HashSet<>());
                }
                g.checks++;
                cases.get(key).add(f.caseId);
                g.cases = cases.get(key).size();
              }
              o.failures.addAll(groups.values());
              o.failures.sort(
                  Comparator.comparingLong((FailureGroup g) -> g.cases)
                      .reversed()
                      .thenComparing(g -> g.planId)
                      .thenComparing(g -> g.checkId)
                      .thenComparing(g -> Objects.toString(g.reasonCode, ""))
                      .thenComparing(g -> g.status));
            }
            return o;
          });
    } finally {
      analysisSlots.release();
    }
  }

  /** 优先读取小时级预聚合；聚合表无法精确表达的筛选自动回退在线精确统计。 */
  public Overview statisticsOverview(String principal, Query input) {
    return service
        .operationalMetrics()
        .measure(Operation.RESULT_ANALYSIS, () -> statisticsOverviewInternal(principal, input));
  }

  /** 只读聚合表并保持原有授权语义；时间边界按小时扩展，响应会同时返回原始边界。 */
  private Overview statisticsOverviewInternal(String principal, Query input) {
    Query q = validate(principal, input);
    q.beforeCreatedAt = null;
    q.beforeCaseId = null;
    if (requiresPreciseFilter(q)) return preciseFallback(principal, q);

    if (!statisticsSlots.tryAcquire())
      throw new ProtocolException(429, "统计查询繁忙，请稍后重试");

    try {
      return db.read(
          c -> {
          StatisticsMapper mapper = db.mapper(StatisticsMapper.class);
          long requestedFromAt = q.fromAt;
          long requestedToAt = q.toAt;
          long fromAt = hourFloor(q.fromAt);
          long toAt = hourCeil(q.toAt);
          JobState job = mapper.findJob(meepio.reconcile.server.statistics.StatisticsService.JOB_ID);
          long readyThrough = job == null ? 0L : job.completedThrough;
          List<String> authorized =
              RoleAuthorization.canReadApplicationData(principal, q.appId)
                  ? null
                  : mapper.authorizedPlanKeys(
                      dataPrincipal(principal), q.appId, q.sceneId, fromAt, toAt);
          if (authorized != null && authorized.isEmpty())
            return emptyStatistics(fromAt, toAt, requestedFromAt, requestedToAt, readyThrough);

          List<CaseStatRow> caseRows =
              mapper.queryCaseRows(q.appId, q.sceneId, fromAt, toAt, authorized);
          Set<String> selectedPlanKeys = new LinkedHashSet<>();
          for (CaseStatRow row : caseRows) {
            if (q.planId == null || q.planId.equals(row.planId))
              selectedPlanKeys.add(row.planKey);
          }
          List<String> planKeys = null;
          if (authorized != null || q.planId != null) {
            planKeys = new ArrayList<>(selectedPlanKeys);
            if (planKeys.isEmpty())
              return emptyStatistics(fromAt, toAt, requestedFromAt, requestedToAt, readyThrough);
          }

          Overview o = new Overview();
          o.generatedAt = System.currentTimeMillis();
          o.statisticsSource = "AGGREGATE";
          o.statisticsReady = job != null && toAt <= job.completedThrough + 1L;
          o.readyThrough = readyThrough;
          o.statisticsWindowExpanded =
              fromAt != requestedFromAt || toAt != requestedToAt;
          if (!o.statisticsReady) o.statisticsCoverageNotice = "AGGREGATION_PENDING";
          o.fromAt = fromAt;
          o.toAt = toAt;
          o.requestedFromAt = requestedFromAt;
          o.requestedToAt = requestedToAt;

          Map<Long, Bucket> buckets = new LinkedHashMap<>();
          for (long bucketAt = fromAt; bucketAt < toAt; bucketAt += 3600000L) {
            Bucket bucket = new Bucket();
            bucket.fromAt = bucketAt;
            bucket.toAt = bucketAt + 3600000L;
            buckets.put(bucketAt, bucket);
          }
          for (CaseStatRow row : caseRows) {
            if (q.planId != null && !q.planId.equals(row.planId)) continue;
            o.total += row.caseCount;
            increment(o.statuses, row.status, row.caseCount);
            increment(o.validationTypes, row.validationType, row.caseCount);
            if (!row.resolution.isEmpty()) increment(o.resolutions, row.resolution, row.caseCount);
            Bucket bucket = buckets.get(row.bucketAt);
            if (bucket != null) {
              bucket.total += row.caseCount;
              increment(bucket.statuses, row.status, row.caseCount);
            }
          }
          o.buckets.addAll(buckets.values());
          o.compared =
              count(o.statuses, "MATCH") + count(o.statuses, "PASS") + count(o.statuses, "DIFF");
          o.differenceRate =
              o.compared == 0 ? null : (double) count(o.statuses, "DIFF") / o.compared;

          o.coverage = aggregateCoverage(
              mapper.queryCoverageRows(q.appId, q.sceneId, fromAt, toAt, planKeys));
          List<CheckStatRow> checks =
              mapper.queryCheckRows(q.appId, q.sceneId, fromAt, toAt, planKeys);
          Map<List<Object>, FailureGroup> groups = new LinkedHashMap<>();
          for (CheckStatRow row : checks) {
            String reason = row.reasonCode == null || row.reasonCode.isEmpty()
                ? null : row.reasonCode;
            List<Object> key =
                Arrays.asList(row.planId, row.checkId, reason, row.status, row.required);
            FailureGroup group = groups.get(key);
            if (group == null) {
              group = new FailureGroup();
              group.planId = row.planId;
              group.checkId = row.checkId;
              group.reasonCode = reason;
              group.status = row.status;
              group.required = row.required;
              groups.put(key, group);
            }
            group.checks += row.checkCount;
            group.cases += row.caseCount;
          }
          o.failures.addAll(groups.values());
          o.failures.sort(
              Comparator.comparingLong((FailureGroup g) -> g.cases)
                  .reversed()
                  .thenComparing(g -> g.planId)
                  .thenComparing(g -> g.checkId)
                  .thenComparing(g -> Objects.toString(g.reasonCode, ""))
                  .thenComparing(g -> g.status));
          return o;
          });
    } finally {
      statisticsSlots.release();
    }
  }

  /** 判断筛选条件是否无法由当前小时聚合表表达；这类请求必须回退在线精确统计。 */
  private static boolean requiresPreciseFilter(Query q) {
    return q.matchKey != null
        || q.stage != null
        || q.status != null
        || q.resolution != null
        || q.findingsOnly
        || q.checkId != null
        || q.reasonCode != null
        || q.checkStatus != null
        || q.reasonCodeMissing;
  }

  /** 执行有界在线统计，并在响应中明确标记聚合回退原因，避免用户误读数据来源。 */
  private Overview preciseFallback(String principal, Query q) {
    Overview overview = overviewInternal(principal, q);
    overview.statisticsFallback = true;
    overview.statisticsFallbackReason = "UNSUPPORTED_FILTER";
    return overview;
  }

  /** 汇总覆盖聚合行；每个计划的数据侧在SQL层已按计划键过滤。 */
  private static Coverage aggregateCoverage(List<CoverageStatRow> rows) {
    Coverage coverage = new Coverage();
    Map<String, SideCoverage> sides = new LinkedHashMap<>();
    for (CoverageStatRow row : rows) {
      if ("CASE".equals(row.coverageLevel)) {
        coverage.declaredCases += row.declaredCases;
        coverage.reportedCases += row.reportedCases;
        coverage.declaredWithoutResult += row.declaredWithoutResult;
        coverage.undeclaredWithResult += row.undeclaredWithResult;
      } else if ("SIDE".equals(row.coverageLevel)) {
        SideCoverage side = sides.get(row.side);
        if (side == null) {
          side = new SideCoverage();
          sides.put(row.side, side);
        }
        side.expected += row.expectedSideSamples;
        side.reported += row.reportedSideSamples;
        coverage.expectedSideSamples += row.expectedSideSamples;
        coverage.reportedSideSamples += row.reportedSideSamples;
      }
    }
    coverage.sides.putAll(sides);
    for (SideCoverage side : coverage.sides.values()) side.missing = side.expected - side.reported;
    coverage.missingSideSamples =
        coverage.expectedSideSamples - coverage.reportedSideSamples;
    coverage.caseCoverageRate =
        coverage.declaredCases == 0
            ? null
            : (double) (coverage.declaredCases - coverage.declaredWithoutResult)
                / coverage.declaredCases;
    coverage.coverageRate =
        coverage.expectedSideSamples == 0
            ? null
            : (double) coverage.reportedSideSamples / coverage.expectedSideSamples;
    return coverage;
  }

  /** 构造无权限或无数据的聚合响应，不把空结果伪装成完整统计。 */
  private static Overview emptyStatistics(
      long fromAt, long toAt, long requestedFromAt, long requestedToAt, long readyThrough) {
    Overview o = new Overview();
    o.generatedAt = System.currentTimeMillis();
    o.statisticsSource = "AGGREGATE";
    o.statisticsReady = toAt <= readyThrough + 1L;
    o.readyThrough = readyThrough;
    o.fromAt = fromAt;
    o.toAt = toAt;
    o.requestedFromAt = requestedFromAt;
    o.requestedToAt = requestedToAt;
    o.coverage = new Coverage();
    return o;
  }

  /**
   * 计算显式声明实例的采集覆盖率。OPEN 是完整性分母；RESULT 只代表实际到达，
   * 未声明但已上报的数据单独计数，不用收到的数据冒充完整业务量。
   */
  private Coverage coverage(ObservabilityMapper mapper, List<CaseRow> rows) {
    Coverage coverage = new Coverage();
    if (rows.isEmpty()) return coverage;
    List<String> ids = new ArrayList<>();
    for (CaseRow row : rows) ids.add(row.caseId);

    Set<String> declaredCases = new HashSet<>();
    for (CoverageEventRow event : mapper.coverageEvents(ids))
      if (event.declared) declaredCases.add(event.caseId);
    coverage.declaredCases = declaredCases.size();

    List<SideSampleRow> resultSides = mapper.resultSides(ids, MAX_SIDE_SAMPLES + 1);
    if (resultSides.size() > MAX_SIDE_SAMPLES)
      throw new ProtocolException(422, "采集覆盖数据侧记录超过 100000 条，请缩小时间范围或增加筛选条件");
    Map<String, Set<String>> actualSides = new HashMap<>();
    for (SideSampleRow row : resultSides) {
      if (row.side == null) continue;
      actualSides.computeIfAbsent(row.caseId, k -> new HashSet<>()).add(row.side);
    }
    coverage.reportedCases = actualSides.size();

    List<SideSampleRow> expectedSides = mapper.expectedSides(ids, MAX_SIDE_SAMPLES + 1);
    if (expectedSides.size() > MAX_SIDE_SAMPLES)
      throw new ProtocolException(422, "采集覆盖数据侧记录超过 100000 条，请缩小时间范围或增加筛选条件");
    Map<String, Set<String>> expectedByCase = new HashMap<>();
    for (SideSampleRow row : expectedSides) {
      if (!declaredCases.contains(row.caseId) || row.side == null) continue;
      expectedByCase.computeIfAbsent(row.caseId, k -> new HashSet<>()).add(row.side);
      coverage.expectedSideSamples++;
      side(coverage, row.side).expected++;
    }

    long declaredWithResult = 0;
    for (String caseId : declaredCases) {
      Set<String> actual = actualSides.get(caseId);
      if (actual == null || actual.isEmpty()) continue;
      declaredWithResult++;
      Set<String> expected = expectedByCase.getOrDefault(caseId, Collections.emptySet());
      for (String side : actual) {
        if (!expected.contains(side)) continue;
        coverage.reportedSideSamples++;
        side(coverage, side).reported++;
      }
    }
    coverage.declaredWithoutResult = coverage.declaredCases - declaredWithResult;
    coverage.undeclaredWithResult = coverage.reportedCases - declaredWithResult;
    for (SideCoverage side : coverage.sides.values()) side.missing = side.expected - side.reported;
    coverage.missingSideSamples =
        coverage.expectedSideSamples - coverage.reportedSideSamples;
    coverage.caseCoverageRate =
        coverage.declaredCases == 0
            ? null
            : (double) declaredWithResult / coverage.declaredCases;
    coverage.coverageRate =
        coverage.expectedSideSamples == 0
            ? null
            : (double) coverage.reportedSideSamples / coverage.expectedSideSamples;
    return coverage;
  }

  /** 获取或初始化一个数据侧的计数器，保持输出顺序稳定。 */
  private static SideCoverage side(Coverage coverage, String side) {
    return coverage.sides.computeIfAbsent(side, k -> new SideCoverage());
  }

  /** 复制并校验所有输入，筛选值始终参数绑定；不修改调用方原始对象。 */
  private Query validate(String principal, Query input) {
    require(principal != null && !principal.trim().isEmpty(), "缺少认证主体");
    require(input != null, "查询条件不能为空");
    Query q = Json.read(Json.write(input), Query.class);
    q.appId = clean(q.appId, 128);
    q.sceneId = clean(q.sceneId, 128);
    require(q.appId != null && q.sceneId != null, "请填写应用标识和场景标识");
    require(
        q.fromAt > 0 && q.toAt > q.fromAt && q.toAt - q.fromAt <= MAX_WINDOW, "创建时间范围必须有效且不超过七天");
    require(q.limit >= 1 && q.limit <= 100, "每页条数必须为 1~100");
    q.planId = clean(q.planId, 128);
    q.stage = clean(q.stage, 128);
    q.matchKey = clean(q.matchKey, 512);
    q.status = clean(q.status, 32);
    q.resolution = clean(q.resolution, 16);
    q.checkId = clean(q.checkId, 128);
    q.reasonCode = clean(q.reasonCode, 256);
    q.checkStatus = clean(q.checkStatus, 32);
    require(!q.reasonCodeMissing || q.reasonCode == null, "原因码与未提供原因码不能同时筛选");
    require(
        q.status == null
            || Arrays.asList(
                    "WAIT", "MATCH", "PASS", "DIFF", "MISSING", "UNCOMPARABLE", "ERROR", "OBSERVED")
                .contains(q.status),
        "未知实例状态");
    require(
        q.resolution == null
            || Arrays.asList("OPEN", "EXPECTED", "FIXED", "IGNORED").contains(q.resolution),
        "未知处理状态");
    require(
        q.checkStatus == null
            || Arrays.asList("FAIL", "ERROR", "UNCOMPARABLE", "SKIP").contains(q.checkStatus),
        "未知异常规则状态");
    require((q.beforeCreatedAt == null) == (q.beforeCaseId == null), "分页游标必须完整");
    if (q.beforeCreatedAt != null)
      require(
          q.beforeCreatedAt >= q.fromAt
              && q.beforeCreatedAt < q.toAt
              && q.beforeCaseId.matches("[a-f0-9]{64}"),
          "分页游标无效");
    return q;
  }

  /** 将空白筛选转为空；超长值拒绝而不静默截断。 */
  private static String clean(String value, int max) {
    if (value == null || value.trim().isEmpty()) return null;
    require(value.length() <= max, "筛选字段过长");
    return value.trim();
  }

  /** 平台角色读取当前租户全量投影；应用身份继续按数据来源和任务主体过滤。 */
  private static String dataPrincipal(String principal) {
    return RoleAuthorization.canReadTenantData(principal) ? "admin" : principal;
  }
  /** 统一返回可呈现给前端的参数错误。 */
  private static void require(boolean ok, String message) {
    if (!ok) throw new ProtocolException(422, message);
  }
  /** 精确统计每行代表一个实例，增加一分组计数。 */
  private static void increment(Map<String, Long> counts, String key) {
    increment(counts, key, 1L);
  }

  /** 聚合统计一行包含多个实例，按行内计数增加分组值。 */
  private static void increment(Map<String, Long> counts, String key, long delta) {
    counts.put(key, count(counts, key) + delta);
  }
  /** 未出现的状态返回零，避免将缺项当作统计异常。 */
  private static long count(Map<String, Long> counts, String key) {
    return counts.getOrDefault(key, 0L);
  }

  /** 取得聚合查询的包含性小时下界。 */
  private static long hourFloor(long value) {
    return value / HOUR_MS * HOUR_MS;
  }

  /** 将右开时间上界扩展到整小时；聚合SQL按 bucket_at 小于该值过滤。 */
  private static long hourCeil(long value) {
    long floor = hourFloor(value);
    return value == floor ? value : floor + HOUR_MS;
  }
}

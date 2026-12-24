package meepio.reconcile.server.statistics;

import meepio.reconcile.api.model.StatisticsModels.*;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.mapper.StatisticsMapper;
import java.util.*;

/** 小时级统计聚合服务：增量发现脏桶、整桶重算、事务内替换并推进水位。 */
public final class StatisticsService {
  /** 每个物理库当前只运行一个平台统计任务。 */
  public static final String JOB_ID = "platform";
  /** 统计桶宽度，单位毫秒。 */
  public static final long BUCKET_MS = 3600000L;
  /** 目标数据库；多租户路由库会跟随当前可信租户上下文。 */
  private final Database db;
  /** 本服务的运行参数快照。 */
  private final StatisticsProperties properties;
  /** 统计任务运行指标；空值兼容旧测试，实际由DISABLED空实现兜底。 */
  private final PlatformMetrics metrics;
  /** 最近一次成功提交的数据上界；只用于监控Gauge，不作为查询依据。 */
  private volatile long lastCompletedThrough;
  /** 最近一次成功提交时间；未成功运行时为0。 */
  private volatile long lastSuccessAt;

  /** 使用保守默认参数构造，兼容直接实例化的测试和普通Spring MVC接入。 */
  public StatisticsService(Database db) {
    this(db, new StatisticsProperties(), PlatformMetrics.DISABLED);
  }

  /** 注入固定数据库或租户路由数据库，并复制部署配置。 */
  public StatisticsService(Database db, StatisticsProperties properties) {
    this(db, properties, PlatformMetrics.DISABLED);
  }

  /** 注入数据库、部署配置和统一监控；统计任务自身异常不打断业务请求。 */
  public StatisticsService(
      Database db, StatisticsProperties properties, PlatformMetrics metrics) {
    this.db = db;
    properties.validate();
    this.properties = properties;
    this.metrics = metrics == null ? PlatformMetrics.DISABLED : metrics;
  }

  /** 读取已完成聚合的数据上界；没有任务记录时返回0。 */
  public long aggregateReadyBefore() {
    return db.read(
        c -> {
          JobState state = db.mapper(StatisticsMapper.class).findJob(JOB_ID);
          return state == null ? 0L : state.completedThrough + 1L;
        });
  }

  /**
   * 执行一轮增量聚合。
   *
   * <p>扫描 updated_at 变化只用于发现脏桶；真正落库时会按应用、场景和小时整桶重算。
   * 这样同一条实例在一个小时内多次变化不会累计错误，人工处理状态恢复也能覆盖旧计数。
   */
  public synchronized boolean runOnce(long now) {
    long startedAt = System.nanoTime();
    try {
      StatisticsMapper mapper = db.mapper(StatisticsMapper.class);
      db.tx(
          c -> {
            if (mapper.findJob(JOB_ID) == null) mapper.insertJob(JOB_ID, now);
            return null;
          });
      long leaseExpiresAt = now + currentLeaseMs();
      int acquired =
          db.tx(
              c ->
                  mapper.acquireJobLease(
                      JOB_ID, properties.getLeaseOwner(), leaseExpiresAt, now));
      if (acquired != 1) {
        metrics.statistics(PlatformMetrics.StatisticsEvent.RUN_BUSY);
        return false;
      }
      JobState state = db.read(c -> mapper.findJob(JOB_ID));
      List<UpdatedCaseRow> rows =
          db.read(
              c ->
                  mapper.updatedCases(state.lastScannedUpdatedAt, state.lastScannedCaseId,
                      currentBatch()));

      Map<BucketKey, Boolean> dirty = new TreeMap<>();
      for (UpdatedCaseRow row : rows) {
        dirty.put(new BucketKey(hour(row.createdAt), row.appId, row.sceneId), Boolean.TRUE);
        if (dirty.size() > currentMaxBuckets()) break;
      }
      Set<BucketKey> selected =
          dirty.size() > currentMaxBuckets()
              ? new LinkedHashSet<>(
                  new ArrayList<>(dirty.keySet()).subList(0, currentMaxBuckets()))
              : dirty.keySet();

      UpdatedCaseRow lastSelected = null;
      for (UpdatedCaseRow row : rows) {
        if (selected.contains(new BucketKey(hour(row.createdAt), row.appId, row.sceneId)))
          lastSelected = row;
      }
      if (!renewLease(mapper, now)) {
        metrics.statistics(PlatformMetrics.StatisticsEvent.RUN_LOST);
        return false;
      }
      List<CaseStatRow> caseRows = new ArrayList<>();
      List<CheckStatRow> checkRows = new ArrayList<>();
      List<CoverageStatRow> coverageRows = new ArrayList<>();
      for (BucketKey key : selected) {
        caseRows.addAll(
            mapper.caseRows(key.appId, key.sceneId, key.bucketAt, key.bucketAt + BUCKET_MS));
        checkRows.addAll(
            mapper.checkRows(key.appId, key.sceneId, key.bucketAt, key.bucketAt + BUCKET_MS));
        coverageRows.addAll(coverageRows(mapper, key));
      }

      long completedThrough = state.completedThrough;
      boolean exhausted = rows.size() < currentBatch();
      if (exhausted && selected.size() == dirty.size()) {
        long safeBoundary = hour(now - currentLag());
        completedThrough = Math.max(completedThrough, safeBoundary - 1L);
      }
      long cursorAt = Math.max(state.lastScannedUpdatedAt,
          lastSelected == null ? completedThrough : lastSelected.updatedAt);
      String cursorId = lastSelected == null ? "" : lastSelected.caseId;
      if (cursorAt == completedThrough) cursorId = "";
      final long stableCursorAt = cursorAt;
      final String stableCursorId = cursorId;
      final long stableCompletedThrough = completedThrough;

      db.tx(
          c -> {
            if (mapper.renewJobLease(
                    JOB_ID, properties.getLeaseOwner(), now + currentLeaseMs(), now)
                != 1) throw new IllegalStateException("statistics lease lost before commit");
            for (BucketKey key : selected) {
              replace(mapper, key, caseRows, checkRows, coverageRows);
            }
            int updated =
                mapper.updateJob(
                    JOB_ID, stableCursorAt, stableCursorId, stableCompletedThrough, now,
                    properties.getLeaseOwner());
            if (updated != 1) throw new IllegalStateException("statistics lease lost during commit");
            return null;
          });
      lastCompletedThrough = stableCompletedThrough;
      lastSuccessAt = System.currentTimeMillis();
      metrics.statistics(PlatformMetrics.StatisticsEvent.RUN_OK);
      return true;
    } catch (RuntimeException e) {
      metrics.statistics(PlatformMetrics.StatisticsEvent.RUN_ERROR);
      throw e;
    } finally {
      metrics.statisticsDuration(System.nanoTime() - startedAt);
    }
  }

  /**
   * 读取监控用的聚合延迟，不访问数据库。
   *
   * <p>返回-1表示本进程接管租约后尚未成功聚合过一轮；0及以上表示当前时间与已完成水位的秒差。
   * 该值只用于看板告警，查询接口仍以数据库中的任务水位为准。
   */
  public double aggregationLagSeconds(long now) {
    if (lastSuccessAt == 0) return -1D;
    return Math.max(0D, (now - lastCompletedThrough) / 1000D);
  }

  /** 重算前续租；租约丢失时当前实例必须放弃本轮写入。 */
  private boolean renewLease(StatisticsMapper mapper, long now) {
    return db.tx(
            c ->
                mapper.renewJobLease(
                    JOB_ID, properties.getLeaseOwner(), now + currentLeaseMs(), now))
        == 1;
  }

  /** 服务正常停止时主动释放租约；只影响本实例持有的租约。 */
  public synchronized void releaseLease(long now) {
    StatisticsMapper mapper = db.mapper(StatisticsMapper.class);
    db.tx(c -> mapper.releaseJobLease(JOB_ID, properties.getLeaseOwner(), now));
  }

  /** 查询指定授权集合的实例聚合行；planKeys为null表示不过滤。 */
  public List<CaseStatRow> caseRows(
      String appId, String sceneId, long fromAt, long toAt, List<String> planKeys) {
    return db.read(
        c -> db.mapper(StatisticsMapper.class).queryCaseRows(appId, sceneId, fromAt, toAt, planKeys));
  }

  /** 查询指定授权集合的异常规则聚合行；planKeys为null表示不过滤。 */
  public List<CheckStatRow> checkRows(
      String appId, String sceneId, long fromAt, long toAt, List<String> planKeys) {
    return db.read(
        c -> db.mapper(StatisticsMapper.class).queryCheckRows(appId, sceneId, fromAt, toAt, planKeys));
  }

  /** 查询指定授权集合的覆盖率聚合行；planKeys为null表示不过滤。 */
  public List<CoverageStatRow> coverageRows(
      String appId, String sceneId, long fromAt, long toAt, List<String> planKeys) {
    return db.read(
        c ->
            db.mapper(StatisticsMapper.class)
                .queryCoverageRows(appId, sceneId, fromAt, toAt, planKeys));
  }

  /** 查询一个数据库内全部应用和场景的实例聚合，只供管理员跨租户总览使用。 */
  public List<CaseStatRow> allCaseRows(long fromAt, long toAt) {
    return db.read(
        c -> db.mapper(StatisticsMapper.class).queryAllCaseRows(fromAt, toAt));
  }

  /** 计算一个脏桶的覆盖率：CASE级行来自实例，SIDE级行来自实例×应报侧。 */
  private List<CoverageStatRow> coverageRows(StatisticsMapper mapper, BucketKey key) {
    List<CoverageCaseRow> cases =
        mapper.coverageCaseRows(key.appId, key.sceneId, key.bucketAt, key.bucketAt + BUCKET_MS);
    List<CoverageSideRow> sides =
        mapper.coverageSideRows(key.appId, key.sceneId, key.bucketAt, key.bucketAt + BUCKET_MS);
    List<CoverageStatRow> rows = new ArrayList<>();
    Map<String, CoverageStatRow> caseTotals = new LinkedHashMap<>();
    for (CoverageCaseRow row : cases) {
      CoverageStatRow total = caseTotals.get(row.planKey);
      if (total == null) {
        total = new CoverageStatRow();
        total.bucketAt = key.bucketAt;
        total.appId = key.appId;
        total.sceneId = key.sceneId;
        total.planKey = row.planKey;
        total.coverageLevel = "CASE";
        total.side = "";
        caseTotals.put(row.planKey, total);
      }
      if (row.declared) {
        total.declaredCases++;
        if (!row.reported) total.declaredWithoutResult++;
      } else if (row.reported) total.undeclaredWithResult++;
      if (row.reported) total.reportedCases++;
    }
    rows.addAll(caseTotals.values());

    Map<List<Object>, CoverageStatRow> byPlanSide = new LinkedHashMap<>();
    for (CoverageSideRow row : sides) {
      List<Object> groupKey = Arrays.asList(row.planKey, row.side);
      CoverageStatRow sideRow = byPlanSide.get(groupKey);
      if (sideRow == null) {
        sideRow = new CoverageStatRow();
        sideRow.bucketAt = key.bucketAt;
        sideRow.appId = key.appId;
        sideRow.sceneId = key.sceneId;
        sideRow.planKey = row.planKey;
        sideRow.coverageLevel = "SIDE";
        sideRow.side = row.side;
        byPlanSide.put(groupKey, sideRow);
      }
      if (row.declared) {
        sideRow.declaredCases++;
        sideRow.expectedSideSamples++;
        if (row.reported) {
          sideRow.reportedCases++;
          sideRow.reportedSideSamples++;
        } else sideRow.declaredWithoutResult++;
      } else if (row.reported) sideRow.undeclaredWithResult++;
    }
    rows.addAll(byPlanSide.values());
    return rows;
  }

  /** 同一事务内删除旧桶并写入新桶；空列表只保留删除动作，用于清空已经没有事实的桶。 */
  private void replace(
      StatisticsMapper mapper,
      BucketKey key,
      List<CaseStatRow> caseRows,
      List<CheckStatRow> checkRows,
      List<CoverageStatRow> coverageRows) {
    mapper.deleteCaseRows(key.appId, key.sceneId, key.bucketAt);
    mapper.deleteCheckRows(key.appId, key.sceneId, key.bucketAt);
    mapper.deleteCoverageRows(key.appId, key.sceneId, key.bucketAt);
    List<CaseStatRow> selectedCases = select(caseRows, key);
    List<CheckStatRow> selectedChecks = selectChecks(checkRows, key);
    List<CoverageStatRow> selectedCoverage = selectCoverage(coverageRows, key);
    if (!selectedCases.isEmpty()) mapper.insertCaseRows(selectedCases);
    if (!selectedChecks.isEmpty()) mapper.insertCheckRows(selectedChecks);
    if (!selectedCoverage.isEmpty()) mapper.insertCoverageRows(selectedCoverage);
  }

  /** 过滤当前桶的实例行，避免大轮次重复扫描列表。 */
  private static List<CaseStatRow> select(List<CaseStatRow> rows, BucketKey key) {
    List<CaseStatRow> result = new ArrayList<>();
    for (CaseStatRow row : rows)
      if (row.bucketAt == key.bucketAt && key.appId.equals(row.appId)
          && key.sceneId.equals(row.sceneId)) result.add(row);
    return result;
  }

  /** 过滤当前桶的规则行。 */
  private static List<CheckStatRow> selectChecks(List<CheckStatRow> rows, BucketKey key) {
    List<CheckStatRow> result = new ArrayList<>();
    for (CheckStatRow row : rows)
      if (row.bucketAt == key.bucketAt && key.appId.equals(row.appId)
          && key.sceneId.equals(row.sceneId)) result.add(row);
    return result;
  }

  /** 过滤当前桶的覆盖率行。 */
  private static List<CoverageStatRow> selectCoverage(List<CoverageStatRow> rows, BucketKey key) {
    List<CoverageStatRow> result = new ArrayList<>();
    for (CoverageStatRow row : rows)
      if (row.bucketAt == key.bucketAt && key.appId.equals(row.appId)
          && key.sceneId.equals(row.sceneId)) result.add(row);
    return result;
  }

  /** 取得当前线程数据库对应的小时下界。 */
  private static long hour(long value) {
    return value / BUCKET_MS * BUCKET_MS;
  }

  /** 当前配置批量；测试可直接构造服务，使用保守默认值。 */
  private int currentBatch() {
    return properties.getBatchSize();
  }

  /** 当前配置最大脏桶数；测试可直接构造服务，使用保守默认值。 */
  private int currentMaxBuckets() {
    return properties.getMaxBucketsPerRun();
  }

  /** 当前配置扫描滞后；测试可直接构造服务，使用保守默认值。 */
  private long currentLag() {
    return properties.getScanLagMs();
  }

  /** 当前配置租约时长；必须明显大于一轮正常数据库操作耗时。 */
  private long currentLeaseMs() {
    return properties.getLeaseMs();
  }

  /** 可排序的脏桶标识。 */
  private static final class BucketKey implements Comparable<BucketKey> {
    /** 小时桶下界。 */
    private final long bucketAt;
    /** 应用标识。 */
    private final String appId;
    /** 场景标识。 */
    private final String sceneId;

    /** 创建不可变桶标识。 */
    private BucketKey(long bucketAt, String appId, String sceneId) {
      this.bucketAt = bucketAt;
      this.appId = appId;
      this.sceneId = sceneId;
    }

    /** 按时间、应用、场景稳定排序。 */
    @Override
    public int compareTo(BucketKey other) {
      int byTime = Long.compare(bucketAt, other.bucketAt);
      if (byTime != 0) return byTime;
      int byApp = appId.compareTo(other.appId);
      return byApp != 0 ? byApp : sceneId.compareTo(other.sceneId);
    }

    /** 只比较业务字段，不使用可变对象。 */
    @Override
    public boolean equals(Object other) {
      if (this == other) return true;
      if (!(other instanceof BucketKey)) return false;
      BucketKey key = (BucketKey) other;
      return bucketAt == key.bucketAt && appId.equals(key.appId) && sceneId.equals(key.sceneId);
    }

    /** 返回稳定哈希。 */
    @Override
    public int hashCode() {
      return Objects.hash(bucketAt, appId, sceneId);
    }
  }
}

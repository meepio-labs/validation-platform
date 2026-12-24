package meepio.reconcile.server.statistics;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.concurrent.Semaphore;
import java.util.List;
import java.util.UUID;
import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.model.ObservabilityModels.*;
import meepio.reconcile.api.model.StatisticsModels.CoverageStatRow;
import meepio.reconcile.api.model.StatisticsModels.JobState;
import meepio.reconcile.server.service.ObservabilityProperties;
import meepio.reconcile.store.Database;
import meepio.reconcile.server.service.ObservabilityService;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.store.mapper.StatisticsMapper;
import org.junit.Test;

/** 验证小时聚合的整桶重算、幂等写入和分计划覆盖率。 */
public final class StatisticsServiceTest {
  /** 小时桶宽度，与服务端保持一致。 */
  private static final long HOUR = 3600000L;

  /** 聚合同一事实两次后，计数不会重复累计，覆盖率仍按计划拆分。 */
  @Test
  public void coverageAggregationIsIdempotentAndPlanScoped() throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    seed(db);

    StatisticsService service = new StatisticsService(db);
    long bucket = 10 * HOUR;
    service.runOnce(bucket + 60000L);
    service.runOnce(bucket + 60000L);

    List<CoverageStatRow> first =
        service.coverageRows("stats-app", "STATS_SCENE", bucket, bucket + HOUR, null);
    assertEquals(6, first.size());
    assertEquals(1, count(first, "plan-1", "CASE"));
    assertEquals(1, count(first, "plan-2", "CASE"));
    assertEquals(1, count(first, "plan-1", "BASELINE"));
    assertEquals(1, count(first, "plan-1", "CANDIDATE"));
    assertEquals(1, count(first, "plan-2", "BASELINE"));
    assertEquals(1, count(first, "plan-2", "CANDIDATE"));

    List<CoverageStatRow> authorized =
        service.coverageRows(
            "stats-app", "STATS_SCENE", bucket, bucket + HOUR,
            java.util.Collections.singletonList("plan-1"));
    assertEquals(3, authorized.size());
    assertEquals(1, sumCaseCoverage(authorized, "CASE"));
    assertEquals(1, sumExpected(authorized, "BASELINE"));
    assertEquals(1, sumExpected(authorized, "CANDIDATE") - sumReported(authorized, "CANDIDATE"));

    List<String> readable =
        db.read(
            c ->
                db.mapper(StatisticsMapper.class)
                    .authorizedPlanKeys(
                        "source-owner", "stats-app", "STATS_SCENE", bucket, bucket + HOUR));
    assertEquals(1, readable.size());
    assertEquals("plan-1", readable.get(0));
  }

  /** 聚合查询必须按行内实例数累加，不能把一个维度组合误算成一条实例。 */
  @Test
  public void aggregateOverviewCountsRowsByCaseCount() throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    seed(db);

    long bucket = 10 * HOUR;
    new StatisticsService(db).runOnce(bucket + HOUR + 5000L);
    ObservabilityService observability =
        new ObservabilityService(db, new ValidationService(db, () -> bucket + HOUR + 5000L));
    Query q = new Query();
    q.appId = "stats-app";
    q.sceneId = "STATS_SCENE";
    q.fromAt = bucket + 100L;
    q.toAt = bucket + 200L;
    Overview o = observability.statisticsOverview("stats-app", q);
    assertEquals("AGGREGATE", o.statisticsSource);
    assertEquals(Boolean.TRUE, o.statisticsReady);
    assertEquals(bucket + HOUR, o.toAt);
    assertEquals(Boolean.TRUE, o.statisticsWindowExpanded);
    assertEquals(bucket + 100L, o.requestedFromAt);
    assertEquals(bucket + 200L, o.requestedToAt);
    assertEquals(2L, o.total);
    assertEquals(Long.valueOf(2L), o.statuses.get("DIFF"));
    assertEquals(1, o.buckets.size());
    assertEquals(2L, o.buckets.get(0).total);
    assertEquals(Long.valueOf(2L), o.buckets.get(0).statuses.get("DIFF"));
  }

  /** 聚合延迟用于看板告警：未运行返回-1，成功运行后返回非负延迟。 */
  @Test
  public void aggregationLagIsUnknownUntilFirstSuccessfulRun() throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    seed(db);

    StatisticsService service = new StatisticsService(db);
    long now = 10 * HOUR + 5000L;
    assertEquals(-1D, service.aggregationLagSeconds(now), 0.001D);
    assertEquals(true, service.runOnce(now));

    // 默认scanLagMs=5000；成功运行后水位落在上一小时边界，这里只验证延迟非负且有界。
    double lag = service.aggregationLagSeconds(now + 1000L);
    assertEquals(true, lag >= 0D);
    assertEquals(true, lag < 61 * 60D);
  }

  /** 聚合表无法表达的筛选必须回退在线统计，并显式标记回退原因。 */
  @Test
  public void unsupportedFilterFallsBackToPreciseOverview() throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    seed(db);
    long bucket = 10 * HOUR;
    new StatisticsService(db).runOnce(bucket + HOUR + 5000L);

    ObservabilityService observability =
        new ObservabilityService(db, new ValidationService(db, () -> bucket + HOUR + 5000L));
    Query q = new Query();
    q.appId = "stats-app";
    q.sceneId = "STATS_SCENE";
    q.fromAt = bucket + 100L;
    q.toAt = bucket + 200L;
    q.status = "DIFF";
    Overview o = observability.statisticsOverview("stats-app", q);

    assertEquals("PRECISE", o.statisticsSource);
    assertEquals(Boolean.TRUE, o.statisticsFallback);
    assertEquals("UNSUPPORTED_FILTER", o.statisticsFallbackReason);
    assertEquals(Boolean.FALSE, o.statisticsWindowExpanded);
    assertEquals(bucket + 100L, o.fromAt);
    assertEquals(bucket + 200L, o.toAt);
    assertEquals(2L, o.total);
  }

  /** 统计读配额独立于在线分析；配额占满时快速失败为429，不让请求排队放大数据库压力。 */
  @Test
  public void statisticsOverviewRejectsWhenStatisticsQuotaIsFull() throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    seed(db);

    ObservabilityProperties properties = new ObservabilityProperties();
    properties.setStatisticsConcurrency(1);
    ObservabilityService observability =
        new ObservabilityService(
            db, new ValidationService(db, System::currentTimeMillis), properties);
    Field field = ObservabilityService.class.getDeclaredField("statisticsSlots");
    field.setAccessible(true);
    Semaphore slots = (Semaphore) field.get(observability);
    slots.acquire();
    try {
      Query q = new Query();
      q.appId = "stats-app";
      q.sceneId = "STATS_SCENE";
      q.fromAt = 10 * HOUR;
      q.toAt = 10 * HOUR + 1000L;
      try {
        observability.statisticsOverview("stats-app", q);
        throw new AssertionError("统计配额占满时必须返回429");
      } catch (ProtocolException e) {
        assertEquals(429, e.status);
      }
    } finally {
      slots.release();
    }
  }

  /** 另一个实例持有数据库租约时，当前实例不能写入；租约过期后可以接管。 */
  @Test
  public void onlyOneServiceInstanceCanAggregateSameDatabase() throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    seed(db);

    StatisticsMapper mapper = db.mapper(StatisticsMapper.class);
    long now = 10 * HOUR + 60000L;
    db.tx(
        c -> {
          mapper.insertJob(StatisticsService.JOB_ID, now);
          assertEquals(
              1,
              mapper.acquireJobLease(
                  StatisticsService.JOB_ID, "owner-a", now + 120000L, now));
          return null;
        });

    StatisticsProperties secondProperties = new StatisticsProperties();
    secondProperties.setLeaseOwner("owner-b");
    StatisticsService second = new StatisticsService(db, secondProperties);
    assertEquals(false, second.runOnce(now));
    db.tx(
        c -> {
          assertEquals(
              0, mapper.updateJob(StatisticsService.JOB_ID, now, "", now, now, "owner-b"));
          return null;
        });

    db.tx(
        c -> {
          int updated =
              c.prepareStatement(
                      "UPDATE stat_job_state SET lease_expires_at=" + (now - 1L)
                          + " WHERE job_id='" + StatisticsService.JOB_ID + "'")
                  .executeUpdate();
          assertEquals(1, updated);
          return null;
        });

    assertEquals(true, second.runOnce(now));
    JobState state = db.read(c -> mapper.findJob(StatisticsService.JOB_ID));
    assertEquals(null, state.leaseOwner);
    assertEquals(0L, state.leaseExpiresAt);
  }

  /** 写入两个计划的最小事实；OPEN/RESULT 事件只写轻量收件箱，不携带业务正文。 */
  private static void seed(Database db) {
    long bucket = 10 * HOUR;
    db.tx(
        c -> {
          caseRow(c, "case-1", "plan-1", "plan-1-id", "DIFF", bucket + 100L, bucket + 200L);
          caseRow(c, "case-2", "plan-2", "plan-2-id", "DIFF", bucket + 110L, bucket + 210L);
          source(c, "plan-1", "BASELINE", "source-owner");
          source(c, "plan-1", "CANDIDATE", "source-owner");
          source(c, "plan-2", "BASELINE", "other-owner");
          source(c, "plan-2", "CANDIDATE", "other-owner");
          inbox(c, "open-1", "case-1", null, "OPEN");
          inbox(c, "result-1", "case-1", "BASELINE", "RESULT");
          inbox(c, "open-2", "case-2", null, "OPEN");
          inbox(c, "result-2", "case-2", "BASELINE", "RESULT");
          inbox(c, "result-3", "case-2", "CANDIDATE", "RESULT");
          return null;
        });
  }

  /** 插入统计所需的对账实例元数据。 */
  private static void caseRow(
      Connection c,
      String caseId,
      String planKey,
      String planId,
      String status,
      long createdAt,
      long updatedAt)
      throws Exception {
    update(
        c,
        "INSERT INTO validation_case(case_id,app_id,scene_id,plan_key,plan_id,run_id,stage,"
            + "match_key,validation_type,status,deadline_at,event_seq,created_at,updated_at)"
            + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        caseId,
        "stats-app",
        "STATS_SCENE",
        planKey,
        planId,
        "run-1",
        "MAIN",
        caseId,
        "PAIR_COMPARE",
        status,
        createdAt + 60000L,
        0L,
        createdAt,
        updatedAt);
  }

  /** 插入计划的声明数据侧和归属主体。 */
  private static void source(Connection c, String planKey, String side, String principal)
      throws Exception {
    update(
        c,
        "INSERT INTO scene_plan_source(plan_key,side,principal) VALUES(?,?,?)",
        planKey,
        side,
        principal);
  }

  /** 插入 OPEN/RESULT 到达事实；digest 只用于满足收件箱非空约束。 */
  private static void inbox(
      Connection c, String key, String caseId, String side, String eventType) throws Exception {
    update(
        c,
        "INSERT INTO evidence_inbox(event_key,digest,case_id,event_id,principal,app_id,scene_id,"
            + "side,event_type,received_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
        key,
        "digest-" + key,
        caseId,
        "event-" + key,
        "source-owner",
        "stats-app",
        "STATS_SCENE",
        side,
        eventType,
        10 * HOUR + 300L);
  }

  /** 执行参数化插入；测试数据固定，避免拼接SQL。 */
  private static void update(Connection c, String sql, Object... values) throws Exception {
    try (PreparedStatement statement = c.prepareStatement(sql)) {
      for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
      assertEquals(1, statement.executeUpdate());
    }
  }

  /** 统计某个计划在指定覆盖级别或数据侧下的行数。 */
  private static long count(List<CoverageStatRow> rows, String planKey, String levelOrSide) {
    long total = 0;
    for (CoverageStatRow row : rows) {
      if (planKey.equals(row.planKey)
          && (levelOrSide.equals(row.coverageLevel) || levelOrSide.equals(row.side)))
        total++;
    }
    return total;
  }

  /** 统计CASE级行的声明实例数。 */
  private static long sumCaseCoverage(List<CoverageStatRow> rows, String level) {
    long total = 0;
    for (CoverageStatRow row : rows)
      if (level.equals(row.coverageLevel)) total += row.declaredCases;
    return total;
  }

  /** 统计某个数据侧的应报样本数。 */
  private static long sumExpected(List<CoverageStatRow> rows, String side) {
    long total = 0;
    for (CoverageStatRow row : rows)
      if ("SIDE".equals(row.coverageLevel) && side.equals(row.side))
        total += row.expectedSideSamples;
    return total;
  }

  /** 统计某个数据侧的实际到达样本数。 */
  private static long sumReported(List<CoverageStatRow> rows, String side) {
    long total = 0;
    for (CoverageStatRow row : rows)
      if ("SIDE".equals(row.coverageLevel) && side.equals(row.side))
        total += row.reportedSideSamples;
    return total;
  }
}

package meepio.reconcile;

import static org.junit.Assert.*;

import meepio.reconcile.api.model.Models.*;
import meepio.reconcile.api.security.TenantContext;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.remotecompat.LimitExample;
import meepio.reconcile.server.lifecycle.*;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.server.schedule.SchedulingMode;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.store.*;
import meepio.reconcile.store.archive.*;
import meepio.reconcile.store.entity.CaseRecord;
import meepio.reconcile.store.entity.LifecycleCandidate;
import meepio.reconcile.store.mapper.CaseMapper;
import meepio.reconcile.store.mapper.LifecycleMapper;
import meepio.reconcile.store.queue.DurableQueue;
import java.sql.PreparedStatement;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** 隔离H2和临时归档目录验证真实采集、归档、历史回读、幂等、失败保护及有界超时补偿。 */
public class LifecycleTest {
  /** 每个测试独立且自动清理目录，绝不连接用户数据库。 */
  @Rule public TemporaryFolder temporary = new TemporaryFolder();
  /** 装配启用归档但短保留期的测试配置；运行时钟仍显式推进。 */
  private LifecycleProperties policy() {
    LifecycleProperties p = new LifecycleProperties();
    p.setEnabled(true);
    p.setSuccessRetentionMs(1000);
    p.setResolvedRetentionMs(1000);
    p.setMissingRetentionMs(1000);
    return p;
  }
  /** 一次完整终态轮转；生产每轮之间有固定延迟。 */
  private int cycle(LifecycleService s, long now) {
    int n = 0;
    for (int i = 0; i < 7; i++) n += s.runOnce(now);
    return n;
  }
  /** 新建平台测试夹具和归档实现。 */
  private PlatformTest setup(ArchiveStorage storage) {
    PlatformTest p = new PlatformTest();
    p.setup();
    p.db.configureArchive(storage, "default");
    p.plan();
    return p;
  }
  /** 创建文件存储，限制与生产默认一致。 */
  private FileArchiveStorage files() throws Exception {
    return new FileArchiveStorage(temporary.newFolder().toPath(), 8388608, 104857600);
  }
  /** 校验在线大字段确实已清空，而列表索引和去重元数据仍保留。 */
  private int count(Database db, String query) {
    return db.read(
        c -> {
          try (java.sql.ResultSet r = c.createStatement().executeQuery(query)) {
            r.next();
            return r.getInt(1);
          }
        });
  }

  /** 为固定示例场景插入管理行，并设置三类终态的场景级保留期覆盖值。 */
  private void policy(PlatformTest p, Long success, Long resolved, Long missing) {
    p.db.tx(
        c -> {
          try (PreparedStatement ps =
              c.prepareStatement(
                  "INSERT INTO managed_scene(scene_key,app_id,scene_id,status,revision,"
                      + "point_count,sample_rate,created_at,updated_at,success_retention_ms,"
                      + "resolved_retention_ms,missing_retention_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, "lifecycle-policy-scene");
            ps.setString(2, "trade-source");
            ps.setString(3, "LIMIT_CHECK");
            ps.setString(4, "ACTIVE");
            ps.setLong(5, 1);
            ps.setInt(6, 1);
            ps.setDouble(7, 1);
            ps.setLong(8, p.now.get());
            ps.setLong(9, p.now.get());
            if (success == null) ps.setNull(10, java.sql.Types.BIGINT);
            else ps.setLong(10, success);
            if (resolved == null) ps.setNull(11, java.sql.Types.BIGINT);
            else ps.setLong(11, resolved);
            if (missing == null) ps.setNull(12, java.sql.Types.BIGINT);
            else ps.setLong(12, missing);
            assertEquals(1, ps.executeUpdate());
            return null;
          }
        });
  }

  /** 归档写入冷存储后、提交清空前，模拟管理员延长本场景成功类保留期。 */
  private void extendSuccessPolicy(PlatformTest p, long retention) {
    p.db.tx(
        c -> {
          try (PreparedStatement ps =
              c.prepareStatement(
                  "UPDATE managed_scene SET success_retention_ms=? "
                      + "WHERE app_id='trade-source' AND scene_id='LIMIT_CHECK'")) {
            ps.setLong(1, retention);
            assertEquals(1, ps.executeUpdate());
            return null;
          }
        });
  }

  /** 场景覆盖值优先于部署默认；0关闭本场景归档，空值继承部署默认。 */
  @Test
  public void scenePolicyOverridesDeploymentRetention() throws Exception {
    PlatformTest shorter = setup(files());
    policy(shorter, 500L, null, null);
    CaseView cv = shorter.submit("PASS");
    shorter.all(cv, CheckStatus.PASS);
    final String shorterCaseId = cv.caseId;
    LifecycleCandidate mapped =
        shorter.db.read(
            c -> shorter.db.mapper(LifecycleMapper.class).candidateById(shorterCaseId));
    assertEquals(500L, mapped.getSuccessRetentionMs().longValue());
    assertEquals(
        1,
        cycle(
            new LifecycleService(shorter.db, policy(), PlatformMetrics.DISABLED),
            shorter.now.get() + 600));

    PlatformTest longer = setup(files());
    policy(longer, 5000L, null, null);
    cv = longer.submit("PASS");
    longer.all(cv, CheckStatus.PASS);
    LifecycleService archive =
        new LifecycleService(longer.db, policy(), PlatformMetrics.DISABLED);
    assertEquals(0, cycle(archive, longer.now.get() + 2000));
    assertEquals(1, cycle(archive, longer.now.get() + 6000));

    PlatformTest disabled = setup(files());
    policy(disabled, 0L, null, null);
    cv = disabled.submit("PASS");
    disabled.all(cv, CheckStatus.PASS);
    assertEquals(
        0,
        cycle(
            new LifecycleService(disabled.db, policy(), PlatformMetrics.DISABLED),
            disabled.now.get() + 100000));

    PlatformTest inherited = setup(files());
    policy(inherited, null, null, null);
    cv = inherited.submit("PASS");
    inherited.all(cv, CheckStatus.PASS);
    assertEquals(
        1,
        cycle(
            new LifecycleService(inherited.db, policy(), PlatformMetrics.DISABLED),
            inherited.now.get() + 2000));
  }

  /** 三类终态分别使用场景策略；关闭后的异常和缺边也可按类别禁止归档。 */
  @Test
  public void scenePolicySeparatesTerminalStatuses() throws Exception {
    PlatformTest resolved = setup(files());
    policy(resolved, null, 0L, null);
    CaseView cv = resolved.submit("PASS");
    resolved.all(cv, CheckStatus.FAIL);
    Handling close = new Handling();
    close.caseId = cv.caseId;
    close.resolution = "EXPECTED";
    close.note = "已确认差异";
    resolved.service.handleFinding(cv.appId, close);
    assertEquals(
        0,
        cycle(
            new LifecycleService(resolved.db, policy(), PlatformMetrics.DISABLED),
            resolved.now.get() + 100000));

    PlatformTest missing = setup(files());
    ScenePlan pair = LimitExample.plan("http://127.0.0.1:9999");
    pair.planId = "pair";
    pair.validationType = ValidationType.PAIR_COMPARE;
    pair.sources.put("BASELINE", "trade-source");
    missing.service.registerScene("admin", pair);
    policy(missing, null, null, 0L);
    EvidenceEvent event = LimitExample.evidence("missing-policy", "PASS");
    event.planId = "pair";
    Receipt receipt = missing.service.submitEvidence(event.appId, event);
    cv = missing.service.queryCase(event.appId, receipt.id);
    missing.service.expireCase(cv.caseId, cv.deadlineAt);
    close = new Handling();
    close.caseId = cv.caseId;
    close.resolution = "IGNORED";
    close.note = "已确认不再等待";
    missing.service.handleFinding(cv.appId, close);
    assertEquals(
        0,
        cycle(
            new LifecycleService(missing.db, policy(), PlatformMetrics.DISABLED),
            missing.now.get() + 100000));
  }

  /** 候选生成后策略被延长时，提交前复核必须取消清空，避免误归档。 */
  @Test
  public void policyChangeDuringArchiveIsRecheckedBeforeCommit() throws Exception {
    FileArchiveStorage delegate = files();
    PlatformTest[] holder = new PlatformTest[1];
    AtomicLong changed = new AtomicLong(0);
    ArchiveStorage racing =
        new ArchiveStorage() {
          public List<ArchivePointer> writeBatch(String n, List<byte[]> b) {
            List<ArchivePointer> result = delegate.writeBatch(n, b);
            if (changed.incrementAndGet() == 1) extendSuccessPolicy(holder[0], 5000);
            return result;
          }

          public byte[] read(String n, ArchivePointer p) {
            return delegate.read(n, p);
          }
        };
    PlatformTest p = setup(racing);
    holder[0] = p;
    policy(p, 1000L, null, null);
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    LifecycleService archive = new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED);
    assertEquals(0, cycle(archive, p.now.get() + 2000));
    assertEquals(0, p.service.queryCase(cv.appId, cv.caseId).archivedAt);
    assertEquals(
        1, count(p.db, "SELECT COUNT(*) FROM validation_evidence WHERE result_json IS NOT NULL"));
    assertEquals(1, cycle(archive, p.now.get() + 6000));
  }
  /** 多实例按段归档，查询和历史不丢值；重复采集和报告继续返回DUPLICATE。 */
  @Test
  public void archiveHydratesHistoryAndPreservesIdempotency() throws Exception {
    PlatformTest p = setup(files());
    EvidenceEvent event = LimitExample.evidence("archive-idem", "PASS");
    Receipt receipt = p.service.submitEvidence(event.appId, event);
    CaseView first = p.service.queryCase(event.appId, receipt.id);
    p.all(first, CheckStatus.PASS);
    CaseView second = p.submit("PASS");
    p.all(second, CheckStatus.PASS);
    String before = Json.write(p.service.queryCase(event.appId, receipt.id).results);
    String history = Json.write(p.service.outcomes("admin", 0, 500));
    LifecycleService archive = new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED);
    long now = p.now.get() + 2000;
    assertEquals(2, cycle(archive, now));
    CaseView loaded = p.service.queryCase(event.appId, receipt.id);
    assertEquals(now, loaded.archivedAt);
    assertEquals(before, Json.write(loaded.results));
    for (TaskState t : loaded.tasks.values()) assertNotNull(t.report);
    assertEquals(
        0, count(p.db, "SELECT COUNT(*) FROM validation_evidence WHERE result_json IS NOT NULL"));
    assertEquals(1, count(p.db, "SELECT COUNT(DISTINCT archive_key) FROM validation_case"));
    assertEquals("DUPLICATE", p.service.submitEvidence(event.appId, event).status);
    for (TaskState t : loaded.tasks.values())
      assertEquals("DUPLICATE", p.service.reportValidation(t.task.principal, t.report).status);
    java.util.List<com.fasterxml.jackson.databind.JsonNode> after =
        p.service.outcomes("admin", 0, 500);
    for (com.fasterxml.jackson.databind.JsonNode n : after)
      ((com.fasterxml.jackson.databind.node.ObjectNode) n.get("outcome")).put("archivedAt", 0);
    assertEquals(history, Json.write(after));
    assertEquals(0, cycle(archive, now + 1000));
  }

  /** 归档压缩任务、历史和收件箱；治理到期后清流水与墓碑，冷详情仍从归档完整回读。 */
  @Test
  public void governanceDeletesExpiredOutcomesAndTombstonesAfterArchive() throws Exception {
    PlatformTest p = setup(files());
    EvidenceEvent event = LimitExample.evidence("governance-idem", "PASS");
    Receipt receipt = p.service.submitEvidence(event.appId, event);
    CaseView cv = p.service.queryCase(event.appId, receipt.id);
    p.all(cv, CheckStatus.FAIL);
    Handling handling = new Handling();
    handling.caseId = cv.caseId;
    handling.resolution = "EXPECTED";
    handling.note = "已核实差异属于预期";
    p.service.handleFinding(cv.appId, handling);
    String finding = Json.write(p.service.queryFinding(cv.appId, cv.caseId));

    LifecycleProperties policy = policy();
    LifecycleService archive = new LifecycleService(p.db, policy, PlatformMetrics.DISABLED);
    long archivedAt = p.now.get() + 2000;
    assertEquals(1, cycle(archive, archivedAt));
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM validation_task"));
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM validation_finding_history"));
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM evidence_inbox"));
    assertEquals(1, count(p.db, "SELECT COUNT(*) FROM evidence_tombstone"));
    assertEquals("DUPLICATE", p.service.submitEvidence(event.appId, event).status);
    assertEquals(finding, Json.write(p.service.queryFinding(cv.appId, cv.caseId)));
    assertFalse(p.service.queryCase(cv.appId, cv.caseId).tasks.isEmpty());

    policy.setGovernanceEnabled(true);
    policy.setOutcomeRetentionMs(1000L);
    policy.setTombstoneRetentionMs(1000L);
    policy.validate();
    int cleaned = archive.governOnce(archivedAt + 2000);
    assertTrue(cleaned >= 2);
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM validation_outcome"));
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM validation_outcome_evidence"));
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM validation_outcome_task"));
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM evidence_tombstone"));
    assertEquals(finding, Json.write(p.service.queryFinding(cv.appId, cv.caseId)));
    CaseView cold = p.service.queryCase(cv.appId, cv.caseId);
    assertFalse(cold.tasks.isEmpty());
    for (TaskState task : cold.tasks.values()) assertNotNull(task.report);
    assertEquals(0, p.service.outcomes("admin", 0, 500).size());
  }
  /** 孤立段治理只删除超宽限期且无数据库引用的文件；被引用段和未到期段必须保留。 */
  @Test
  public void archiveSegmentCleanupKeepsReferencedAndYoungFiles() throws Exception {
    Path folder = temporary.newFolder().toPath();
    FileArchiveStorage storage = new FileArchiveStorage(folder, 8388608, 104857600);
    PlatformTest p = setup(storage);
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    LifecycleProperties policy = policy();
    policy.setSegmentCleanupEnabled(true);
    policy.setOrphanSegmentGraceMs(60000L);
    policy.setSegmentCleanupBatchSize(10);
    policy.validate();
    LifecycleService archive = new LifecycleService(p.db, policy, PlatformMetrics.DISABLED);
    assertEquals(1, cycle(archive, p.now.get() + 2000));

    ArchivePointer oldOrphan =
        storage.writeBatch("default", Collections.singletonList("old".getBytes())).get(0);
    ArchivePointer youngOrphan =
        storage.writeBatch("default", Collections.singletonList("young".getBytes())).get(0);
    CaseRecord row = p.db.read(c -> p.db.mapper(CaseMapper.class).selectById(cv.caseId));
    Path referenced = folder.resolve(row.getArchiveKey());
    Path old = folder.resolve(oldOrphan.key);
    Path young = folder.resolve(youngOrphan.key);
    Path partial =
        referenced
            .getParent()
            .resolve(UUID.randomUUID().toString() + ".partial");
    Files.write(partial, new byte[] {1, 2, 3});
    long protectedUntil = p.now.get() + 70000;
    Files.setLastModifiedTime(referenced, FileTime.fromMillis(p.now.get()));
    Files.setLastModifiedTime(old, FileTime.fromMillis(p.now.get()));
    Files.setLastModifiedTime(partial, FileTime.fromMillis(p.now.get()));
    Files.setLastModifiedTime(young, FileTime.fromMillis(protectedUntil - 1000));

    assertEquals(2, archive.cleanupArchiveSegments(protectedUntil));
    assertTrue(Files.exists(referenced));
    assertFalse(Files.exists(old));
    assertFalse(Files.exists(partial));
    assertTrue(Files.exists(young));
    CaseView cold = p.service.queryCase(cv.appId, cv.caseId);
    assertFalse(cold.results.isEmpty());
  }
  /** 冷数据到期删除实例全部明细并释放归档引用；段文件由独立治理任务延迟回收。 */
  @Test
  public void coldCaseExpiryDeletesRowsAndReleasesArchiveSegment() throws Exception {
    Path folder = temporary.newFolder().toPath();
    PlatformTest p = setup(new FileArchiveStorage(folder, 8388608, 104857600));
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    LifecycleProperties policy = policy();
    policy.setCaseExpiryEnabled(true);
    policy.setColdRetentionMs(86400000L);
    policy.setOutcomeRetentionMs(1000L);
    policy.setTombstoneRetentionMs(1000L);
    policy.setSegmentCleanupEnabled(true);
    policy.setOrphanSegmentGraceMs(60000L);
    policy.validate();
    LifecycleService archive = new LifecycleService(p.db, policy, PlatformMetrics.DISABLED);
    long archivedAt = p.now.get() + 2000;
    assertEquals(1, cycle(archive, archivedAt));
    CaseRecord row = p.db.read(c -> p.db.mapper(CaseMapper.class).selectById(cv.caseId));
    Path segment = folder.resolve(row.getArchiveKey());

    assertEquals(0, archive.expireArchivedCases(archivedAt + 500));
    assertEquals(1, archive.expireArchivedCases(archivedAt + 86400000L));
    String[] tables = {
      "validation_case", "validation_evidence", "evidence_inbox", "evidence_tombstone",
      "validation_task", "validation_check_result", "validation_finding",
      "validation_finding_history", "validation_outcome", "validation_outcome_evidence",
      "validation_outcome_task", "durable_work", "work_operation", "notification_event",
      "sdk_execution", "sdk_execution_rule", "sdk_execution_evidence", "sdk_check_result"
    };
    for (String table : tables) assertEquals(0, count(p.db, "SELECT COUNT(*) FROM " + table));

    // 数据库引用已释放，但段文件仍受保护宽限期约束，不能和数据库删除混在同一事务。
    assertTrue(Files.exists(segment));
    Files.setLastModifiedTime(segment, FileTime.fromMillis(archivedAt));
    assertEquals(1, archive.cleanupArchiveSegments(archivedAt + 86461000L));
    assertFalse(Files.exists(segment));
  }
  /** 归档后重新打开的异常不能冷删除；关闭后同一轮到期候选可继续处理。 */
  @Test
  public void coldCaseExpiryProtectsReopenedFinding() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.FAIL);
    Handling close = new Handling();
    close.caseId = cv.caseId;
    close.resolution = "EXPECTED";
    close.note = "已核实差异";
    p.service.handleFinding(cv.appId, close);
    LifecycleProperties policy = policy();
    policy.setCaseExpiryEnabled(true);
    policy.setColdRetentionMs(86400000L);
    policy.setOutcomeRetentionMs(1000L);
    policy.setTombstoneRetentionMs(1000L);
    policy.validate();
    LifecycleService archive = new LifecycleService(p.db, policy, PlatformMetrics.DISABLED);
    long archivedAt = p.now.get() + 2000;
    assertEquals(1, cycle(archive, archivedAt));

    Handling reopen = new Handling();
    reopen.caseId = cv.caseId;
    reopen.resolution = "OPEN";
    reopen.note = "重新排查";
    p.service.handleFinding(cv.appId, reopen);
    assertEquals(0, archive.expireArchivedCases(archivedAt + 5000));
    assertEquals(1, count(p.db, "SELECT COUNT(*) FROM validation_case"));
    assertEquals("OPEN", p.service.queryFinding(cv.appId, cv.caseId).resolution);

    close.note = "已最终处理";
    p.service.handleFinding(cv.appId, close);
    assertEquals(1, archive.expireArchivedCases(archivedAt + 86400000L));
    assertEquals(0, count(p.db, "SELECT COUNT(*) FROM validation_case"));
  }
  /** 未处理异常不归档，关闭后需再等待保留期；归档后仍可重新标记为OPEN且证据可读。 */
  @Test
  public void openFindingProtectedThenClosedAndReadable() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.FAIL);
    LifecycleService archive = new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED);
    assertEquals(0, cycle(archive, p.now.get() + 2000));
    Handling h = new Handling();
    h.caseId = cv.caseId;
    h.resolution = "EXPECTED";
    h.note = "已核实差异属于预期";
    p.service.handleFinding(cv.appId, h);
    // 第一轮已越过候选，下一轮空页重置游标。
    assertEquals(0, cycle(archive, p.now.get() + 500));
    assertEquals(1, cycle(archive, p.now.get() + 2000));
    h.resolution = "OPEN";
    h.note = "重新排查";
    p.service.handleFinding(cv.appId, h);
    assertEquals("OPEN", p.service.queryFinding(cv.appId, cv.caseId).resolution);
    assertFalse(p.service.queryCase(cv.appId, cv.caseId).results.isEmpty());
  }
  /** 写入或回读校验失败不清空字段、不登记归档。 */
  @Test
  public void failedArchiveNeverDeletesHotPayload() throws Exception {
    for (boolean writeFails : new boolean[] {true, false}) {
      ArchiveStorage broken =
          new ArchiveStorage() {
            public List<ArchivePointer> writeBatch(String n, List<byte[]> b) {
              if (writeFails) throw new IllegalStateException("disk unavailable");
              return Collections.singletonList(new ArchivePointer());
            }

            public byte[] read(String n, ArchivePointer p) {
              return new byte[] {1};
            }
          };
      PlatformTest p = setup(broken);
      CaseView cv = p.submit("PASS");
      p.all(cv, CheckStatus.PASS);
      try {
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000);
        fail();
      } catch (IllegalStateException expected) {
      }
      assertEquals(0, p.service.queryCase(cv.appId, cv.caseId).archivedAt);
      assertEquals(
          1, count(p.db, "SELECT COUNT(*) FROM validation_evidence WHERE result_json IS NOT NULL"));
    }
  }
  /** 归档写入期间异常被重新打开，锁内复核必须取消清空。 */
  @Test
  public void concurrentReopenKeepsHotEvidence() throws Exception {
    FileArchiveStorage delegate = files();
    PlatformTest[] holder = new PlatformTest[1];
    String[] id = new String[1];
    ArchiveStorage racing =
        new ArchiveStorage() {
          public List<ArchivePointer> writeBatch(String n, List<byte[]> b) {
            List<ArchivePointer> result = delegate.writeBatch(n, b);
            Handling h = new Handling();
            h.caseId = id[0];
            h.resolution = "OPEN";
            h.note = "并发重新打开";
            holder[0].service.handleFinding("admin", h);
            return result;
          }

          public byte[] read(String n, ArchivePointer p) {
            return delegate.read(n, p);
          }
        };
    PlatformTest p = setup(racing);
    holder[0] = p;
    CaseView cv = p.submit("PASS");
    id[0] = cv.caseId;
    p.all(cv, CheckStatus.FAIL);
    Handling h = new Handling();
    h.caseId = cv.caseId;
    h.resolution = "EXPECTED";
    h.note = "第一次关闭";
    p.service.handleFinding("admin", h);
    assertEquals(
        0,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    assertEquals(
        1, count(p.db, "SELECT COUNT(*) FROM validation_evidence WHERE result_json IS NOT NULL"));
  }
  /** 已归档的缺边实例不接受新侧，复验使用新runId；已有事件仍幂等。 */
  @Test
  public void missingCaseSealedAfterExplicitClosure() throws Exception {
    PlatformTest p = setup(files());
    ScenePlan plan = LimitExample.plan("http://127.0.0.1:9999");
    plan.planId = "pair";
    plan.validationType = ValidationType.PAIR_COMPARE;
    plan.sources.put("BASELINE", "trade-source");
    p.service.registerScene("admin", plan);
    EvidenceEvent e = LimitExample.evidence("missing", "PASS");
    e.planId = "pair";
    Receipt r = p.service.submitEvidence(e.appId, e);
    CaseView cv = p.service.queryCase(e.appId, r.id);
    p.service.expireCase(cv.caseId, cv.deadlineAt);
    Handling h = new Handling();
    h.caseId = cv.caseId;
    h.resolution = "IGNORED";
    h.note = "已确认不再等待原批次";
    p.service.handleFinding("admin", h);
    assertEquals(
        1,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    assertEquals("DUPLICATE", p.service.submitEvidence(e.appId, e).status);
    e.eventId = "late-other-side";
    e.side = "BASELINE";
    p.rejects(409, () -> p.service.submitEvidence(e.appId, e));
  }
  /** 超时补偿独立开关、宽限和单轮额度；无需MQ实际到达也可将仍WAIT任务认定超时。 */
  @Test
  public void compensationBoundedAndDelayedInRocketMode() throws Exception {
    PlatformTest p = new PlatformTest();
    p.setup();
    p.service = new ValidationService(p.db, p.now::get, SchedulingMode.ROCKETMQ);
    p.plan();
    CaseView cv = p.submit("PASS");
    LifecycleProperties policy = policy();
    policy.setCompensationBatchSize(1);
    policy.setCompensationGraceMs(1000);
    DeadlineCompensator worker =
        new DeadlineCompensator(p.db, p.service, policy, PlatformMetrics.DISABLED);
    long due = cv.tasks.values().stream().mapToLong(t -> t.task.deadlineAt).max().getAsLong();
    assertEquals(0, worker.runOnce(due + 1000));
    policy.setCompensationEnabled(true);
    assertEquals(0, worker.runOnce(Math.min(due, cv.deadlineAt) - 1));
    assertTrue(worker.runOnce(due + 1000) <= 2);
    assertEquals(1, count(p.db, "SELECT COUNT(*) FROM validation_task WHERE status='TIMEOUT'"));
    worker.runOnce(due + 1000);
    assertEquals(2, count(p.db, "SELECT COUNT(*) FROM validation_task WHERE status='TIMEOUT'"));
    assertEquals("ERROR", p.service.queryCase(cv.appId, cv.caseId).status);
    assertEquals(0, worker.runOnce(due + 1000));
  }
  /** 完成状态及时停止尚未领取的到期调度，保留DONE供后续批量回收。 */
  @Test
  public void completedCaseLeavesActiveScheduling() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    DurableQueue q = new DurableQueue(p.db);
    assertTrue(q.count("PENDING") > 0);
    p.all(cv, CheckStatus.PASS);
    assertEquals(0, q.count("PENDING"));
    assertTrue(q.count("DONE") > 0);
  }
  /** 冷存储路径和校验失败必须报错；可信命名空间防止同实例编号跨租户串读。 */
  @Test
  public void fileArchiveIntegrityAndTenantBoundary() throws Exception {
    FileArchiveStorage s = files();
    byte[] data = "snapshot".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    ArchivePointer p = s.writeBatch("tenant-a", Arrays.asList(data)).get(0);
    assertArrayEquals(data, s.read("tenant-a", p));
    try {
      s.read("tenant-b", p);
      fail();
    } catch (IllegalStateException expected) {
    }
    p.digest = "broken";
    try {
      s.read("tenant-a", p);
      fail();
    } catch (IllegalStateException expected) {
    }
    p.key = "../../outside.jsonl";
    try {
      s.read("tenant-a", p);
      fail();
    } catch (IllegalStateException expected) {
    }
  }
  /** 归档默认关闭及非法容量保护；调用方不能用负保留期触发立即清空。 */
  @Test
  public void disabledAndInvalidConfiguration() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    LifecycleProperties options = new LifecycleProperties();
    assertEquals(
        0,
        cycle(
            new LifecycleService(p.db, options, PlatformMetrics.DISABLED),
            p.now.get() + 1000000000));
    options.setBatchSize(0);
    try {
      options.validate();
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }
  /** 热数据保留期、有效租约和死信保护独立生效，不为节约空间丢掉待排查数据。 */
  @Test
  public void leasedAndDeadWorkPreventArchive() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    p.db.tx(
        c -> {
          c.createStatement()
              .executeUpdate(
                  "UPDATE durable_work SET state='DEAD' WHERE case_id='" + cv.caseId + "'");
          return null;
        });
    assertEquals(
        0,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    p.db.tx(
        c -> {
          c.createStatement()
              .executeUpdate(
                  "UPDATE durable_work SET state='PENDING',lease_until="
                      + (p.now.get() + 99999)
                      + " WHERE case_id='"
                      + cv.caseId
                      + "'");
          return null;
        });
    assertEquals(
        0,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
  }
  /** 归档文件按批次大小而非实例数封口，不会越过部署设定字节上限。 */
  @Test
  public void batchByteBoundIsEnforced() throws Exception {
    FileArchiveStorage s = new FileArchiveStorage(temporary.newFolder().toPath(), 1024, 1024);
    try {
      s.writeBatch("n", Arrays.asList(new byte[800], new byte[800]));
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  /** 真实服务容器装配，隔离H2，归档关闭时仍配置回读存储且不启动迁移。 */
  @Test
  public void springApplicationWiresLifecycleWithoutTouchingLocalMysql() {
    try (org.springframework.context.ConfigurableApplicationContext context =
        new org.springframework.boot.builder.SpringApplicationBuilder(
                meepio.reconcile.server.ServerApplication.class)
            .web(org.springframework.boot.WebApplicationType.NONE)
            .run(
                "--spring.config.location=optional:classpath:/lifecycle-test-empty.yml",
                "--validation.server.jdbc-url=jdbc:h2:mem:"
                    + UUID.randomUUID()
                    + ";DB_CLOSE_DELAY=-1",
                "--validation.server.db-user=sa",
                "--validation.server.db-password=",
                "--validation.server.tokens.admin=lifecycle-admin-token-for-isolated-test",
                "--validation.server.initialize-schema=true",
                "--validation.server.schema=/schema.sql",
                "--validation.server.lifecycle.enabled=false",
                "--validation.server.lifecycle.compensation-enabled=false")) {
      assertNotNull(context.getBean(LifecycleConfiguration.Runtime.class));
      assertNotNull(context.getBean("platformDatabase", Database.class).archiveStorage());
    }
  }
  /** 归档按租户数据库路由，两个租户即使实例编号相同也不能覆盖各自采集快照。 */
  @Test
  public void routedArchiveUsesTrustedTenantNamespace() throws Exception {
    FileArchiveStorage archive = files();
    Map<String, Database> databases = new LinkedHashMap<>();
    String commonId = null;
    for (String tenant : Arrays.asList("tenant-a", "tenant-b")) {
      Database db = PlatformTest.database();
      db.configureArchive(archive, tenant);
      databases.put(tenant, db);
      AtomicLong now = new AtomicLong(System.currentTimeMillis());
      ValidationService svc = new ValidationService(db, now::get);
      svc.registerScene("admin", LimitExample.plan("http://127.0.0.1:9999"));
      EvidenceEvent e = LimitExample.evidence("same-key", "PASS");
      e.evidence = Json.tree(Collections.singletonMap("tenantValue", tenant));
      Receipt r = svc.submitEvidence(e.appId, e);
      if (commonId == null) commonId = r.id;
      else assertEquals(commonId, r.id);
      CaseView cv = svc.queryCase(e.appId, r.id);
      for (TaskState t : cv.tasks.values()) {
        ValidationReport report = ValidationReport.forTask(t.task);
        for (CheckSpec c : t.task.checks)
          report.checks.add(CheckResult.of(c.checkId, CheckStatus.PASS, "TEST"));
        svc.reportValidation(t.task.principal, report);
      }
      assertEquals(
          1, cycle(new LifecycleService(db, policy(), PlatformMetrics.DISABLED), now.get() + 2000));
    }
    Database route = new Database(databases);
    ValidationService query = new ValidationService(route, System::currentTimeMillis);
    for (String tenant : databases.keySet())
      try (TenantContext ignored = TenantContext.open(tenant)) {
        CaseView cv = query.queryCase("trade-source", commonId);
        assertEquals(tenant, cv.results.get("CANDIDATE").evidence.path("tenantValue").asText());
      }
  }
  /** 归档之后物理损坏必须使详情报错，不能使用已清空字段返回成功但空结果。 */
  @Test
  public void corruptedStoredPayloadFailsClosed() throws Exception {
    Path folder = temporary.newFolder().toPath();
    PlatformTest p = setup(new FileArchiveStorage(folder, 8388608, 104857600));
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    assertEquals(
        1,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    CaseRecord row = p.db.read(c -> p.db.mapper(CaseMapper.class).selectById(cv.caseId));
    Files.write(
        folder.resolve(row.getArchiveKey()), new byte[] {0}, StandardOpenOption.TRUNCATE_EXISTING);
    try {
      p.service.queryCase(cv.appId, cv.caseId);
      fail();
    } catch (IllegalStateException expected) {
    }
  }
}

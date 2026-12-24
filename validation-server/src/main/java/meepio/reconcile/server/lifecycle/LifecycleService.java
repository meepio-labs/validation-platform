package meepio.reconcile.server.lifecycle;

import static meepio.reconcile.server.monitoring.PlatformMetrics.WorkEvent.*;

import meepio.reconcile.api.support.Json;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.store.*;
import meepio.reconcile.store.archive.*;
import meepio.reconcile.store.entity.*;
import meepio.reconcile.store.entity.StorageRows.*;
import meepio.reconcile.store.mapper.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 有界冷热迁移：快照、外部持久写/校验、锁内复核与清空；任何失败均保留在线数据。 */
public final class LifecycleService {
  /** 固定租户数据库。 */
  private final Database db;
  /** 已验证的部署策略。 */
  private final LifecycleProperties policy;
  /** 平台统一指标，不以实例ID打标签。 */
  private final PlatformMetrics metrics;
  /** 每次只轮转处理一种终态，限制SQL及内存峰值。 */
  private final String[] statuses = {
    "MATCH", "PASS", "OBSERVED", "DIFF", "ERROR", "UNCOMPARABLE", "MISSING"
  };
  /** 每种终态当前扫描位置；内存游标丢失仅重复候选，归档标记保证不会再次清空。 */
  private final Map<String, Cursor> cursors = new HashMap<>();
  /** 冷数据到期扫描位置；按归档时间推进，OPEN异常或未完成通知只跳过不阻塞后续候选。 */
  private final Cursor expiryCursor = new Cursor();
  /** 下一轮处理的终态序号。 */
  private int statusIndex;
  /** 索引游标，不使用OFFSET。 */
  private static final class Cursor {
    /** 已考察的最后更新时间。 */
    long time;
    /** 同时间内最后实例编号。 */
    String id = "";
  }
  /** 绑定固定租户和冷存储；读写方法通过同一Database保证租户边界。 */
  public LifecycleService(Database db, LifecycleProperties policy, PlatformMetrics metrics) {
    policy.validate();
    this.db = db;
    this.policy = policy;
    this.metrics = metrics;
  }
  /** 读取一批符合保留时间的候选，跳过阻塞项，外部IO绝不放进可重试的写事务。 */
  public synchronized int runOnce(long now) {
    if (!policy.getEnabled()) return 0;
    String status = statuses[statusIndex];
    statusIndex = (statusIndex + 1) % statuses.length;
    long retention = retention(status);
    // 场景覆盖值可能比部署默认更短；取最小值得到最晚截止时间，候选窗口覆盖所有场景。
    final long defaultRetention = retention;
    retention = db.read(c -> mapper().minimumRetention(status, defaultRetention));
    if (retention == 0) return 0;
    long before = now - retention;
    Cursor cursor = cursors.computeIfAbsent(status, k -> new Cursor());
    List<CaseRecord> rows =
        db.read(
            c ->
                mapper().candidates(status, before, cursor.time, cursor.id, policy.getBatchSize()));
    if (rows.isEmpty()) {
      // 被场景级长保留期跳过的实例会推进游标；空页时重置并立即重查一次，避免到期后多等一轮。
      if (cursor.time != 0 || !cursor.id.isEmpty()) {
        cursor.time = 0;
        cursor.id = "";
        rows =
            db.read(
                c ->
                    mapper()
                        .candidates(status, before, cursor.time, cursor.id, policy.getBatchSize()));
      }
      if (rows.isEmpty()) return 0;
    }
    List<ArchivePayload> payloads = new ArrayList<>();
    List<byte[]> bytes = new ArrayList<>();
    long total = 0;
    for (CaseRecord row : rows) {
      if (Thread.currentThread().isInterrupted()) break;
      ArchivePayload payload = db.read(c -> snapshot(row.getCaseId(), before, now));
      if (payload != null) {
        byte[] data = Json.write(payload).getBytes(StandardCharsets.UTF_8);
        if (data.length > policy.getMaxEntryBytes()) {
          metrics.work(ARCHIVE_OVERSIZE);
        } else {
          if (!bytes.isEmpty() && total + data.length + 1 > policy.getMaxBatchBytes()) break;
          total += data.length + 1;
          payloads.add(payload);
          bytes.add(data);
        }
      }
      cursor.time = row.getUpdatedAt();
      cursor.id = row.getCaseId();
    }
    if (bytes.isEmpty()) return 0;
    try {
      List<ArchivePointer> addresses = db.archiveStorage().writeBatch(db.archiveNamespace(), bytes);
      if (addresses.size() != bytes.size())
        throw new IllegalStateException("Archive batch count mismatch");
      // 全批先回读校验；适配器返回成功不等于对象内容与期望一致。
      for (int i = 0; i < bytes.size(); i++) {
        ArchivePointer address = addresses.get(i);
        if (address == null
            || address.length != bytes.get(i).length
            || !FileArchiveStorage.sha256(bytes.get(i)).equals(address.digest)
            || !Arrays.equals(
                bytes.get(i), db.archiveStorage().read(db.archiveNamespace(), address)))
          throw new IllegalStateException("Archive verification mismatch");
      }
      int committed = 0;
      for (int i = 0; i < payloads.size(); i++) {
        final int at = i;
        boolean done =
            db.tx(
                c -> {
                  ArchivePayload original = payloads.get(at);
                  CaseRecord locked = db.mapper(CaseMapper.class).lockById(original.caseId);
                  if (locked == null || locked.getArchivedAt() != 0) return false;
                  ArchivePayload current = snapshot(original.caseId, before, now);
                  if (current == null || !Json.digest(current).equals(Json.digest(original)))
                    return false;
                  List<String> ids = workIds(original.caseId);
                  mapper().retireWork(original.caseId, ids, now);
                  // retireWork持有相应工作行锁；并发领取已获租约或新出现死信时本次退出，不能清空。
                  if (mapper().blockingWork(original.caseId, now)
                      || mapper().blockingLegacyWork(ids, now))
                    throw new IllegalStateException("Work changed while archiving");
                  if (mapper().archive(original.caseId, addresses.get(at), now) != 1)
                    throw new IllegalStateException("Archive race");
                  mapper().clearEvidence(original.caseId);
                  mapper().clearChecks(original.caseId);
                  archiveInbox(original.caseId, now);
                  mapper().deleteTasks(original.caseId);
                  mapper().deleteHistory(original.caseId);
                  return true;
                });
        if (done) {
          committed++;
          metrics.work(ARCHIVE_OK);
        } else metrics.work(ARCHIVE_SKIPPED);
      }
      return committed;
    } catch (RuntimeException e) {
      metrics.work(ARCHIVE_ERROR);
      throw e;
    }
  }
  /** 归档后治理第一批：只清理已归档且超过保留期的认定流水，未归档数据永不删除。 */
  public synchronized int governOnce(long now) {
    if (!policy.getGovernanceEnabled()) return 0;
    try {
      int total = 0;
      if (policy.getOutcomeRetentionMs() > 0) {
        List<CaseRecord> rows =
            db.read(
                c ->
                    mapper()
                        .governanceCases(
                            now - policy.getOutcomeRetentionMs(),
                            policy.getGovernanceBatchSize()));
        if (!rows.isEmpty()) {
          List<String> ids = new ArrayList<>();
          for (CaseRecord row : rows) ids.add(row.getCaseId());
          Integer deleted =
              db.tx(
                  c -> {
                    mapper().deleteOutcomeEvidence(ids);
                    mapper().deleteOutcomeTask(ids);
                    return mapper().deleteOutcomes(ids);
                  });
          total += deleted == null ? 0 : deleted;
        }
      }
      if (policy.getTombstoneRetentionMs() > 0) {
        List<TombstoneRow> rows =
            db.read(
                c ->
                    mapper()
                        .expiredTombstones(
                            now - policy.getTombstoneRetentionMs(),
                            policy.getGovernanceBatchSize()));
        if (!rows.isEmpty()) {
          List<String> keys = new ArrayList<>();
          for (TombstoneRow row : rows) keys.add(row.eventKey);
          Integer deleted = db.tx(c -> mapper().deleteTombstones(keys));
          total += deleted == null ? 0 : deleted;
        }
      }
      metrics.work(GOVERNANCE_OK);
      return total;
    } catch (RuntimeException e) {
      metrics.work(GOVERNANCE_ERROR);
      throw e;
    }
  }
  /**
   * 安全清理冷存储孤立段。
   *
   * <p>治理规则是：只处理超过保护宽限期的段，先批量查询validation_case的archive_key引用，
   * 再删除既未被引用也不是新写入半成品的jsonl或partial文件。被任何实例引用的段永不删除。
   */
  public synchronized int cleanupArchiveSegments(long now) {
    if (!policy.getSegmentCleanupEnabled()) return 0;
    ArchiveStorage storage = db.archiveStorage();
    if (!(storage instanceof ArchiveSegmentGovernor)) {
      // 对象存储适配方未实现治理SPI时保持文件原状；这不是平台错误，不触发异常指标。
      return 0;
    }
    ArchiveSegmentGovernor governor = (ArchiveSegmentGovernor) storage;
    try {
      long modifiedBefore = now - policy.getOrphanSegmentGraceMs();
      List<ArchiveSegment> segments =
          governor.listSegments(
              db.archiveNamespace(), modifiedBefore, policy.getSegmentCleanupBatchSize());
      int deleted = 0;
      if (!segments.isEmpty()) {
        List<String> keys = new ArrayList<>();
        for (ArchiveSegment segment : segments) keys.add(segment.key);
        Set<String> referenced =
            new HashSet<>(db.read(c -> mapper().referencedArchiveKeys(keys)));
        for (ArchiveSegment segment : segments) {
          if (referenced.contains(segment.key)) continue;
          if (governor.deleteSegment(db.archiveNamespace(), segment, modifiedBefore)) {
            deleted++;
            metrics.work(ARCHIVE_SEGMENT_DELETED);
          }
        }
      }
      metrics.work(ARCHIVE_SEGMENT_CLEAN_OK);
      return deleted;
    } catch (RuntimeException e) {
      metrics.work(ARCHIVE_SEGMENT_CLEAN_ERROR);
      throw e;
    }
  }
  /**
   * 冷数据最终到期：删除超过保留期的已归档实例和全部运行明细。
   *
   * <p>删除前在实例行锁内复核归档时间、OPEN异常、有效工作租约和未投递通知；
   * 所有子表删除与主行删除保持同一事务。归档段文件不在本事务删除，只释放数据库引用，
   * 后续由孤立段治理在保护宽限期后回收。
   */
  public synchronized int expireArchivedCases(long now) {
    if (!policy.getCaseExpiryEnabled()) return 0;
    long before = now - policy.getColdRetentionMs();
    List<CaseRecord> rows =
        db.read(
            c ->
                mapper()
                    .expiredArchivedCases(
                        before,
                        expiryCursor.time,
                        expiryCursor.id,
                        policy.getCaseExpiryBatchSize()));
    if (rows.isEmpty()) {
      // 到达索引末尾后重置游标并立即补查一次；时钟推进产生的新到期数据不需要等待两轮。
      if (expiryCursor.time != 0 || !expiryCursor.id.isEmpty()) {
        expiryCursor.time = 0;
        expiryCursor.id = "";
        rows =
            db.read(
                c ->
                    mapper()
                        .expiredArchivedCases(
                            before,
                            expiryCursor.time,
                            expiryCursor.id,
                            policy.getCaseExpiryBatchSize()));
      }
      if (rows.isEmpty()) return 0;
    }
    int expired = 0;
    try {
      for (CaseRecord row : rows) {
        final String caseId = row.getCaseId();
        boolean done =
            db.tx(
                c -> {
                  CaseRecord locked = db.mapper(CaseMapper.class).lockById(caseId);
                  if (locked == null
                      || locked.getArchivedAt() == 0
                      || locked.getArchivedAt() > before
                      || mapper().openFinding(caseId)
                      || mapper().blockingWork(caseId, now)
                      || mapper()
                          .blockingLegacyWork(
                              Collections.singletonList("case-deadline:" + caseId), now))
                    return false;
                  deleteCaseRows(caseId);
                  return mapper().deleteCase(caseId) == 1;
                });
        if (done) {
          expired++;
          metrics.work(ARCHIVE_CASE_EXPIRED);
        } else metrics.work(ARCHIVE_CASE_EXPIRE_SKIPPED);
        expiryCursor.time = row.getArchivedAt();
        expiryCursor.id = row.getCaseId();
      }
      metrics.work(ARCHIVE_CASE_EXPIRE_OK);
      return expired;
    } catch (RuntimeException e) {
      metrics.work(ARCHIVE_CASE_EXPIRE_ERROR);
      throw e;
    }
  }
  /** 按依赖顺序删除一个实例的运行明细；调用方必须持有实例行锁并已完成阻塞复核。 */
  private void deleteCaseRows(String caseId) {
    List<String> ids = Collections.singletonList(caseId);
    // 先删工作审计再删工作行，审计可用工作行推导work_id；随后清理可选远程执行缓存。
    mapper().deleteWorkOperations(caseId);
    mapper().deleteDurableWork(caseId);
    mapper().deleteSdkRulesByCase(caseId);
    mapper().deleteSdkEvidenceByCase(caseId);
    mapper().deleteSdkResultsByCase(caseId);
    mapper().deleteSdkExecutionsByCase(caseId);
    // 通知事件是实例索引，批次头保留为渠道投递审计。
    mapper().deleteNotificationEventsByCase(caseId);
    // 认定流水、异常处理、任务与证据均为实例明细，随冷数据一起最终删除。
    mapper().deleteOutcomeEvidence(ids);
    mapper().deleteOutcomeTask(ids);
    mapper().deleteOutcomes(ids);
    mapper().deleteTombstonesByCase(caseId);
    mapper().deleteInbox(caseId);
    mapper().deleteHistory(caseId);
    mapper().deleteCheckResultsByCase(caseId);
    mapper().deleteTasks(caseId);
    mapper().deleteEvidenceByCase(caseId);
    mapper().deleteFindingsByCase(caseId);
  }
  /** 不同终态使用不同保留期，OPEN异常永远不会仅因时间经过而归档。 */
  private long retention(String status) {
    if (Arrays.asList("MATCH", "PASS", "OBSERVED").contains(status))
      return policy.getSuccessRetentionMs();
    return "MISSING".equals(status)
        ? policy.getMissingRetentionMs()
        : policy.getResolvedRetentionMs();
  }
  /** 计算单个实例的最终保留期；场景覆盖值优先，空值继承部署配置。 */
  private long retention(LifecycleCandidate row) {
    Long override =
        Arrays.asList("MATCH", "PASS", "OBSERVED").contains(row.getStatus())
            ? row.getSuccessRetentionMs()
            : "MISSING".equals(row.getStatus())
                ? row.getMissingRetentionMs()
                : row.getResolvedRetentionMs();
    return override == null ? retention(row.getStatus()) : override;
  }
  /** 在一致性读或实例锁内二次验证终态、处理状态、待执行任务、消息租约与容量。 */
  private ArchivePayload snapshot(String id, long before, long now) {
    LifecycleCandidate row = mapper().candidateById(id);
    if (row == null
        || row.getArchivedAt() != 0
        || "WAIT".equals(row.getStatus())
        || retention(row) == 0
        || row.getUpdatedAt() > now - retention(row)
        || mapper().waitingTasks(id)) return null;
    PlatformSqlMapper sql = db.mapper(PlatformSqlMapper.class);
    FindingRow finding = sql.finding(id);
    boolean success = Arrays.asList("MATCH", "PASS", "OBSERVED").contains(row.getStatus());
    if ((!success && finding == null)
        || (finding != null
            && ("OPEN".equals(finding.resolution)
                || finding.updatedAt > now - retention(row)))) return null;
    if (mapper().blockingWork(id, now) || mapper().blockingLegacyWork(workIds(id), now))
      return null;
    // JSON字符串再序列化会产生转义，6字节/字符保守预估；完整长度还会在序列化后检查。
    if (mapper().payloadCharacters(id) > policy.getMaxEntryBytes() / 6) {
      metrics.work(ARCHIVE_OVERSIZE);
      return null;
    }
    ArchivePayload p = new ArchivePayload();
    p.namespace = db.archiveNamespace();
    p.caseId = id;
    p.evidence = sql.evidence(id);
    p.tasks = sql.tasks(id);
    p.history = sql.history(id);
    for (TaskRow task : sql.tasks(id)) p.checks.addAll(sql.checks(task.taskId));
    return p;
  }
  /** 把实例的去重账本压缩为墓碑；事件键和摘要保持不变，重投仍可幂等或报冲突。 */
  private void archiveInbox(String caseId, long now) {
    List<InboxRow> rows = mapper().inboxByCase(caseId);
    if (rows.isEmpty()) return;
    mapper().deleteTombstonesByCase(caseId);
    List<TombstoneRow> tombstones = new ArrayList<>();
    for (InboxRow row : rows) {
      TombstoneRow tombstone = new TombstoneRow();
      tombstone.eventKey = row.eventKey;
      tombstone.digest = row.digest;
      tombstone.caseId = row.caseId;
      tombstone.archivedAt = now;
      tombstones.add(tombstone);
    }
    mapper().insertTombstones(tombstones);
    mapper().deleteInbox(caseId);
  }
  /** 用确定消息键兼容历史无case_id消息；新消息直接使用case_id索引。 */
  private List<String> workIds(String id) {
    List<String> ids = new ArrayList<>();
    ids.add("case-deadline:" + id);
    for (TaskRow task : db.mapper(PlatformSqlMapper.class).tasks(id)) {
      ids.add("task-deadline:" + task.taskId);
      ids.add("dispatch:" + task.taskId);
    }
    return ids;
  }
  /** 获取固定数据库的类型化Mapper。 */
  private LifecycleMapper mapper() {
    return db.mapper(LifecycleMapper.class);
  }
}

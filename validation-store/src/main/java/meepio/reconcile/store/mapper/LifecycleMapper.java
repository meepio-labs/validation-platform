package meepio.reconcile.store.mapper;

import meepio.reconcile.store.archive.ArchivePointer;
import meepio.reconcile.store.entity.CaseRecord;
import meepio.reconcile.store.entity.LifecycleCandidate;
import meepio.reconcile.store.entity.StorageRows.InboxRow;
import meepio.reconcile.store.entity.StorageRows.TombstoneRow;
import meepio.reconcile.store.entity.StorageRows.TaskRow;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 生命周期专用SQL；按状态时间索引游标、小批候选和实例主键操作，禁止无界全表清理。 */
public interface LifecycleMapper {
  /** 按指定终态的保留截止时间翻页；不可处理候选也推进游标，避免头部长期阻塞。 */
  List<CaseRecord> candidates(
      @Param("status") String status,
      @Param("before") long before,
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
  /** 计算部署默认值与当前终态场景覆盖值中的最小保留期，得到最晚候选截止时间。 */
  long minimumRetention(
      @Param("status") String status, @Param("retention") long retention);
  /** 按实例读取当前状态及所属场景覆盖值，归档提交前用它复核最终保留期。 */
  LifecycleCandidate candidateById(@Param("caseId") String caseId);
  /** 估算证据/报告字符串UTF-8上界；超大实例跳过归档并发出指标，不一次装入整库。 */
  long payloadCharacters(@Param("caseId") String caseId);
  /** 是否存在仍在等待报告的任务，TIMEOUT仅在异常处理关闭后才能归档。 */
  boolean waitingTasks(@Param("caseId") String caseId);
  /** 尚有租约、死信或待发通知批次时不能清理；通知通过event/delivery关联。普通终态调度可原子终止。 */
  boolean blockingWork(@Param("caseId") String caseId, @Param("now") long now);
  /** 兼容旧消息没有case_id的情况，精确用确定的work_id检查，不解析全队列。 */
  boolean blockingLegacyWork(@Param("ids") List<String> ids, @Param("now") long now);
  /** 持有实例锁、复验快照并确认没有有效租约后，停止该实例剩余的派发/到期调度。 */
  int retireWork(
      @Param("caseId") String caseId, @Param("ids") List<String> ids, @Param("now") long now);
  /** 提交归档指针；与下方大字段清空保持同一数据库事务。 */
  int archive(
      @Param("caseId") String caseId, @Param("p") ArchivePointer pointer, @Param("now") long now);
  /** 只清空证据大字段；侧、时间、认证身份等元数据继续支持索引及历史引用。 */
  int clearEvidence(@Param("caseId") String caseId);
  /** 只清空报告大字段；状态、reason_code和rule_id保留，现有看板统计不改变。 */
  int clearChecks(@Param("caseId") String caseId);
  /** 归档前读取实例全部去重账本行，后续只保留事件键与摘要墓碑。 */
  List<InboxRow> inboxByCase(@Param("caseId") String caseId);
  /** 删除同实例旧墓碑，避免异常补数据时主键冲突；调用者必须与重插同事务。 */
  int deleteTombstonesByCase(@Param("caseId") String caseId);
  /** 批量写入去重墓碑，只保留幂等冲突判定所需身份与摘要。 */
  int insertTombstones(@Param("rows") List<TombstoneRow> rows);
  /** 删除原始去重账本；归档快照与墓碑已完整保存其幂等身份。 */
  int deleteInbox(@Param("caseId") String caseId);
  /** 删除任务元数据；归档快照保留完整TaskRow供详情回读。 */
  int deleteTasks(@Param("caseId") String caseId);
  /** 删除异常历史明细；归档快照保留完整HistoryRow供详情回读。 */
  int deleteHistory(@Param("caseId") String caseId);
  /** RocketMQ补偿：只查超出缓冲仍WAIT的实例，按deadline索引游标推进。 */
  List<CaseRecord> overdueCases(
      @Param("before") long before,
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
  /** 任务超时补偿使用独立status/deadline索引，不读取采集JSON。 */
  List<TaskRow> overdueTasks(
      @Param("before") long before,
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
  /** 治理第一批：读取已归档且超过流水保留期的实例，删除其追加认定事件。 */
  List<CaseRecord> governanceCases(@Param("before") long before, @Param("limit") int limit);
  /** 删除认定事件中的数据侧引用，必须先于认定头删除。 */
  int deleteOutcomeEvidence(@Param("ids") List<String> ids);
  /** 删除认定事件中的任务快照，必须先于认定头删除。 */
  int deleteOutcomeTask(@Param("ids") List<String> ids);
  /** 删除认定事件头，返回本批清理的流水行数。 */
  int deleteOutcomes(@Param("ids") List<String> ids);
  /** 治理第二批：读取超过墓碑保留期的去重事件键。 */
  List<TombstoneRow> expiredTombstones(@Param("before") long before, @Param("limit") int limit);
  /** 批量查询当前仍被实例指针引用的归档段键；段回收必须以此为唯一引用依据。 */
  List<String> referencedArchiveKeys(@Param("keys") List<String> keys);
  /** 删除到期墓碑，返回本批清理行数。 */
  int deleteTombstones(@Param("keys") List<String> keys);
  /** 冷数据到期：按归档时间和实例主键游标读取候选，避免头部阻塞或OFFSET扫表。 */
  List<CaseRecord> expiredArchivedCases(
      @Param("before") long before,
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
  /** 当前存在OPEN人工异常时禁止冷数据删除，防止仍在处理的问题被清理。 */
  boolean openFinding(@Param("caseId") String caseId);
  /** 删除实例相关人工补投审计；必须先于durable_work删除，用其行推导work_id。 */
  int deleteWorkOperations(@Param("caseId") String caseId);
  /** 删除实例相关持久调度工作，兼容历史无case_id的实例到期工作键。 */
  int deleteDurableWork(@Param("caseId") String caseId);
  /** 删除可选远程执行任务的规则快照；必须先于远程任务头删除。 */
  int deleteSdkRulesByCase(@Param("caseId") String caseId);
  /** 删除可选远程执行任务的证据快照；必须先于远程任务头删除。 */
  int deleteSdkEvidenceByCase(@Param("caseId") String caseId);
  /** 删除可选远程执行任务的报告缓存；必须先于远程任务头删除。 */
  int deleteSdkResultsByCase(@Param("caseId") String caseId);
  /** 删除可选远程执行任务头；普通内置执行没有行，删除零行是正常结果。 */
  int deleteSdkExecutionsByCase(@Param("caseId") String caseId);
  /** 删除通知批次中的实例事件索引；已完成批次头保留为渠道投递审计。 */
  int deleteNotificationEventsByCase(@Param("caseId") String caseId);
  /** 删除异常当前状态；冷数据到期时必须已非OPEN。 */
  int deleteFindingsByCase(@Param("caseId") String caseId);
  /** 删除采集证据行；归档快照已超过冷保留期，不再支持详情回读。 */
  int deleteEvidenceByCase(@Param("caseId") String caseId);
  /** 删除逐规则结果行；归档快照已超过冷保留期，不再支持详情回读。 */
  int deleteCheckResultsByCase(@Param("caseId") String caseId);
  /** 删除实例主行，同时释放归档段引用；段文件由独立治理任务安全回收。 */
  int deleteCase(@Param("caseId") String caseId);
}

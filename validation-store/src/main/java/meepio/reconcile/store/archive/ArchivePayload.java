package meepio.reconcile.store.archive;

import meepio.reconcile.store.entity.StorageRows.*;
import java.util.*;

/** 一次实例的不可变采集、任务与异常历史快照；按批次存入归档段，规则及可查询摘要仍在数据库。 */
public final class ArchivePayload {
  /** 当前格式：1包含证据与检查，2追加任务与异常历史；不兼容格式必须报错。 */
  public int format = 2;
  /** 可信数据库对应的归档命名空间，防止跨租户错误引用。 */
  public String namespace;
  /** 实例编号，与数据库指针共同校验。 */
  public String caseId;
  /** 按side排序的各侧完整采集快照。 */
  public List<EvidenceRow> evidence = new ArrayList<>();
  /** 按任务及规则顺序排列的完整检查结果。 */
  public List<CheckRow> checks = new ArrayList<>();
  /** 归档时的任务元数据；治理删除validation_task后仍能重建详情。 */
  public List<TaskRow> tasks = new ArrayList<>();
  /** 归档时的异常处理轨迹；治理删除validation_finding_history后仍能展示处理过程。 */
  public List<HistoryRow> history = new ArrayList<>();
}

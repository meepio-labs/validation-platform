package meepio.reconcile.api.model;

import java.util.*;

/** 小时级统计聚合协议。聚合表只保存维度和计数，不保存采集正文或规则证据。 */
public final class StatisticsModels {
  /** 工具容器不需要实例化。 */
  private StatisticsModels() {}

  /** 统计任务运行状态；用于判断聚合数据是否可以服务本次查询。 */
  public static class JobState {
    /** 统计任务标识；当前每个数据库使用固定值 platform。 */
    public String jobId;
    /** 增量扫描上一条 updated_at，单位毫秒。 */
    public long lastScannedUpdatedAt;
    /** 增量扫描同时间戳时的上一条 case_id，保证二元游标稳定。 */
    public String lastScannedCaseId;
    /** 已完成聚合的数据时间上界，包含该毫秒。 */
    public long completedThrough;
    /** 最近一次成功运行时间。 */
    public long lastRunAt;
    /** 最近一次状态更新时间。 */
    public long updatedAt;
    /** 当前持有统计任务租约的服务实例标识；空闲时为null。 */
    public String leaseOwner;
    /** 统计任务租约到期时间，Unix毫秒；0表示没有实例持有。 */
    public long leaseExpiresAt;
  }

  /** 实例小时聚合行。 */
  public static class CaseStatRow {
    /** 小时桶下界，包含。 */
    public long bucketAt;
    /** 应用标识。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 不可变规则计划键。 */
    public String planKey;
    /** 对外展示的规则计划标识。 */
    public String planId;
    /** 数据采集阶段。 */
    public String stage;
    /** 双边比对、单边校验或只观察。 */
    public String validationType;
    /** 实例当前状态。 */
    public String status;
    /** 人工处理状态；没有异常时为空字符串。 */
    public String resolution;
    /** 当前维度组合的实例数。 */
    public long caseCount;
  }

  /** 异常规则小时聚合行。 */
  public static class CheckStatRow {
    /** 小时桶下界，包含。 */
    public long bucketAt;
    /** 应用标识。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 不可变规则计划键。 */
    public String planKey;
    /** 对外展示的规则计划标识。 */
    public String planId;
    /** 检查项标识。 */
    public String checkId;
    /** 异常原因码；缺失时为空字符串。 */
    public String reasonCode;
    /** FAIL/ERROR/UNCOMPARABLE/SKIP。 */
    public String status;
    /** 规则是否必选。 */
    public boolean required;
    /** 当前维度组合的规则结果数。 */
    public long checkCount;
    /** 当前维度组合影响的去重实例数。 */
    public long caseCount;
  }

  /** 覆盖率小时聚合输入行，按实例计算后再落库。 */
  public static class CoverageCaseRow {
    /** 对账实例标识。 */
    public String caseId;
    /** 不可变规则计划键。 */
    public String planKey;
    /** 是否存在 OPEN 声明。 */
    public boolean declared;
    /** 是否存在任一侧 RESULT 上报。 */
    public boolean reported;
  }

  /** 覆盖率小时聚合输入行，按实例和数据侧计算后再落库。 */
  public static class CoverageSideRow {
    /** 对账实例标识。 */
    public String caseId;
    /** 不可变规则计划键。 */
    public String planKey;
    /** 数据侧角色。 */
    public String side;
    /** 是否存在 OPEN 声明。 */
    public boolean declared;
    /** 该侧是否已上报 RESULT。 */
    public boolean reported;
  }

  /** 覆盖率小时聚合行。 */
  public static class CoverageStatRow {
    /** 小时桶下界，包含。 */
    public long bucketAt;
    /** 应用标识。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 不可变规则计划键。 */
    public String planKey;
    /** CASE 表示实例级，SIDE 表示数据侧级。 */
    public String coverageLevel;
    /** 数据侧；实例级行固定为空字符串。 */
    public String side;
    /** 存在 OPEN 声明的实例数。 */
    public long declaredCases;
    /** 收到至少一侧 RESULT 的实例数。 */
    public long reportedCases;
    /** 有声明但没有任何 RESULT 的实例数。 */
    public long declaredWithoutResult;
    /** 未声明但直接上报 RESULT 的实例数。 */
    public long undeclaredWithResult;
    /** 声明实例按计划应报的数据侧样本数。 */
    public long expectedSideSamples;
    /** 声明实例实际到达且属于应报侧的样本数。 */
    public long reportedSideSamples;
  }

  /** 增量扫描到的实例更新事件。 */
  public static class UpdatedCaseRow {
    /** 对账实例标识。 */
    public String caseId;
    /** 应用标识。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 实例创建时间，用于定位小时桶。 */
    public long createdAt;
    /** 实例最近更新时间，用于增量扫描。 */
    public long updatedAt;
  }

  /** 跨租户运维总览请求。 */
  public static class TenantOperationsQuery {
    /** 统计时间下界，包含。 */
    public long fromAt;
    /** 统计时间上界，不包含。 */
    public long toAt;
  }

  /** 跨租户运维总览中的场景摘要。 */
  public static class TenantSceneSummary {
    /** 应用标识。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 实例总数。 */
    public long total;
    /** MATCH/PASS/DIFF 数量。 */
    public long compared;
    /** DIFF 数量。 */
    public long diff;
    /** 等待、缺数或执行异常数量。 */
    public long abnormal;
    /** DIFF / compared；分母为零时为 null。 */
    public Double differenceRate;
  }

  /** 跨租户运维总览中的租户摘要。 */
  public static class TenantSummary {
    /** 租户标识；单租户部署返回 default。 */
    public String tenantId;
    /** 聚合数据是否覆盖整个查询窗口。 */
    public boolean statisticsReady;
    /** 聚合已完成的数据时间上界，包含。 */
    public long aggregateReadyBefore;
    /** 实例总数。 */
    public long total;
    /** MATCH/PASS/DIFF 数量。 */
    public long compared;
    /** DIFF 数量。 */
    public long diff;
    /** WAIT/MISSING/UNCOMPARABLE/ERROR 数量。 */
    public long waitingErrorOrMissing;
    /** DIFF / compared；分母为零时为 null。 */
    public Double differenceRate;
    /** 场景级摘要。 */
    public List<TenantSceneSummary> scenes = new ArrayList<>();
  }

  /** 跨租户运维总览响应。 */
  public static class TenantOperationsOverview {
    /** 服务端生成时间。 */
    public long generatedAt;
    /** 查询时间下界。 */
    public long fromAt;
    /** 查询时间上界。 */
    public long toAt;
    /** 各租户摘要，顺序与部署配置一致。 */
    public List<TenantSummary> tenants = new ArrayList<>();
  }
}

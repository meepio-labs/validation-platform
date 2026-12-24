package meepio.reconcile.store.entity;

/** 配置管理关系实体；快照不可变，场景头通过序号防止覆盖并发编辑。 */
public final class ManagedRows {
  /** 仅作为实体命名空间。 */
  private ManagedRows() {}
  /** 场景管理当前状态与草稿发布指针。 */
  @com.baomidou.mybatisplus.annotation.TableName("managed_scene")
  public static class SceneRow {
    /** 应用和场景的摘要主键。 */
    @com.baomidou.mybatisplus.annotation.TableId(
        type = com.baomidou.mybatisplus.annotation.IdType.INPUT)
    public String sceneKey;
    /** 场景归属应用。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 场景展示名称。 */
    @com.baomidou.mybatisplus.annotation.TableField(
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    public String title;
    /** 负责人标识，仅展示不作为认证依据。 */
    @com.baomidou.mybatisplus.annotation.TableField(
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    public String owner;
    /** 场景用途说明。 */
    @com.baomidou.mybatisplus.annotation.TableField(
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    public String description;
    /** DRAFT、ACTIVE、PAUSED或OFFLINE。 */
    public String status;
    /** 每次保存发布或状态修改递增的并发控制序号。 */
    public long revision;
    /** 当前编辑草稿的不可变快照键。 */
    public String draftKey;
    /** 当前已发布快照键，未发布时为空。 */
    public String publishedKey;
    /** 当前已发布计划标识。 */
    public String publishedPlanId;
    /** 当前草稿的验证类型，用于列表。 */
    @com.baomidou.mybatisplus.annotation.TableField(
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    public String validationType;
    /** 当前草稿采集点数量。 */
    public int pointCount;
    /** 当前草稿的采样比例。 */
    public double sampleRate;
    /** 首次保存时刻，Unix毫秒。 */
    public long createdAt;
    /** 最后修改时刻，Unix毫秒。 */
    public long updatedAt;
    /** 成功类在线保留毫秒；null继承部署默认，0表示本场景不归档。 */
    @com.baomidou.mybatisplus.annotation.TableField(
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    public Long successRetentionMs;
    /** 已关闭异常类在线保留毫秒；null继承部署默认，0表示本场景不归档。 */
    @com.baomidou.mybatisplus.annotation.TableField(
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    public Long resolvedRetentionMs;
    /** 已关闭缺边类在线保留毫秒；null继承部署默认，0表示本场景不归档。 */
    @com.baomidou.mybatisplus.annotation.TableField(
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    public Long missingRetentionMs;
  }
  /** 不可变配置快照，固定字段拍平。 */
  public static class DesignRow {
    /** 完整设计与冻结生成物的联合摘要，快照创建后不可修改。 */
    public String designKey;
    /** 场景归属应用。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 草稿或发布计划标识。 */
    public String planId;
    /** 验证输入形态。 */
    public String validationType;
    /** 实例等待数据时限，毫秒。 */
    public long evidenceTimeoutMs;
    /** 计划原始数据侧到认证身份的映射。 */
    public String sourcesJson;
    /** 采集批次。 */
    public String runId;
    /** 采集数据阶段。 */
    public String stage;
    /** 场景级确定性采样比例。 */
    public double sampleRate;
    /** CONTEXT或RULE关联方式。 */
    public String correlationMode;
    /** 配置式公共作用域方法签名。 */
    public String scopeMethod;
    /** 是否确认已有共享上下文传播。 */
    public boolean sharedContextProvided;
    /** 上下文通道配置集合；独立于投递与业务快照，旧记录为空表示全部关闭。 */
    public String propagationJson;
    /** SYNC或ASYNC投递模式。 */
    public String deliveryMode;
    /** 满队列丢弃或调用线程执行。 */
    public String overflowPolicy;
    /** 每个投递线程池的线程数。 */
    public int workerThreads;
    /** 每个投递线程池的队列容量。 */
    public int queueCapacity;
    /** 最多发送次数。 */
    public int sendAttempts;
    /** 投递等待预算，毫秒。 */
    public long sendTimeoutMs;
    /** 采集快照字节上限。 */
    public int maxSnapshotBytes;
    /** 采集快照嵌套深度上限。 */
    public int maxSnapshotDepth;
    /** 关闭排空等待预算，毫秒。 */
    public long shutdownTimeoutMs;
    /** 附加脱敏测试向量和预期结果，不进入SDK配置。 */
    public String fixturesJson;
    /** 发布时冻结的SDK配置产物，草稿为空，不重新试算生成历史下载内容。 */
    public String reconcileJson;
    /** 快照首次保存时间，Unix毫秒。 */
    public long createdAt;
  }
  /** 不可变设计的采集绑定及样例。 */
  public static class CaptureRow {
    /** 所属不可变设计快照。 */
    public String designKey;
    /** 采集点顺序，从零开始。 */
    public int ordinal;
    /** SDK采集绑定标识。 */
    public String bindingId;
    /** 原始绑定中的应用标识。 */
    public String appId;
    /** 原始绑定中的场景标识。 */
    public String sceneId;
    /** 原始绑定中的计划标识。 */
    public String planId;
    /** 数据侧角色。 */
    public String side;
    /** 原始绑定批次。 */
    public String runId;
    /** 原始绑定阶段。 */
    public String stage;
    /** 原始绑定关联方式。 */
    public String correlationMode;
    /** 统一关联字段名到JSON Pointer的映射。 */
    public String keyPathsJson;
    /** 关联字段标准化方式映射。 */
    public String keyTransformsJson;
    /** 结果字段路径。 */
    public String resultPath;
    /** 计算依据路径。 */
    public String contextPath;
    /** 稳定业务观测时间路径。 */
    public String observedAtPath;
    /** 原始绑定采样比例。 */
    public double sampleRate;
    /** 该侧允许上报的认证身份。 */
    public String principal;
    /** 采集方法的完整签名。 */
    public String methodSignature;
    /** RETURN或AFTER_COMMIT。 */
    public String timing;
    /** 该采集点的脱敏args/result/context输入样例。 */
    public String sampleJson;
  }
  /** 不可变设计的规则表达式。 */
  public static class RuleRow {
    /** 所属不可变设计快照。 */
    public String designKey;
    /** 规则顺序，未完成草稿也可按顺序保存。 */
    public int ordinal;
    /** 计划内检查标识。 */
    public String checkId;
    /** 字段比对或断言等规则模式。 */
    public String ruleMode;
    /** 规则实现标识。 */
    public String validatorId;
    /** 兼容原子算子名称。 */
    public String ruleType;
    /** 所属执行器引用。 */
    public String executorRef;
    /** 是否参与必需规则认定。 */
    public boolean requiredFlag;
    /** 嵌套算子和字段路径等动态表达式，不含顶层文本脚本。 */
    public String expressionJson;
    /** 顶层Lua脚本正文，独立保存。 */
    public String scriptContent;
  }
  /** 不可变设计的执行器配置。 */
  public static class ExecutorRow {
    /** 所属不可变设计快照。 */
    public String designKey;
    /** 执行器字典的键。 */
    public String mapKey;
    /** 执行器内部引用标识。 */
    public String executorRef;
    /** 执行者身份。 */
    public String principal;
    /** 可选受信远程地址。 */
    public String endpoint;
    /** 执行方式。 */
    public String executorType;
    /** 规则执行超时毫秒数。 */
    public long timeoutMs;
  }
  /** 场景操作历史及对应快照。 */
  public static class HistoryRow {
    /** 所属管理场景。 */
    public String sceneKey;
    /** 该次操作完成后的并发控制序号。 */
    public long revision;
    /** SAVE、COPY、PUBLISH、PAUSE、RESUME、OFFLINE或RESTORE。 */
    public String operation;
    /** 操作后的平台状态。 */
    public String status;
    /** 该次操作对应的设计快照。 */
    public String designKey;
    /** 认证后的实际操作者。 */
    public String actor;
    /** 操作说明。 */
    public String note;
    /** 操作时刻，Unix毫秒。 */
    public long createdAt;
  }
  /** 内置发布审批单；申请时冻结设计快照，审批通过后只能发布该快照。 */
  @com.baomidou.mybatisplus.annotation.TableName("publish_approval")
  public static class ApprovalRow {
    /** 审批单摘要键，由场景、申请序号和冻结快照共同生成。 */
    @com.baomidou.mybatisplus.annotation.TableId(
        type = com.baomidou.mybatisplus.annotation.IdType.INPUT)
    public String approvalKey;
    /** 所属管理场景摘要键。 */
    public String sceneKey;
    /** 场景归属应用，便于列表过滤和审计。 */
    public String appId;
    /** 应用内场景标识。 */
    public String sceneId;
    /** 申请发布使用的规则计划标识。 */
    public String planId;
    /** 申请时的场景并发序号；发布前必须仍未变化。 */
    public long expectedRevision;
    /** 申请冻结的设计与生成物联合摘要。 */
    public String contentDigest;
    /** 申请时保存的不可变设计快照，审批通过后发布该键。 */
    public String designKey;
    /** 冻结的完整试算结果，审批发布时不再依赖当前草稿。 */
    public String previewJson;
    /** PENDING、APPROVED、REJECTED、CANCELLED或EXPIRED。 */
    public String status;
    /** 提交发布申请的认证主体。 */
    public String applicant;
    /** 做出审批结论的认证主体。 */
    public String approver;
    /** 申请说明，用于审批上下文。 */
    public String applicationNote;
    /** 审批结论说明，用于审计。 */
    public String decisionNote;
    /** 外部审批系统单号；内置审批流允许为空。 */
    public String externalTicketId;
    /** 申请时刻，Unix毫秒。 */
    public long createdAt;
    /** 审批结论时刻，Unix毫秒。 */
    public long decidedAt;
    /** 审批通过并实际发布时刻，Unix毫秒。 */
    public long publishedAt;
  }
}

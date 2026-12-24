package meepio.reconcile.server.approval;

/** 发布审批请求。内容摘要用于审批服务核对批准对象与最终发布对象一致。 */
public final class PublishApproval {
  /** 发起发布的管理员主体，来自服务端可信认证，不接受请求正文覆盖。 */
  public String principal;
  /** 场景归属应用，用于审批服务按应用路由审批人。 */
  public String appId;
  /** 对账场景标识，用于审批服务定位申请单与数据范围。 */
  public String sceneId;
  /** 本次发布的不可变计划标识。 */
  public String planId;
  /** 待发布计划内容摘要，审批通过后平台必须发布相同摘要。 */
  public String contentDigest;
  /** 发布前草稿并发序号，用于识别审批后配置是否被修改。 */
  public long expectedRevision;
  /** 内置审批流生成的审批单键；仅服务端发布已审批快照时填充。 */
  public String approvalKey;
  /** 外部审批系统单号；外部实现可填充，发布审计时原样保存。 */
  public String externalTicketId;
  /**
   * 当前数据库事务内是否已经把审批单推进为APPROVED。
   *
   * <p>只允许ManagedDesignService在批准与发布同事务提交时设置。Database.read会开启独立只读事务，
   * 无法看到外层未提交的APPROVED状态；该标记用于保持原子发布，不改变审批单其他字段的数据库校验。
   */
  public boolean approvedInCurrentTransaction;
}

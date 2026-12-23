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
}

package meepio.reconcile.server.approval;

/** 发布审批扩展点。平台所有注册运行计划的入口都必须先调用该服务。 */
public interface PublishApprovalService {
  /** 校验发布申请已获可信审批；未批准或内容变化时抛出协议异常。 */
  void requireApproved(PublishApproval request);
}

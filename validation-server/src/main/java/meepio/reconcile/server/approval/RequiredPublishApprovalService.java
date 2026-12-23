package meepio.reconcile.server.approval;

import meepio.reconcile.api.exception.ProtocolException;

/** 生产强制审批模式下的兜底实现：未接外部审批服务时拒绝发布。 */
public final class RequiredPublishApprovalService implements PublishApprovalService {
  /** 强制审批已开启但没有可用审批实现，发布必须失败，不能静默降级为直接发布。 */
  @Override
  public void requireApproved(PublishApproval request) {
    throw new ProtocolException(503, "Publish approval provider is required");
  }
}

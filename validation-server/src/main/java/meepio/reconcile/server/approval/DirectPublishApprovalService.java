package meepio.reconcile.server.approval;

/** 本地联调默认实现：管理员已通过服务层认证，允许直接发布。 */
public final class DirectPublishApprovalService implements PublishApprovalService {
  /** 本地模式不模拟审批，也不生成虚假审批单号。 */
  @Override
  public void requireApproved(PublishApproval request) {
    // 空实现表示当前部署未启用审批；生产开启required后不会装配该对象。
  }
}

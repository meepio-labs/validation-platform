package meepio.reconcile.server.approval;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.entity.ManagedRows.ApprovalRow;
import meepio.reconcile.store.mapper.ManagedMapper;

/** 内置审批模式的发布校验器：只允许发布数据库中已批准的固定快照。 */
public final class BuiltinPublishApprovalService implements PublishApprovalService {
  /** 平台管理库；审批单与场景配置同库同事务读取。 */
  private final Database db;

  /** 注入平台管理库，服务实例由配置装配创建。 */
  public BuiltinPublishApprovalService(Database db) {
    this.db = db;
  }

  /** 校验审批单已批准且申请对象、内容摘要和场景序号完全一致。 */
  @Override
  public void requireApproved(PublishApproval request) {
    if (request == null) throw new ProtocolException(422, "缺少发布审批请求");
    if (request.approvalKey == null || request.approvalKey.trim().isEmpty())
      throw new ProtocolException(403, "内置审批模式必须使用已批准的审批单发布");
    db.read(
        c -> {
          ApprovalRow row = db.mapper(ManagedMapper.class).approval(request.approvalKey);
          if (row == null) throw new ProtocolException(404, "发布审批单不存在");
          if (!request.approvedInCurrentTransaction && !"APPROVED".equals(row.status))
            throw new ProtocolException(403, "发布审批单未通过：" + row.status);
          if (!row.sceneKey.equals(ManagedDesignApprovalKeys.sceneKey(request.appId, request.sceneId)))
            throw new ProtocolException(409, "审批单与发布场景不一致");
          if (!row.planId.equals(request.planId)
              || !row.contentDigest.equals(request.contentDigest)
              || row.expectedRevision != request.expectedRevision)
            throw new ProtocolException(409, "审批快照与发布内容不一致");
          if (request.externalTicketId != null
              && row.externalTicketId != null
              && !request.externalTicketId.equals(row.externalTicketId))
            throw new ProtocolException(409, "外部审批单号与平台审批单不一致");
          return null;
        });
  }
}

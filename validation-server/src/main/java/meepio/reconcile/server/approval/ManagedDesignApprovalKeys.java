package meepio.reconcile.server.approval;

import meepio.reconcile.api.support.Json;

/** 管理场景审批单键生成工具；键内容只来自服务端冻结对象。 */
public final class ManagedDesignApprovalKeys {
  /** 工具类不创建实例。 */
  private ManagedDesignApprovalKeys() {}

  /** 与场景管理使用同一算法生成场景摘要键。 */
  public static String sceneKey(String appId, String sceneId) {
    return Json.digest(java.util.Arrays.asList(appId, sceneId));
  }

  /** 生成审批单摘要键，包含场景、申请序号和冻结快照，保证不同申请不覆盖。 */
  public static String approvalKey(
      String appId, String sceneId, long expectedRevision, String designKey) {
    return Json.digest(
        java.util.Arrays.asList(appId, sceneId, Long.toString(expectedRevision), designKey));
  }
}

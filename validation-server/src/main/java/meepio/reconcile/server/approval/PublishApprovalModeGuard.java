package meepio.reconcile.server.approval;

import java.util.Map;
import meepio.reconcile.server.config.ValidationServerProperties;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * 发布审批模式守卫。
 *
 * <p>BUILTIN模式的管理入口、审批单表和发布校验器是一套固定语义，混入自定义审批服务会导致
 * “页面必须提交审批单”和“发布时执行另一套审批规则”互相矛盾。本守卫在单例装配完成后立即校验，
 * 防止带错误配置的服务实例启动成功。
 */
public final class PublishApprovalModeGuard implements SmartInitializingSingleton {
  /** 服务端部署配置，读取审批模式。 */
  private final ValidationServerProperties properties;
  /** Spring容器中的全部发布审批服务，key为Bean名称。 */
  private final Map<String, PublishApprovalService> services;

  /** 注入部署配置和容器内审批服务集合，校验延迟到全部单例创建完成后执行。 */
  public PublishApprovalModeGuard(
      ValidationServerProperties properties, Map<String, PublishApprovalService> services) {
    this.properties = properties;
    this.services = services;
  }

  /** 全部单例创建完成后执行模式校验；失败异常会让应用启动失败。 */
  @Override
  public void afterSingletonsInstantiated() {
    validate(properties, services);
  }

  /**
   * 校验审批模式与审批服务实现匹配。
   *
   * <p>BUILTIN模式只允许平台内置服务，避免外部实现绕过审批单、申请人和审批人隔离规则。
   * 其他模式继续允许业务方注入自定义审批服务，用于接入公司统一审批流。
   */
  public static void validate(
      ValidationServerProperties properties, Map<String, PublishApprovalService> services) {
    if (properties.getApproval().getMode() != ValidationServerProperties.ApprovalMode.BUILTIN)
      return;
    for (PublishApprovalService service : services.values()) {
      if (!(service instanceof BuiltinPublishApprovalService))
        throw new IllegalStateException(
            "validation.server.approval.mode=BUILTIN时不能同时注册自定义PublishApprovalService，请改用EXTERNAL模式");
    }
  }
}

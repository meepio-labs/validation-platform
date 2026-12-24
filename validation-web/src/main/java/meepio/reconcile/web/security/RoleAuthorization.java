package meepio.reconcile.web.security;

import java.util.EnumSet;

/** 服务层统一角色判定工具；入口路径授权之外，业务服务仍需执行第二道权限校验。 */
public final class RoleAuthorization {
  /** 可管理配置和通知的角色。 */
  private static final EnumSet<BearerAuthenticationFilter.Role> CONFIG_ADMINS =
      EnumSet.of(BearerAuthenticationFilter.Role.ADMIN, BearerAuthenticationFilter.Role.TENANT_ADMIN);
  /** 可执行运营动作的角色。 */
  private static final EnumSet<BearerAuthenticationFilter.Role> OPERATORS =
      EnumSet.of(
          BearerAuthenticationFilter.Role.ADMIN,
          BearerAuthenticationFilter.Role.TENANT_ADMIN,
          BearerAuthenticationFilter.Role.OPERATOR);
  /** 可读取当前租户全部业务数据的角色；数据仍被租户物理库隔离。 */
  private static final EnumSet<BearerAuthenticationFilter.Role> DATA_READERS =
      EnumSet.of(
          BearerAuthenticationFilter.Role.ADMIN,
          BearerAuthenticationFilter.Role.TENANT_ADMIN,
          BearerAuthenticationFilter.Role.OPERATOR,
          BearerAuthenticationFilter.Role.VIEWER);

  /** 工具类禁止实例化。 */
  private RoleAuthorization() {}

  /**
   * 是否可执行配置发布、保存、恢复和下线。
   *
   * <p>未携带角色上下文的旧调用仅继续承认字面量 admin，兼容历史单测和轻量网关。
   */
  public static boolean canManageConfiguration(String principal) {
    BearerAuthenticationFilter.Role role = AuthenticatedRoleContext.current();
    return role != null ? CONFIG_ADMINS.contains(role) : "admin".equals(principal);
  }

  /**
   * 是否可执行差异处理、死信补投等运营动作。
   *
   * <p>应用身份即使principal等于应用名也不能处理差异；未携带角色时保留旧admin兼容。
   */
  public static boolean canOperate(String principal) {
    BearerAuthenticationFilter.Role role = AuthenticatedRoleContext.current();
    return role != null ? OPERATORS.contains(role) : "admin".equals(principal);
  }

  /**
   * 是否可读取当前租户内指定应用的数据。
   *
   * <p>平台角色按租户物理库读全量；应用身份仍必须principal等于appId。旧调用没有角色时，
   * 字面量admin代表平台管理员，其他主体交给调用方继续判断数据来源和执行者授权。
   */
  public static boolean canReadApplicationData(String principal, String appId) {
    BearerAuthenticationFilter.Role role = AuthenticatedRoleContext.current();
    if (role != null) {
      if (DATA_READERS.contains(role)) return true;
      return role == BearerAuthenticationFilter.Role.APPLICATION
          && principal != null
          && principal.equals(appId);
    }
    return "admin".equals(principal) || (principal != null && principal.equals(appId));
  }

  /**
   * 是否可读取实例、差异或通知。
   *
   * <p>此方法用于无法提前拿到appId的入口；应用身份仍必须由调用方继续校验来源或执行者。
   */
  public static boolean canReadTenantData(String principal) {
    BearerAuthenticationFilter.Role role = AuthenticatedRoleContext.current();
    if (role != null) return DATA_READERS.contains(role);
    return "admin".equals(principal);
  }

  /**
   * 是否可处理当前实例或差异。
   *
   * <p>应用归属者保持原有处理能力；平台角色按运营权限处理。旧调用保留admin兼容。
   */
  public static boolean canHandleData(String principal, String appId) {
    BearerAuthenticationFilter.Role role = AuthenticatedRoleContext.current();
    if (role != null) {
      if (OPERATORS.contains(role)) return true;
      return role == BearerAuthenticationFilter.Role.APPLICATION
          && principal != null
          && principal.equals(appId);
    }
    return "admin".equals(principal) || (principal != null && principal.equals(appId));
  }
}

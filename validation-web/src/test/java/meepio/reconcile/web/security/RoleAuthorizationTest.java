package meepio.reconcile.web.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 验证服务层第二道授权的角色语义和旧调用兼容规则。 */
public final class RoleAuthorizationTest {
  /** 每个用例独立设置角色，结束后必须清理。 */
  @AfterEach
  public void clearRole() {
    AuthenticatedRoleContext.clear();
  }

  /** 租户管理员可以管理配置，运营和只读用户不能。 */
  @Test
  public void configurationManagementIsRestrictedToAdminRoles() {
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.TENANT_ADMIN);
    assertTrue(RoleAuthorization.canManageConfiguration("tenant-manager"));
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.OPERATOR);
    assertFalse(RoleAuthorization.canManageConfiguration("operator"));
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.VIEWER);
    assertFalse(RoleAuthorization.canManageConfiguration("viewer"));
  }

  /** 运营可以处理差异，只读用户和应用身份不能处理。 */
  @Test
  public void operationalActionsRequireOperatorRole() {
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.OPERATOR);
    assertTrue(RoleAuthorization.canOperate("operator"));
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.VIEWER);
    assertFalse(RoleAuthorization.canOperate("viewer"));
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.APPLICATION);
    assertFalse(RoleAuthorization.canOperate("trade-app"));
  }

  /** 应用身份只能读自己的appId，平台角色在租户库内可读全部。 */
  @Test
  public void applicationDataAccessFollowsRoleAndOwnership() {
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.APPLICATION);
    assertTrue(RoleAuthorization.canReadApplicationData("trade-app", "trade-app"));
    assertFalse(RoleAuthorization.canReadApplicationData("trade-app", "other-app"));
    assertTrue(RoleAuthorization.canHandleData("trade-app", "trade-app"));
    assertFalse(RoleAuthorization.canHandleData("trade-app", "other-app"));
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.VIEWER);
    assertTrue(RoleAuthorization.canReadApplicationData("viewer", "trade-app"));
    assertFalse(RoleAuthorization.canHandleData("viewer", "trade-app"));
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.TENANT_ADMIN);
    assertTrue(RoleAuthorization.canHandleData("tenant-manager", "trade-app"));
  }

  /** 没有新过滤器上下文时只保留旧字面量admin和应用归属兼容。 */
  @Test
  public void legacyCallsKeepOldCompatibility() {
    assertTrue(RoleAuthorization.canManageConfiguration("admin"));
    assertFalse(RoleAuthorization.canManageConfiguration("tenant-admin"));
    assertTrue(RoleAuthorization.canReadApplicationData("trade-app", "trade-app"));
    assertFalse(RoleAuthorization.canReadApplicationData("trade-app", "other-app"));
    assertTrue(RoleAuthorization.canHandleData("admin", "trade-app"));
  }
}

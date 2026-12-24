package meepio.reconcile.web.security;

import static org.junit.Assert.*;

import meepio.reconcile.web.security.BearerAuthenticationFilter.Role;
import org.junit.Test;

/** 验证SDK配置拉取路径的角色边界，防止误复用管理端下载权限。 */
public class HttpAccessPolicySdkConfigTest {
  /** 应用身份可以进入SDK配置拉取入口，但只读用户不能获取运行配置。 */
  @Test
  public void sdkConfigPathAllowsApplicationOnlyForConfigPull() {
    HttpAccessPolicy policy = HttpAccessPolicy.defaultPolicy();
    assertTrue(policy.allows(Role.APPLICATION, "/sdk/config"));
    assertTrue(policy.allows(Role.ADMIN, "/sdk/config"));
    assertFalse(policy.allows(Role.VIEWER, "/sdk/config"));
  }
}

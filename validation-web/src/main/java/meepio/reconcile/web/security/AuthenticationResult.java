package meepio.reconcile.web.security;

/** HTTP 认证成功后的可信身份结果；principal 和 role 均由服务端产生。 */
public final class AuthenticationResult {
  /** 可信认证主体，后续继续用于数据侧、应用和租户授权。 */
  public final String principal;
  /** 平台角色，决定 HTTP 路径级访问范围。 */
  public final BearerAuthenticationFilter.Role role;
  /** 认证方式，只用于诊断和审计，不参与权限判断。 */
  public final String authenticationType;

  /** 创建不可变认证结果。 */
  public AuthenticationResult(
      String principal,
      BearerAuthenticationFilter.Role role,
      String authenticationType) {
    if (principal == null || principal.trim().isEmpty() || principal.length() > 128)
      throw new IllegalArgumentException("Authenticated principal must be 1~128 characters");
    if (role == null) throw new IllegalArgumentException("Authenticated role required");
    if (authenticationType == null || authenticationType.trim().isEmpty())
      throw new IllegalArgumentException("Authentication type required");
    this.principal = principal;
    this.role = role;
    this.authenticationType = authenticationType;
  }
}

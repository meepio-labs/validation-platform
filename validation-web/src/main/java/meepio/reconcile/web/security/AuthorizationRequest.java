package meepio.reconcile.web.security;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** 提供给外部授权服务的可信请求上下文；平台已先完成认证和路径级RBAC。 */
public final class AuthorizationRequest {
  /** 服务端认证得到的可信主体，通常是员工账号或应用身份。 */
  private final String principal;
  /** 服务端认证得到的平台角色，不来自请求参数或请求体。 */
  private final BearerAuthenticationFilter.Role role;
  /** 认证方式，仅用于外部系统定位账号体系或输出审计。 */
  private final String authenticationType;
  /** HTTP方法；当前平台业务入口固定为POST。 */
  private final String method;
  /** 去掉contextPath后的路由路径，用于公司权限系统登记的资源标识。 */
  private final String path;
  /** 原始query string，可为空；外部服务不得把它当成可信身份来源。 */
  private final String queryString;
  /** 平台路径能力分类，例如CONFIG_WRITE、OPERATE、INGEST。 */
  private final HttpAccessPolicy.Action action;
  /** 已缓存且经过大小限制的请求体，便于外部服务提取appId、sceneId等资源字段。 */
  private final byte[] body;

  /** 创建不可变授权请求；请求体会在构造和读取时复制，避免调用方原地篡改。 */
  public AuthorizationRequest(
      String principal,
      BearerAuthenticationFilter.Role role,
      String authenticationType,
      String method,
      String path,
      String queryString,
      HttpAccessPolicy.Action action,
      byte[] body) {
    this.principal = principal;
    this.role = role;
    this.authenticationType = authenticationType;
    this.method = method;
    this.path = path;
    this.queryString = queryString;
    this.action = action;
    this.body = body == null ? new byte[0] : body.clone();
  }

  /** 读取可信主体。 */
  public String principal() {
    return principal;
  }

  /** 读取平台角色。 */
  public BearerAuthenticationFilter.Role role() {
    return role;
  }

  /** 读取认证方式。 */
  public String authenticationType() {
    return authenticationType;
  }

  /** 读取HTTP方法。 */
  public String method() {
    return method;
  }

  /** 读取路由路径。 */
  public String path() {
    return path;
  }

  /** 读取原始查询串；没有查询参数时返回null。 */
  public String queryString() {
    return queryString;
  }

  /** 读取平台路径能力分类。 */
  public HttpAccessPolicy.Action action() {
    return action;
  }

  /** 读取请求体副本；外部实现可按JSON解析出应用、场景等资源字段。 */
  public byte[] body() {
    return body.clone();
  }

  /** 按UTF-8读取请求体，便于日志和公司权限适配中的调试与解析。 */
  public String bodyText() {
    return new String(body, StandardCharsets.UTF_8);
  }

  /** 输出不含请求体的摘要，避免权限审计日志意外记录业务数据。 */
  @Override
  public String toString() {
    return "AuthorizationRequest{principal=" + principal
        + ", role=" + role
        + ", authenticationType=" + authenticationType
        + ", method=" + method
        + ", path=" + path
        + ", action=" + action
        + ", bodyBytes=" + body.length + "}";
  }

  /** 等值比较包含请求体内容，测试可用于确认外部服务拿到完整上下文。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) return true;
    if (!(other instanceof AuthorizationRequest)) return false;
    AuthorizationRequest request = (AuthorizationRequest) other;
    return java.util.Objects.equals(principal, request.principal)
        && role == request.role
        && java.util.Objects.equals(authenticationType, request.authenticationType)
        && java.util.Objects.equals(method, request.method)
        && java.util.Objects.equals(path, request.path)
        && java.util.Objects.equals(queryString, request.queryString)
        && action == request.action
        && Arrays.equals(body, request.body);
  }

  /** 与equals配套的哈希值。 */
  @Override
  public int hashCode() {
    return java.util.Objects.hash(
        principal, role, authenticationType, method, path, queryString, action, Arrays.hashCode(body));
  }
}

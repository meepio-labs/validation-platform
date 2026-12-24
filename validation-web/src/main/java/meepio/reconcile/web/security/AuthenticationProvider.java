package meepio.reconcile.web.security;

import javax.servlet.http.HttpServletRequest;

/**
 * 平台 HTTP 认证扩展点。
 *
 * <p>实现返回 null 表示当前请求没有本提供者能识别的凭据；返回认证结果表示认证成功；
 * 抛出 IllegalArgumentException 表示凭据存在但校验失败。过滤器会把校验失败统一转为 401。
 */
public interface AuthenticationProvider {
  /** 识别并校验请求凭据；不能信任请求正文中的 principal 或 role。 */
  AuthenticationResult authenticate(HttpServletRequest request);
}

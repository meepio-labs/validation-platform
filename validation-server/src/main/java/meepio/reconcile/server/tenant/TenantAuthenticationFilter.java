package meepio.reconcile.server.tenant;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.web.security.BearerAuthenticationFilter;
import java.io.IOException;
import java.util.Collections;
import javax.servlet.*;
import javax.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;

/** 在已有 HTTP 身份验证后建立租户作用域，覆盖管理 API、结果查询与上报。 */
public final class TenantAuthenticationFilter extends OncePerRequestFilter {
  /** 明确只读的精确路径；未列出的已认证路径按写预算处理，避免新接口默认走读预算。 */
  private static final java.util.Set<String> READ_PATHS =
      java.util.Collections.unmodifiableSet(
          new java.util.HashSet<>(
              java.util.Arrays.asList(
                  "/cases",
                  "/findings",
                  "/outcomes",
                  "/metrics",
                  "/operators",
                  "/sdk/config",
                  "/designer/catalog",
                  "/designer/preview",
                  "/designer/scenes/list",
                  "/designer/scenes/get",
                  "/designer/scenes/history",
                  "/designer/scenes/historical",
                  "/designer/scenes/download",
                  "/designer/scenes/plan",
                  "/notifications/catalog",
                  "/notifications/subscriptions",
                  "/notifications/list",
                  "/notifications/detail",
                  "/operations/work/list",
                  "/operations/work/detail",
                  "/operations/work/history")));
  /** 只读路径前缀；结果分析新增子路径仍归入读预算。 */
  private static final java.util.Set<String> READ_PREFIXES =
      java.util.Collections.singleton("/observability/");

  /** 可信身份关系。 */
  private final TenantRegistry registry;
  /** 注入授权注册表。 */
  public TenantAuthenticationFilter(TenantRegistry registry) {
    this.registry = registry;
  }
  /** 静态公开资源没有认证主体，无需租户数据库。 */
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getAttribute(BearerAuthenticationFilter.PRINCIPAL) == null;
  }
  /** 切换为租户内部身份，admin 只在其租户物理库内生效。 */
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String external = (String) request.getAttribute(BearerAuthenticationFilter.PRINCIPAL);
    try {
      TenantRegistry.Grant grant = registry.resolve(external);
      registry.verify(grant, request.getHeader("X-Reconcile-Tenant"));
      try (TenantRegistry.Permit permit =
          registry.enter(grant, TenantAuthenticationFilter.direction(request))) {
        request.setAttribute(BearerAuthenticationFilter.PRINCIPAL, grant.principal);
        chain.doFilter(request, response);
      } finally {
        request.setAttribute(BearerAuthenticationFilter.PRINCIPAL, external);
      }
    } catch (ProtocolException e) {
      response.setStatus(e.status);
      response.setContentType("application/json;charset=UTF-8");
      response.getWriter().write(Json.write(Collections.singletonMap("error", e.getMessage())));
    }
  }

  /** 按固定路由目录识别读写方向；路径来自Servlet容器，不使用请求正文作为标签。 */
  public static TenantRegistry.Direction direction(HttpServletRequest request) {
    String path = request.getServletPath();
    if (READ_PATHS.contains(path)) return TenantRegistry.Direction.READ;
    for (String prefix : READ_PREFIXES) {
      if (path.startsWith(prefix)) return TenantRegistry.Direction.READ;
    }
    return TenantRegistry.Direction.WRITE;
  }
}

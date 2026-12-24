package meepio.reconcile.web.security;

import meepio.reconcile.api.support.Json;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.servlet.*;
import javax.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;

/** 平台/可选远程服务的统一认证与 RBAC 过滤器；认证来源可插拔，路径权限默认最小化。 */
public final class BearerAuthenticationFilter extends OncePerRequestFilter {
  /** 请求属性名称，认证过滤器写入可信主体，控制器不得信任用户传入同名参数。 */
  public static final String PRINCIPAL = "validation.authenticatedPrincipal";
  /** 请求属性名称，认证过滤器写入可信角色，控制器不得信任用户传入同名参数。 */
  public static final String ROLE = "validation.authenticatedRole";
  /** 请求属性名称，认证过滤器写入认证方式，仅用于诊断和审计。 */
  public static final String AUTHENTICATION_TYPE = "validation.authenticationType";

  /** 平台身份角色；路径级权限在入口判断，数据级权限继续由服务层校验。 */
  public enum Role {
    /** 平台管理员，可访问全部平台入口和本部署内租户数据。 */
    ADMIN,
    /** 租户管理员，可在所属租户内管理配置、通知和运维操作。 */
    TENANT_ADMIN,
    /** 运营人员，可查询结果、处理差异和人工补投，不能修改配置。 */
    OPERATOR,
    /** 只读用户，只能查看目录、结果和观测页面。 */
    VIEWER,
    /** 业务应用身份，用于上报和读取自己授权范围内的数据。 */
    APPLICATION
  }

  /** 当前装配使用的认证提供者。 */
  private final AuthenticationProvider provider;
  /** 服务端显式公开的静态 GET 路径；默认空集，远程 worker 的认证行为保持不变。 */
  private final Set<String> publicGetPaths;
  /** HTTP 路径级权限策略。 */
  private final HttpAccessPolicy accessPolicy;
  /** 可选外部授权决策提供者；null表示只使用平台内置认证与RBAC。 */
  private final AuthorizationProvider authorizationProvider;

  /** 兼容旧装配：只认证主体，不启用管理路径隔离；字面量admin仍按旧语义视为管理员。 */
  public BearerAuthenticationFilter(Map<String, String> tokens) {
    this(tokens, Collections.emptySet());
  }

  /** 兼容旧装配：公开静态 GET 资源，但不启用管理路径隔离；admin保持旧管理员语义。 */
  public BearerAuthenticationFilter(Map<String, String> tokens, Set<String> publicGetPaths) {
    this(
        new StaticTokenAuthenticationProvider(tokens, legacyRoles(tokens)),
        publicGetPaths,
        HttpAccessPolicy.legacy(Collections.emptySet()));
  }

  /** 兼容旧装配：静态令牌认证，并按旧 adminOnlyPaths 做管理员路径兜底隔离。 */
  public BearerAuthenticationFilter(
      Map<String, String> tokens,
      Map<String, Role> roles,
      Set<String> publicGetPaths,
      Set<String> adminOnlyPaths) {
    this(
        new StaticTokenAuthenticationProvider(tokens, roles),
        publicGetPaths,
        HttpAccessPolicy.legacy(adminOnlyPaths));
  }

  /** 新装配入口：认证提供者与访问策略均由服务端显式注入，不启用外部授权扩展点。 */
  public BearerAuthenticationFilter(
      AuthenticationProvider provider,
      Set<String> publicGetPaths,
      HttpAccessPolicy accessPolicy) {
    this(provider, null, publicGetPaths, accessPolicy);
  }

  /** 完整装配入口：认证、内置RBAC和可选公司授权适配均由服务端显式注入。 */
  public BearerAuthenticationFilter(
      AuthenticationProvider provider,
      AuthorizationProvider authorizationProvider,
      Set<String> publicGetPaths,
      HttpAccessPolicy accessPolicy) {
    this.provider = Objects.requireNonNull(provider, "provider");
    this.authorizationProvider = authorizationProvider;
    this.accessPolicy = Objects.requireNonNull(accessPolicy, "accessPolicy");
    this.publicGetPaths = new HashSet<>(publicGetPaths);
    for (String path : this.publicGetPaths) {
      if (path == null || path.isEmpty() || !path.startsWith("/"))
        throw new IllegalArgumentException("Public GET paths must be non-empty absolute paths");
    }
  }

  /** 旧构造没有显式角色表时，仅保留历史admin约定，其余主体按业务应用处理。 */
  private static Map<String, Role> legacyRoles(Map<String, String> tokens) {
    Map<String, Role> roles = new HashMap<>();
    if (tokens.containsKey("admin")) roles.put("admin", Role.ADMIN);
    return roles;
  }

  /** 精确白名单只跳过静态 GET；查询参数不能改变目标资源，其他方法仍需认证。 */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String path = routePath(request);
    return "GET".equals(request.getMethod()) && path != null && publicGetPaths.contains(path);
  }

  /** 执行认证、方法校验、路径授权和请求体大小限制；鉴权失败不进入业务控制器。 */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    AuthenticationResult identity;
    try {
      identity = provider.authenticate(request);
    } catch (IllegalArgumentException invalidCredentials) {
      reject(response, 401, "Invalid authentication credentials");
      return;
    }
    if (identity == null) {
      reject(response, 401, "Authentication required");
      return;
    }
    if (!"POST".equals(request.getMethod())) {
      reject(response, 405, "POST required");
      return;
    }
    String path = routePath(request);
    if (!accessPolicy.allows(identity.role, path)) {
      reject(response, 403, "Access denied for role");
      return;
    }
    HttpAccessPolicy.Action action = accessPolicy.action(path);
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int n;
    while ((n = request.getInputStream().read(buffer)) != -1) {
      if (body.size() + n > 2 * 1024 * 1024) {
        reject(response, 413, "Payload too large");
        return;
      }
      body.write(buffer, 0, n);
    }
    if (authorizationProvider != null && action == null) {
      reject(response, 403, "Unknown authorization action");
      return;
    }
    if (authorizationProvider != null
        && !authorizeExternally(
            response,
            new AuthorizationRequest(
                identity.principal,
                identity.role,
                identity.authenticationType,
                request.getMethod(),
                path,
                request.getQueryString(),
                action,
                body.toByteArray()))) {
      return;
    }
    request.setAttribute(PRINCIPAL, identity.principal);
    request.setAttribute(ROLE, identity.role);
    request.setAttribute(AUTHENTICATION_TYPE, identity.authenticationType);
    AuthenticatedRoleContext.set(identity.role);
    final byte[] bytes = body.toByteArray();
    try {
      chain.doFilter(
          new HttpServletRequestWrapper(request) {
            /** 获取缓存后的请求输入流，保证控制器可重复读取同一认证请求体。 */
            @Override
            public ServletInputStream getInputStream() {
              ByteArrayInputStream input = new ByteArrayInputStream(bytes);
              return new ServletInputStream() {
                /** 读取缓存请求体；无效内容交由 JSON 反序列化层拒绝。 */
                public int read() {
                  return input.read();
                }

                /** 报告缓存流是否已读取完毕。 */
                public boolean isFinished() {
                  return input.available() == 0;
                }

                /** 报告缓存流当前可读状态，本实现只支持同步读取。 */
                public boolean isReady() {
                  return true;
                }

                /** 本过滤器只服务同步Servlet请求，不注册异步监听器。 */
                public void setReadListener(ReadListener listener) {
                  throw new UnsupportedOperationException("Synchronous RPC only");
                }
              };
            }

            /** 以字符流读取缓存请求体，编码固定为UTF-8。 */
            @Override
            public BufferedReader getReader() {
              return new BufferedReader(
                  new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
            }
          },
          response);
    } finally {
      AuthenticatedRoleContext.clear();
    }
  }

  /** 调用外部授权扩展点；空决策和运行时异常均按服务不可用失败关闭。 */
  private boolean authorizeExternally(
      HttpServletResponse response, AuthorizationRequest request) throws IOException {
    AuthorizationDecision decision;
    try {
      decision = authorizationProvider.authorize(request);
    } catch (RuntimeException providerFailure) {
      reject(response, 503, "Authorization provider unavailable");
      return false;
    }
    if (decision == null) {
      reject(response, 503, "Authorization provider unavailable");
      return false;
    }
    if (!decision.isAllowed()) {
      reject(response, 403, "Access denied by authorization provider");
      return false;
    }
    return true;
  }

  /** 输出统一拒绝响应，不泄露凭据或内部异常堆栈。 */
  private void reject(HttpServletResponse response, int status, String message) throws IOException {
    response.setStatus(status);
    response.setContentType("application/json;charset=UTF-8");
    response.getWriter().write(Json.write(Collections.singletonMap("error", message)));
  }

  /** 取认证与授权使用的路由路径；兼容MockMvc未设置servletPath和带contextPath的真实容器。 */
  private static String routePath(HttpServletRequest request) {
    String requestUri = request.getRequestURI();
    String contextPath = request.getContextPath();
    if (requestUri != null
        && contextPath != null
        && !contextPath.isEmpty()
        && requestUri.startsWith(contextPath)) {
      requestUri = requestUri.substring(contextPath.length());
    }
    if (requestUri != null && !requestUri.isEmpty()) return requestUri;
    String servletPath = request.getServletPath();
    String pathInfo = request.getPathInfo();
    if (servletPath == null && pathInfo == null) return null;
    return (servletPath == null ? "" : servletPath) + (pathInfo == null ? "" : pathInfo);
  }
}

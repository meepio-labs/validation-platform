package meepio.reconcile.web.security;

import meepio.reconcile.api.support.Json;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.servlet.*;
import javax.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;

/** 平台/可选远程服务的认证过滤器。限制输入大小，验证令牌后写入可信主体和管理角色。 */
public final class BearerAuthenticationFilter extends OncePerRequestFilter {
  /** 请求属性名称，认证过滤器写入可信主体，控制器不得信任用户传入同名参数。 */
  public static final String PRINCIPAL = "validation.authenticatedPrincipal";
  /** 请求属性名称，认证过滤器写入可信角色，控制器不得信任用户传入同名参数。 */
  public static final String ROLE = "validation.authenticatedRole";

  /** 平台身份角色。管理端与应用端令牌分离，服务层仍可按业务数据做更细授权。 */
  public enum Role {
    /** 平台管理身份，可进入配置发布、通知管理和运维操作等管理路径。 */
    ADMIN,
    /** 业务应用身份，只能进入数据上报、结果查询等业务路径。 */
    APPLICATION
  }

  /** 认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  private final Map<String, String> tokens;
  /** 认证主体到平台角色的映射；缺省按应用身份处理，避免未显式分类的主体获得管理权限。 */
  private final Map<String, Role> roles;
  /** 服务端显式公开的静态 GET 路径；默认空集，远程 worker 的认证行为保持不变。 */
  private final Set<String> publicGetPaths;
  /** 仅管理员可访问的路径或路径前缀；应用令牌在这些路径直接拒绝。 */
  private final Set<String> adminOnlyPaths;

  /** 兼容旧装配：只认证主体，不启用管理路径隔离。 */
  public BearerAuthenticationFilter(Map<String, String> tokens) {
    this(tokens, Collections.emptyMap(), Collections.emptySet(), Collections.emptySet());
  }

  /** 兼容旧装配：公开静态 GET 资源，但不启用管理路径隔离。 */
  public BearerAuthenticationFilter(Map<String, String> tokens, Set<String> publicGetPaths) {
    this(tokens, Collections.emptyMap(), publicGetPaths, Collections.emptySet());
  }

  /** 按主体令牌与角色构造过滤器，并提供管理端路径兜底隔离。 */
  public BearerAuthenticationFilter(
      Map<String, String> tokens,
      Map<String, Role> roles,
      Set<String> publicGetPaths,
      Set<String> adminOnlyPaths) {
    this.publicGetPaths = new HashSet<>(publicGetPaths);
    this.tokens = new LinkedHashMap<>(tokens);
    this.roles = new LinkedHashMap<>(roles);
    this.adminOnlyPaths = new LinkedHashSet<>(adminOnlyPaths);
    if (tokens.isEmpty()
        || tokens.entrySet().stream()
            .anyMatch(
                e ->
                    e.getKey() == null
                        || e.getKey().isEmpty()
                        || e.getValue() == null
                        || e.getValue().length() < 16)
        || new HashSet<>(tokens.values()).size() != tokens.size())
      throw new IllegalArgumentException(
          "Distinct principal tokens of at least 16 characters are required");
    for (Map.Entry<String, Role> entry : this.roles.entrySet()) {
      if (entry.getKey() == null
          || entry.getValue() == null
          || !this.tokens.containsKey(entry.getKey()))
        throw new IllegalArgumentException("Every declared role must match a configured principal");
    }
    for (String path : this.adminOnlyPaths) {
      if (path == null || path.isEmpty() || !path.startsWith("/"))
        throw new IllegalArgumentException("Admin-only paths must be non-empty absolute paths");
    }
  }

  /** 精确白名单只跳过静态 GET；查询参数不能改变目标资源，其他方法仍需认证。 */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return "GET".equals(request.getMethod()) && publicGetPaths.contains(request.getServletPath());
  }

  /** 校验令牌、管理角色、请求体大小并写入可信主体，鉴权失败不进入业务控制器。 */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String auth = request.getHeader("Authorization"), principal = null;
    if (auth != null && auth.startsWith("Bearer ")) {
      byte[] supplied = auth.substring(7).getBytes(StandardCharsets.UTF_8);
      for (Map.Entry<String, String> entry : tokens.entrySet()) {
        if (MessageDigest.isEqual(supplied, entry.getValue().getBytes(StandardCharsets.UTF_8)))
          principal = entry.getKey();
      }
    }
    if (principal == null) {
      reject(response, 401, "Authentication required");
      return;
    }
    Role role = roles.getOrDefault(principal, Role.APPLICATION);
    if (isAdminOnly(request.getServletPath()) && role != Role.ADMIN) {
      reject(response, 403, "Administrator role required");
      return;
    }
    if (!"POST".equals(request.getMethod())) {
      reject(response, 405, "POST required");
      return;
    }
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
    request.setAttribute(PRINCIPAL, principal);
    request.setAttribute(ROLE, role);
    final byte[] bytes = body.toByteArray();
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
  }

  /** 判断路径是否命中管理端限制；仅使用精确路径或显式前缀，避免误拦截业务接口。 */
  private boolean isAdminOnly(String path) {
    for (String allowed : adminOnlyPaths) {
      if (path.equals(allowed) || (allowed.endsWith("/") && path.startsWith(allowed))) return true;
    }
    return false;
  }

  /** 输出统一拒绝响应，不泄露凭据或内部异常堆栈。 */
  private void reject(HttpServletResponse response, int status, String message) throws IOException {
    response.setStatus(status);
    response.setContentType("application/json;charset=UTF-8");
    response.getWriter().write(Json.write(Collections.singletonMap("error", message)));
  }
}

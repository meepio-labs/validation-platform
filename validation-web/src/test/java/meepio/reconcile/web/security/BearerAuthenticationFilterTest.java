package meepio.reconcile.web.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.servlet.FilterChain;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 覆盖默认路径RBAC、静态资源白名单、认证属性和线程角色上下文生命周期。 */
public final class BearerAuthenticationFilterTest {
  /** 所有测试令牌长度均超过16位，主体与角色一一对应。 */
  private final Map<String, String> tokens = new LinkedHashMap<>();
  /** 主体到角色的映射，模拟服务端静态令牌配置。 */
  private final Map<String, BearerAuthenticationFilter.Role> roles = new LinkedHashMap<>();

  /** 构造五类角色身份。 */
  public BearerAuthenticationFilterTest() {
    identity("platform-admin", "platform-admin-token-123456", BearerAuthenticationFilter.Role.ADMIN);
    identity("tenant-admin", "tenant-admin-token-123456", BearerAuthenticationFilter.Role.TENANT_ADMIN);
    identity("operator", "operator-token-1234567890", BearerAuthenticationFilter.Role.OPERATOR);
    identity("viewer", "viewer-token-12345678901", BearerAuthenticationFilter.Role.VIEWER);
    identity("trade-app", "application-token-1234567", BearerAuthenticationFilter.Role.APPLICATION);
  }

  /** 添加一个测试身份。 */
  private void identity(String principal, String token, BearerAuthenticationFilter.Role role) {
    tokens.put(principal, token);
    roles.put(principal, role);
  }

  /** 使用平台默认最小权限策略构建过滤器。 */
  private BearerAuthenticationFilter filter() {
    return new BearerAuthenticationFilter(
        new StaticTokenAuthenticationProvider(tokens, roles),
        new HashSet<>(Collections.singletonList("/index.html")),
        HttpAccessPolicy.defaultPolicy());
  }

  /** 执行一次POST请求并返回过滤链是否进入业务层。 */
  private boolean post(String principal, String path) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    request.setServletPath(path);
    request.addHeader("Authorization", "Bearer " + tokens.get(principal));
    request.setContent("{}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(200, response.getStatus(), path);
    return chain.getRequest() != null;
  }

  /** 校验拒绝状态和未进入业务层。 */
  private void rejected(String principal, String path, int expectedStatus) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    request.setServletPath(path);
    if (principal != null) request.addHeader("Authorization", "Bearer " + tokens.get(principal));
    request.setContent("{}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(expectedStatus, response.getStatus(), path);
    assertNull(chain.getRequest(), path);
  }

  /** 平台管理员可配置写、运营读和结果导出。 */
  @Test
  public void adminCanAccessAllDeclaredPaths() throws Exception {
    assertTrue(post("platform-admin", "/scenes"));
    assertTrue(post("platform-admin", "/findings/handle"));
    assertTrue(post("platform-admin", "/outcomes"));
    assertTrue(post("platform-admin", "/metrics"));
  }

  /** 租户管理员可管理配置，但权限仍被限制在本租户物理库。 */
  @Test
  public void tenantAdminCanManageConfiguration() throws Exception {
    assertTrue(post("tenant-admin", "/designer/scenes/save"));
    assertTrue(post("tenant-admin", "/notifications/save"));
    assertTrue(post("tenant-admin", "/outcomes"));
  }

  /** 运营可处理差异和补投，不能保存或发布配置。 */
  @Test
  public void operatorCanOperateButCannotChangeConfiguration() throws Exception {
    assertTrue(post("operator", "/findings/handle"));
    assertTrue(post("operator", "/operations/work/retry"));
    rejected("operator", "/scenes", 403);
    rejected("operator", "/designer/scenes/save", 403);
    rejected("operator", "/outcomes", 403);
  }

  /** 只读用户可查询结果和配置目录，不能处理差异。 */
  @Test
  public void viewerCanReadButCannotOperate() throws Exception {
    assertTrue(post("viewer", "/cases"));
    assertTrue(post("viewer", "/designer/catalog"));
    assertTrue(post("viewer", "/observability/overview"));
    rejected("viewer", "/findings/handle", 403);
    rejected("viewer", "/scenes", 403);
  }

  /** 应用身份可上报和读取授权数据，不能进入配置和运营入口。 */
  @Test
  public void applicationCanIngestButCannotManagePlatform() throws Exception {
    assertTrue(post("trade-app", "/evidence"));
    assertTrue(post("trade-app", "/cases"));
    rejected("trade-app", "/scenes", 403);
    rejected("trade-app", "/findings/handle", 403);
    rejected("trade-app", "/metrics", 403);
  }

  /** 默认策略没有未知路径兜底，新增接口必须显式登记能力。 */
  @Test
  public void unknownPathIsDenied() throws Exception {
    rejected("platform-admin", "/unknown/path", 403);
  }

  /** 未认证请求统一401。 */
  @Test
  public void missingCredentialsAreRejected() throws Exception {
    rejected(null, "/evidence", 401);
  }

  /** 精确静态GET白名单跳过认证；查询参数不能把其他路径伪装成静态资源。 */
  @Test
  public void exactPublicGetPathSkipsAuthentication() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/index.html");
    request.setServletPath("/index.html");
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(200, response.getStatus());
    assertEquals(request, chain.getRequest());
  }

  /** 业务执行期间可读取角色，请求结束后必须清理线程上下文。 */
  @Test
  public void roleContextIsClearedAfterRequest() throws Exception {
    final List<BearerAuthenticationFilter.Role> seen = new ArrayList<>();
    FilterChain chain =
        new FilterChain() {
          @Override
          public void doFilter(ServletRequest request, ServletResponse response) {
            seen.add(AuthenticatedRoleContext.current());
          }
        };
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/evidence");
    request.setServletPath("/evidence");
    request.addHeader("Authorization", "Bearer application-token-1234567");
    request.setContent("{}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter().doFilter(request, response, chain);
    assertEquals(Collections.singletonList(BearerAuthenticationFilter.Role.APPLICATION), seen);
    assertNull(AuthenticatedRoleContext.current());
  }

  /** 认证后的未知GET先返回协议级405，保持静态资源入口的历史拒绝语义。 */
  @Test
  public void unknownGetPathReturnsMethodRejectionBeforeRbac() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/studio/not-public.js");
    request.setServletPath("/studio/not-public.js");
    request.addHeader("Authorization", "Bearer platform-admin-token-123456");
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(405, response.getStatus());
    assertNull(chain.getRequest());
  }

  /** 用户名不参与新角色授权，防止主体恰好叫admin时绕过角色限制。 */
  @Test
  public void principalNameCannotOverrideRole() throws Exception {
    String viewerToken = tokens.remove("viewer");
    roles.remove("viewer");
    tokens.put("admin", viewerToken);
    roles.put("admin", BearerAuthenticationFilter.Role.VIEWER);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/scenes");
    request.setServletPath("/scenes");
    request.addHeader("Authorization", "Bearer viewer-token-12345678901");
    request.setContent("{}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(403, response.getStatus());
    assertNull(chain.getRequest());
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.VIEWER);
    assertFalse(RoleAuthorization.canManageConfiguration("admin"));
    assertFalse(RoleAuthorization.canOperate("admin"));
    assertTrue(RoleAuthorization.canReadTenantData("admin"));
  }

  /** 外部授权提供者能拿到可信主体、角色、操作分类、路径、查询串和原始请求体。 */
  @Test
  public void externalAuthorizationProviderReceivesTrustedRequestContext() throws Exception {
    AtomicReference<AuthorizationRequest> seen = new AtomicReference<>();
    BearerAuthenticationFilter filter =
        new BearerAuthenticationFilter(
            new StaticTokenAuthenticationProvider(tokens, roles),
            request -> {
              seen.set(request);
              return AuthorizationDecision.allow();
            },
            new HashSet<>(Collections.singletonList("/index.html")),
            HttpAccessPolicy.defaultPolicy());
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/scenes");
    request.setServletPath("/scenes");
    request.setQueryString("tenant=demo");
    request.addHeader("Authorization", "Bearer platform-admin-token-123456");
    request.setContent("{\"appId\":\"trade-source\"}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertEquals(200, response.getStatus());
    assertEquals("platform-admin", seen.get().principal());
    assertEquals(BearerAuthenticationFilter.Role.ADMIN, seen.get().role());
    assertEquals(HttpAccessPolicy.Action.CONFIG_WRITE, seen.get().action());
    assertEquals("/scenes", seen.get().path());
    assertEquals("tenant=demo", seen.get().queryString());
    assertEquals("{\"appId\":\"trade-source\"}", seen.get().bodyText());
    assertNotNull(chain.getRequest());
  }

  /** 外部授权拒绝时返回403，不能把内部拒绝原因泄露给HTTP客户端。 */
  @Test
  public void externalAuthorizationDenialIsRejected() throws Exception {
    BearerAuthenticationFilter filter =
        new BearerAuthenticationFilter(
            new StaticTokenAuthenticationProvider(tokens, roles),
            request -> AuthorizationDecision.deny("scene owner only"),
            new HashSet<>(Collections.singletonList("/index.html")),
            HttpAccessPolicy.defaultPolicy());
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/designer/scenes/save");
    request.setServletPath("/designer/scenes/save");
    request.addHeader("Authorization", "Bearer tenant-admin-token-123456");
    request.setContent("{}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertEquals(403, response.getStatus());
    assertNull(chain.getRequest());
    assertFalse(response.getContentAsString().contains("scene owner only"));
  }

  /** 授权服务异常或返回空决策时失败关闭，不能静默进入业务控制器。 */
  @Test
  public void externalAuthorizationFailureFailsClosed() throws Exception {
    AuthorizationProvider[] providers =
        new AuthorizationProvider[] {
          request -> {
            throw new IllegalStateException("company service timeout");
          },
          request -> null
        };
    for (AuthorizationProvider provider : providers) {
      BearerAuthenticationFilter filter =
          new BearerAuthenticationFilter(
              new StaticTokenAuthenticationProvider(tokens, roles),
              provider,
              new HashSet<>(Collections.singletonList("/index.html")),
              HttpAccessPolicy.defaultPolicy());
      MockHttpServletRequest request = new MockHttpServletRequest("POST", "/findings/handle");
      request.setServletPath("/findings/handle");
      request.addHeader("Authorization", "Bearer operator-token-1234567890");
      request.setContent("{}".getBytes(StandardCharsets.UTF_8));
      MockHttpServletResponse response = new MockHttpServletResponse();
      MockFilterChain chain = new MockFilterChain();
      filter.doFilter(request, response, chain);
      assertEquals(503, response.getStatus());
      assertNull(chain.getRequest());
    }
  }

  /** 旧tokens-only构造保持历史约定；同时覆盖MockMvc只有requestURI、servletPath为空的场景。 */
  @Test
  public void legacyConstructorKeepsAdminAndApplicationSemantics() throws Exception {
    Map<String, String> legacyTokens = new LinkedHashMap<>();
    legacyTokens.put("admin", "legacy-admin-token-12345678");
    legacyTokens.put("trade-app", "legacy-app-token-123456789");
    BearerAuthenticationFilter legacy = new BearerAuthenticationFilter(legacyTokens);

    final List<Object[]> seen = new ArrayList<>();
    FilterChain chain =
        new FilterChain() {
          @Override
          public void doFilter(ServletRequest request, ServletResponse response) {
            seen.add(new Object[] {
                request.getAttribute(BearerAuthenticationFilter.PRINCIPAL),
                request.getAttribute(BearerAuthenticationFilter.ROLE)});
          }
        };
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/operations/work/retry");
    request.addHeader("Authorization", "Bearer legacy-admin-token-12345678");
    request.setContent("{}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    legacy.doFilter(request, response, chain);
    assertEquals(200, response.getStatus());
    assertEquals(1, seen.size());
    assertEquals("admin", seen.get(0)[0]);
    assertEquals(BearerAuthenticationFilter.Role.ADMIN, seen.get(0)[1]);
  }
}

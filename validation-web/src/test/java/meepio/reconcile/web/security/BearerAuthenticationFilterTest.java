package meepio.reconcile.web.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 验证平台认证过滤器能把管理员令牌和业务应用令牌隔离到不同可访问范围。 */
public final class BearerAuthenticationFilterTest {
  /** 构造包含管理员与应用主体的过滤器，管理路径使用显式前缀。 */
  private BearerAuthenticationFilter filter() {
    Map<String, String> tokens = new LinkedHashMap<>();
    tokens.put("admin", "admin-token-123456");
    tokens.put("trade-source", "source-token-12345");
    Map<String, BearerAuthenticationFilter.Role> roles = new LinkedHashMap<>();
    roles.put("admin", BearerAuthenticationFilter.Role.ADMIN);
    roles.put("trade-source", BearerAuthenticationFilter.Role.APPLICATION);
    return new BearerAuthenticationFilter(
        tokens,
        roles,
        Collections.emptySet(),
        new LinkedHashSet<>(Arrays.asList("/designer/", "/scenes")));
  }

  /** 管理员令牌可以进入管理端路径，并携带可信管理员角色。 */
  @Test
  public void adminTokenCanAccessManagementPath() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/designer/scenes/list");
    request.setServletPath("/designer/scenes/list");
    request.addHeader("Authorization", "Bearer admin-token-123456");
    request.setContent("{}".getBytes("UTF-8"));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(200, response.getStatus());
    assertEquals("admin", request.getAttribute(BearerAuthenticationFilter.PRINCIPAL));
    assertEquals(
        BearerAuthenticationFilter.Role.ADMIN, request.getAttribute(BearerAuthenticationFilter.ROLE));
  }

  /** 业务应用令牌访问管理端路径时在入口被拒绝，即使服务层未来遗漏管理员判断也无法进入。 */
  @Test
  public void applicationTokenCannotAccessManagementPath() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/scenes");
    request.setServletPath("/scenes");
    request.addHeader("Authorization", "Bearer source-token-12345");
    request.setContent("{}".getBytes("UTF-8"));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(403, response.getStatus());
    assertNull(chain.getRequest());
  }

  /** 业务应用令牌仍可进入数据上报路径，服务层继续按场景和数据侧做细粒度授权。 */
  @Test
  public void applicationTokenCanAccessBusinessPath() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/evidence");
    request.setServletPath("/evidence");
    request.addHeader("Authorization", "Bearer source-token-12345");
    request.setContent("{}".getBytes("UTF-8"));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(200, response.getStatus());
    assertEquals("trade-source", request.getAttribute(BearerAuthenticationFilter.PRINCIPAL));
    assertEquals(
        BearerAuthenticationFilter.Role.APPLICATION,
        request.getAttribute(BearerAuthenticationFilter.ROLE));
  }

  /** 未认证请求统一返回401，不进入业务控制器。 */
  @Test
  public void missingTokenIsRejected() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/evidence");
    request.setServletPath("/evidence");
    request.setContent("{}".getBytes("UTF-8"));
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter().doFilter(request, response, chain);
    assertEquals(401, response.getStatus());
    assertNull(chain.getRequest());
  }
}

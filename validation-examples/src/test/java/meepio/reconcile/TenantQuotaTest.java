package meepio.reconcile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.security.TenantContext;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.server.tenant.TenantAuthenticationFilter;
import meepio.reconcile.server.tenant.TenantDefinition;
import meepio.reconcile.server.tenant.TenantRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证租户读写配额拆分、兼容行为、方向分类和独立拒绝指标。 */
public final class TenantQuotaTest {
  /** 显式配置读预算后，写请求占满不影响读请求，读请求自身仍有独立并发上限。 */
  @Test
  public void readAndWriteQuotasAreIsolatedWhenConfigured() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      TenantRegistry registry = new TenantRegistry(definitions(true), metrics);
      TenantRegistry.Grant grant = registry.resolve("alpha-source");
      try (TenantRegistry.Permit write = registry.enter(grant, TenantRegistry.Direction.WRITE);
          TenantRegistry.Permit read = registry.enter(grant, TenantRegistry.Direction.READ)) {
        assertEquals("alpha", TenantContext.current());
        try {
          registry.enter(grant, TenantRegistry.Direction.READ);
          fail("Expected read concurrency limit");
        } catch (ProtocolException e) {
          assertEquals(429, e.status);
        }
        try {
          registry.enter(grant, TenantRegistry.Direction.WRITE);
          fail("Expected write concurrency limit");
        } catch (ProtocolException e) {
          assertEquals(429, e.status);
        }
      }
      assertEquals(1, laneValue(metrics, "READ"), 0);
      assertEquals(1, laneValue(metrics, "WRITE"), 0);
      assertEquals(2, totalValue(metrics), 0);
    }
  }

  /** 未配置读预算时沿用原共享容量，既有部署升级后总入口预算不会自动翻倍。 */
  @Test
  public void legacyQuotaRemainsSharedWhenReadQuotaIsAbsent() {
    TenantRegistry registry =
        new TenantRegistry(definitions(false), PlatformMetrics.DISABLED);
    TenantRegistry.Grant grant = registry.resolve("alpha-source");
    try (TenantRegistry.Permit ignored =
        registry.enter(grant, TenantRegistry.Direction.WRITE)) {
      try {
        registry.enter(grant, TenantRegistry.Direction.READ);
        fail("Expected shared concurrency limit");
      } catch (ProtocolException e) {
        assertEquals(429, e.status);
      }
    }
  }

  /** 结果查询归入读预算；数据上报和未知新增接口默认归入写预算。 */
  @Test
  public void routesUseStableTrafficDirections() {
    assertEquals(
        TenantRegistry.Direction.READ,
        TenantAuthenticationFilter.direction(request("/observability/overview")));
    assertEquals(
        TenantRegistry.Direction.READ,
        TenantAuthenticationFilter.direction(request("/notifications/list")));
    assertEquals(
        TenantRegistry.Direction.WRITE,
        TenantAuthenticationFilter.direction(request("/evidence")));
    assertEquals(
        TenantRegistry.Direction.WRITE,
        TenantAuthenticationFilter.direction(request("/unknown/new/api")));
  }

  /** 构造一个租户的最小配置；splitReadWrite控制是否显式拆分读预算。 */
  private static Map<String, TenantDefinition> definitions(boolean splitReadWrite) {
    TenantDefinition definition = new TenantDefinition();
    definition.setIngestQps(1000);
    definition.setMaxConcurrent(1);
    if (splitReadWrite) {
      definition.setReadQps(1000);
      definition.setMaxReadConcurrent(1);
    }
    definition.getPrincipals().put("alpha-source", "trade-source");
    Map<String, TenantDefinition> result = new LinkedHashMap<>();
    result.put("alpha", definition);
    return result;
  }

  /** 构造指定Servlet路径的请求，不读取请求正文。 */
  private static MockHttpServletRequest request(String path) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    request.setServletPath(path);
    return request;
  }

  /** 读取指定方向的租户拒绝指标。 */
  private static double laneValue(PlatformMetrics metrics, String direction) {
    return metric(
        metrics,
        "reconcile_platform_tenant_lane_rejections_total",
        "tenant=\"alpha\"",
        "direction=\"" + direction + "\"");
  }

  /** 读取租户拒绝总量指标，保持旧看板兼容。 */
  private static double totalValue(PlatformMetrics metrics) {
    return metric(metrics, "reconcile_platform_tenant_rejections_total", "tenant=\"alpha\"");
  }

  /** 从Prometheus文本中提取一个已知指标。 */
  private static double metric(PlatformMetrics metrics, String name, String... labels) {
    for (String line : metrics.scrape().split("\\n")) {
      if (!line.startsWith(name + "{") && !line.startsWith(name + " ")) continue;
      boolean matched = true;
      for (String label : labels) matched &= line.contains(label);
      if (matched) return Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
    }
    throw new AssertionError("Missing metric: " + name);
  }
}

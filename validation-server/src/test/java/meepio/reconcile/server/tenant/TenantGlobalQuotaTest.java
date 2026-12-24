package meepio.reconcile.server.tenant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.UUID;
import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.store.Database;
import org.junit.Test;

/** 覆盖租户库全局令牌桶的容量、租约、多实例共享和入口集成行为。 */
public final class TenantGlobalQuotaTest {
  /** 固定测试租户，配置只由测试方法创建，不从请求动态生成。 */
  private static final String TENANT = "tenant-a";
  /** 固定认证主体，便于同时验证 TenantRegistry 的授权解析。 */
  private static final String PRINCIPAL = "principal-a";

  /** 全局写速率耗尽后必须立即拒绝，一秒补充后再允许进入。 */
  @Test
  public void globalWriteQuotaRejectsAndRefills() {
    String url = h2Url();
    TenantProperties properties = properties(url, 2, 1);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalQuota quota = new TenantGlobalQuota(properties, resources);
    try {
      long now = System.currentTimeMillis();
      assertTrue(quota.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      assertTrue(quota.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      assertFalse(quota.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      assertFalse(quota.acquire(TENANT, TenantRegistry.Direction.WRITE, now + 25));
      assertTrue(quota.acquire(TENANT, TenantRegistry.Direction.WRITE, now + 1000));
    } finally {
      quota.close();
      resources.close();
    }
  }

  /** 读方向未单独配置时沿用写方向全局桶，避免读写合计绕过全局限额。 */
  @Test
  public void readSharesWriteBucketWhenReadQuotaIsNotConfigured() {
    String url = h2Url();
    TenantProperties properties = properties(url, 2, 1);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalQuota quota = new TenantGlobalQuota(properties, resources);
    try {
      long now = System.currentTimeMillis();
      assertTrue(quota.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      assertTrue(quota.acquire(TENANT, TenantRegistry.Direction.READ, now));
      assertFalse(quota.acquire(TENANT, TenantRegistry.Direction.READ, now));
    } finally {
      quota.close();
      resources.close();
    }
  }

  /** 关闭协调器时，本地租约中未消耗的令牌必须归还租户库全局桶。 */
  @Test
  public void closeReturnsUnusedLeaseTokens() {
    String url = h2Url();
    TenantProperties properties = properties(url, 2, 2);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalQuota quota = new TenantGlobalQuota(properties, resources);
    try {
      long now = System.currentTimeMillis();
      assertTrue(quota.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      quota.close();
      double tokens = bucketTokens(resources.database(TENANT));
      assertTrue(tokens >= 1.0);
      assertTrue(tokens <= 2.0);
    } finally {
      quota.close();
      resources.close();
    }
  }

  /** 两个协调器共享同一租户库时，合计消耗仍受同一个全局桶限制。 */
  @Test
  public void coordinatorsSharingDatabaseShareGlobalBudget() {
    String url = h2Url();
    TenantProperties firstProperties = properties(url, 2, 1);
    TenantProperties secondProperties = properties(url, 2, 1);
    TenantResources firstResources = new TenantResources(firstProperties);
    TenantResources secondResources = new TenantResources(secondProperties);
    TenantGlobalQuota first = new TenantGlobalQuota(firstProperties, firstResources);
    TenantGlobalQuota second = new TenantGlobalQuota(secondProperties, secondResources);
    try {
      long now = System.currentTimeMillis();
      assertTrue(first.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      assertTrue(second.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      assertFalse(first.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
      assertFalse(second.acquire(TENANT, TenantRegistry.Direction.WRITE, now));
    } finally {
      first.close();
      second.close();
      firstResources.close();
      secondResources.close();
    }
  }

  /** 本地配额充足而全局配额为2时，前两次请求通过，第三次返回429。 */
  @Test
  public void registryRejectsWhenGlobalBudgetIsExceeded() {
    String url = h2Url();
    TenantProperties properties = properties(url, 2, 1);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalQuota global = new TenantGlobalQuota(properties, resources);
    TenantRegistry registry =
        new TenantRegistry(
            properties.getTenants(),
            meepio.reconcile.server.monitoring.PlatformMetrics.DISABLED,
            global);
    try {
      TenantRegistry.Grant grant = registry.resolve(PRINCIPAL);
      try (TenantRegistry.Permit ignored = registry.enter(grant, TenantRegistry.Direction.WRITE)) {}
      try (TenantRegistry.Permit ignored = registry.enter(grant, TenantRegistry.Direction.WRITE)) {}
      registry.enter(grant, TenantRegistry.Direction.WRITE);
      fail("Expected global capacity rejection");
    } catch (ProtocolException e) {
      assertEquals(429, e.status);
    } finally {
      registry.close();
      resources.close();
    }
  }

  /** 全局桶数据库不可用时入口返回503，并释放本地并发槽位供后续请求重试。 */
  @Test
  public void registryReturns503AndReleasesLocalSlotWhenDatabaseFails() {
    String url = h2Url();
    TenantProperties properties = properties(url, 2, 1);
    properties.getTenants().get(TENANT).setMaxConcurrent(1);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalQuota global = new TenantGlobalQuota(properties, resources);
    resources.close();
    TenantRegistry registry =
        new TenantRegistry(
            properties.getTenants(),
            meepio.reconcile.server.monitoring.PlatformMetrics.DISABLED,
            global);
    try {
      TenantRegistry.Grant grant = registry.resolve(PRINCIPAL);
      assertGlobalUnavailable(registry, grant);
      assertGlobalUnavailable(registry, grant);
    } finally {
      registry.close();
    }
  }

  /** 未启用全局配额时，注册表继续只使用本节点配额，保持既有部署行为。 */
  @Test
  public void registryKeepsLocalOnlyBehaviorWithoutGlobalQuota() {
    TenantProperties properties = properties(h2Url(), 0, 0);
    TenantRegistry registry =
        new TenantRegistry(
            properties.getTenants(),
            meepio.reconcile.server.monitoring.PlatformMetrics.DISABLED,
            null);
    try {
      TenantRegistry.Grant grant = registry.resolve(PRINCIPAL);
      try (TenantRegistry.Permit ignored = registry.enter(grant, TenantRegistry.Direction.WRITE)) {}
    } finally {
      registry.close();
    }
  }

  /** 仅配置全局读限额属于不完整配置，启动期必须失败。 */
  @Test
  public void readOnlyGlobalQuotaIsRejected() {
    TenantProperties properties = properties(h2Url(), 0, 0);
    properties.getTenants().get(TENANT).setGlobalReadQps(2);
    TenantResources resources = new TenantResources(properties);
    try {
      new TenantGlobalQuota(properties, resources);
      fail("Expected incomplete global quota configuration rejection");
    } catch (IllegalArgumentException e) {
      assertEquals("global-read-qps requires global-ingest-qps", e.getMessage());
    } finally {
      resources.close();
    }
  }

  /** 断言全局配额数据库异常被转换成503，而不是被误判为本地容量不足。 */
  private static void assertGlobalUnavailable(TenantRegistry registry, TenantRegistry.Grant grant) {
    try {
      registry.enter(grant, TenantRegistry.Direction.WRITE);
      fail("Expected global quota database failure");
    } catch (ProtocolException e) {
      assertEquals(503, e.status);
    }
  }

  /** 创建独立的命名H2库；同一名称可被两个资源池共享，用于模拟多实例。 */
  private static String h2Url() {
    return "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000";
  }

  /** 构造最小租户配置；全局速率和租约块由具体用例指定。 */
  private static TenantProperties properties(String url, int globalQps, int leaseTokens) {
    TenantProperties properties = new TenantProperties();
    TenantDefinition definition = new TenantDefinition();
    definition.setJdbcUrl(url);
    definition.setDbUser("sa");
    definition.setDbPassword("");
    definition.setInitializeSchema(true);
    definition.setSchema("/schema.sql");
    definition.setPoolSize(2);
    definition.setIngestQps(1000);
    definition.setMaxConcurrent(16);
    definition.getPrincipals().put(PRINCIPAL, "admin");
    definition.setGlobalIngestQps(globalQps);
    definition.setGlobalLeaseTokens(leaseTokens);
    properties.getTenants().put(TENANT, definition);
    return properties;
  }

  /** 直接读取全局桶余额，验证关闭路径确实把闲置令牌写回数据库。 */
  private static double bucketTokens(Database database) {
    return database.tx(
        connection -> {
          try (java.sql.PreparedStatement statement =
                  connection.prepareStatement(
                      "SELECT tokens FROM tenant_global_quota WHERE quota_key='WRITE'");
              java.sql.ResultSet result = statement.executeQuery()) {
            assertTrue(result.next());
            return result.getDouble(1);
          }
        });
  }
}

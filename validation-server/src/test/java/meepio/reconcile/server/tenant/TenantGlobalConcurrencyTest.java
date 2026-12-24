package meepio.reconcile.server.tenant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.util.UUID;
import meepio.reconcile.api.exception.ProtocolException;
import org.junit.Test;

/** 覆盖租户库全局并发槽、实例权重公平分配、租约回收和入口集成行为。 */
public final class TenantGlobalConcurrencyTest {
  /** 固定测试租户，配置只由测试方法创建，不从请求动态生成。 */
  private static final String TENANT = "tenant-a";
  /** 固定认证主体，便于同时验证 TenantRegistry 的授权解析。 */
  private static final String PRINCIPAL = "principal-a";

  /** 全局写并发耗尽后必须立即拒绝，释放一个槽后可再次进入。 */
  @Test
  public void globalWriteConcurrencyRejectsAndRecovers() throws Exception {
    String url = h2Url();
    TenantProperties properties = properties(url, 2, 0, 5000, 0);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalConcurrency concurrency = new TenantGlobalConcurrency(properties, resources);
    try {
      AutoCloseable first = concurrency.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0);
      AutoCloseable second = concurrency.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0);
      assertNotNull(first);
      assertNotNull(second);
      assertNull(concurrency.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      first.close();
      assertNotNull(concurrency.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      second.close();
    } finally {
      concurrency.close();
      resources.close();
    }
  }

  /** 读方向未单独配置时沿用写方向全局并发，避免读写合计绕过全局限额。 */
  @Test
  public void readSharesWriteConcurrencyWhenReadQuotaIsNotConfigured() throws Exception {
    String url = h2Url();
    TenantProperties properties = properties(url, 2, 0, 5000, 0);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalConcurrency concurrency = new TenantGlobalConcurrency(properties, resources);
    try {
      assertNotNull(concurrency.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      assertNotNull(concurrency.acquire(TENANT, TenantRegistry.Direction.READ, 16, 0));
      assertNull(concurrency.acquire(TENANT, TenantRegistry.Direction.READ, 16, 0));
    } finally {
      concurrency.close();
      resources.close();
    }
  }

  /** 两个协调器共享同一租户库时，合计在途请求仍受同一个全局并发上限限制。 */
  @Test
  public void coordinatorsSharingDatabaseShareConcurrencyBudget() throws Exception {
    String url = h2Url();
    TenantProperties firstProperties = properties(url, 2, 0, 5000, 0);
    TenantProperties secondProperties = properties(url, 2, 0, 5000, 0);
    TenantResources firstResources = new TenantResources(firstProperties);
    TenantResources secondResources = new TenantResources(secondProperties);
    TenantGlobalConcurrency first =
        new TenantGlobalConcurrency(firstProperties, firstResources);
    TenantGlobalConcurrency second =
        new TenantGlobalConcurrency(secondProperties, secondResources);
    try {
      assertNotNull(first.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      assertNotNull(second.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      assertNull(first.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      assertNull(second.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
    } finally {
      first.close();
      second.close();
      firstResources.close();
      secondResources.close();
    }
  }

  /** 权重较大的实例获得更高公平份额，但不能抢占其他实例的最小份额。 */
  @Test
  public void weightedInstancesShareCapacityByLocalCapacity() throws Exception {
    String url = h2Url();
    TenantProperties heavyProperties = properties(url, 3, 0, 5000, 2);
    TenantProperties lightProperties = properties(url, 3, 0, 5000, 1);
    TenantResources heavyResources = new TenantResources(heavyProperties);
    TenantResources lightResources = new TenantResources(lightProperties);
    TenantGlobalConcurrency heavy =
        new TenantGlobalConcurrency(heavyProperties, heavyResources);
    TenantGlobalConcurrency light =
        new TenantGlobalConcurrency(lightProperties, lightResources);
    try {
      assertNotNull(heavy.acquire(TENANT, TenantRegistry.Direction.WRITE, 2, 0));
      assertNotNull(heavy.acquire(TENANT, TenantRegistry.Direction.WRITE, 2, 0));
      assertNotNull(light.acquire(TENANT, TenantRegistry.Direction.WRITE, 1, 0));
      assertNull(heavy.acquire(TENANT, TenantRegistry.Direction.WRITE, 2, 0));
      assertNull(light.acquire(TENANT, TenantRegistry.Direction.WRITE, 1, 0));
    } finally {
      heavy.close();
      light.close();
      heavyResources.close();
      lightResources.close();
    }
  }

  /** 实例租约到期后，其他实例可以回收异常实例占用的全局并发容量。 */
  @Test
  public void expiredLeaseAllowsAnotherInstanceToRecoverCapacity() throws Exception {
    String url = h2Url();
    TenantProperties firstProperties = properties(url, 1, 0, 1000, 0);
    TenantProperties secondProperties = properties(url, 1, 0, 1000, 0);
    TenantResources firstResources = new TenantResources(firstProperties);
    TenantResources secondResources = new TenantResources(secondProperties);
    TenantGlobalConcurrency first =
        new TenantGlobalConcurrency(firstProperties, firstResources);
    TenantGlobalConcurrency second =
        new TenantGlobalConcurrency(secondProperties, secondResources);
    try {
      assertNotNull(first.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      assertNull(second.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
      assertNotNull(second.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 2000));
    } finally {
      first.close();
      second.close();
      firstResources.close();
      secondResources.close();
    }
  }

  /** 本地配额充足而全局并发为1时，第二个请求返回429。 */
  @Test
  public void registryRejectsWhenGlobalConcurrencyIsExceeded() {
    String url = h2Url();
    TenantProperties properties = properties(url, 1, 0, 5000, 0);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalConcurrency global = new TenantGlobalConcurrency(properties, resources);
    TenantRegistry registry =
        new TenantRegistry(
            properties.getTenants(),
            meepio.reconcile.server.monitoring.PlatformMetrics.DISABLED,
            null,
            global);
    try {
      TenantRegistry.Grant grant = registry.resolve(PRINCIPAL);
      try (TenantRegistry.Permit ignored = registry.enter(grant, TenantRegistry.Direction.WRITE)) {
        registry.enter(grant, TenantRegistry.Direction.WRITE);
        fail("Expected global concurrency rejection");
      }
    } catch (ProtocolException e) {
      assertEquals(429, e.status);
    } finally {
      registry.close();
      resources.close();
    }
  }

  /** 仅配置全局读并发时，写路径保持本节点行为，读路径受全局限额约束。 */
  @Test
  public void readOnlyGlobalConcurrencyIsSupported() throws Exception {
    String url = h2Url();
    TenantProperties properties = properties(url, 0, 1, 5000, 0);
    TenantResources resources = new TenantResources(properties);
    TenantGlobalConcurrency concurrency = new TenantGlobalConcurrency(properties, resources);
    try {
      assertNotNull(concurrency.acquire(TENANT, TenantRegistry.Direction.READ, 16, 0));
      assertNull(concurrency.acquire(TENANT, TenantRegistry.Direction.READ, 16, 0));
      assertNotNull(concurrency.acquire(TENANT, TenantRegistry.Direction.WRITE, 16, 0));
    } finally {
      concurrency.close();
      resources.close();
    }
  }

  /** 创建独立的命名H2库；同一名称可被两个资源池共享，用于模拟多实例。 */
  private static String h2Url() {
    return "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000";
  }

  /** 构造最小租户配置；全局并发、读并发、租约和权重由具体用例指定。 */
  private static TenantProperties properties(
      String url, int globalConcurrent, int globalReadConcurrent, int leaseMs, int weight) {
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
    definition.setGlobalMaxConcurrent(globalConcurrent);
    definition.setGlobalMaxReadConcurrent(globalReadConcurrent);
    definition.setGlobalConcurrencyLeaseMs(leaseMs);
    definition.setGlobalConcurrencyWeight(weight);
    properties.getTenants().put(TENANT, definition);
    return properties;
  }
}

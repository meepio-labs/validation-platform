package meepio.reconcile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.model.Models.EvidenceEvent;
import meepio.reconcile.api.model.Models.Receipt;
import meepio.reconcile.api.security.TenantContext;
import meepio.reconcile.examples.PlatformSingleRulesExample;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.server.tenant.SceneQuotaDefinition;
import meepio.reconcile.server.tenant.TenantDefinition;
import meepio.reconcile.server.tenant.TenantRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 验证租户内场景级配额、未配置场景兼容行为和服务层接入效果。 */
public final class SceneQuotaTest {
  /** 显式配置的场景相互隔离；未配置场景继续只受租户总预算约束。 */
  @Test
  public void configuredScenesAreIsolatedAndUnconfiguredScenesRemainUnbounded() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      TenantRegistry registry = new TenantRegistry(definitions(), metrics);
      try (TenantRegistry.ScenePermit limit =
          registry.enterScene("alpha", "trade-source", "LIMIT_CHECK")) {
        try (TenantRegistry.ScenePermit other =
            registry.enterScene("alpha", "trade-source", "OTHER_CONFIGURED")) {
          // 两个场景各自都有 1 个并发槽，互不挤占。
        }
        try {
          registry.enterScene("alpha", "trade-source", "LIMIT_CHECK");
          fail("Expected scene concurrency limit");
        } catch (ProtocolException e) {
          assertEquals(429, e.status);
        }
        try (TenantRegistry.ScenePermit unconfigured =
            registry.enterScene("alpha", "trade-source", "UNCONFIGURED")) {
          // 未配置场景没有独立通道，不能因为其他场景打满而被拒绝。
        }
      }
      assertEquals(1, sceneValue(metrics, "LIMIT_CHECK"), 0);
      assertEquals(0, sceneValue(metrics, "OTHER_CONFIGURED"), 0);
    }
  }

  /** 服务层在进入数据库前应用场景配额，拒绝会返回429并记录场景维度指标。 */
  @Test
  public void serviceIngestHonorsSceneQuotaBeforeDatabase() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      TenantRegistry registry = new TenantRegistry(definitions(), metrics);
      ValidationService service = new ValidationService(PlatformTest.database());
      ReflectionTestUtils.setField(service, "tenantRegistry", registry);
      try (TenantContext ignored = TenantContext.open("alpha")) {
        service.registerScene("admin", PlatformSingleRulesExample.platformPlan());
      }
      EvidenceEvent event = event("scene-quota-event");
      try (TenantContext ignored = TenantContext.open("alpha");
          TenantRegistry.ScenePermit blocked =
              registry.enterScene("alpha", "trade-source", "LIMIT_CHECK")) {
        try {
          service.openCase("trade-source", event);
          fail("Expected scene quota rejection");
        } catch (ProtocolException e) {
          assertEquals(429, e.status);
        }
      }
      try (TenantContext ignored = TenantContext.open("alpha")) {
        Receipt receipt = service.openCase("trade-source", event);
        assertEquals("ACCEPTED", receipt.status);
      }
      assertEquals(1, sceneValue(metrics, "LIMIT_CHECK"), 0);
    }
  }

  /** 构造一个租户和两个显式限流场景；租户总预算大于场景预算便于验证隔离。 */
  private static Map<String, TenantDefinition> definitions() {
    TenantDefinition definition = new TenantDefinition();
    definition.setIngestQps(100);
    definition.setMaxConcurrent(4);
    definition.getPrincipals().put("alpha-source", "trade-source");
    definition.getPrincipals().put("alpha-admin", "admin");
    definition
        .getSceneQuotas()
        .put("trade-source", new LinkedHashMap<String, SceneQuotaDefinition>());
    definition.getSceneQuotas().get("trade-source")
        .put("LIMIT_CHECK", quota(100, 1));
    definition.getSceneQuotas().get("trade-source")
        .put("OTHER_CONFIGURED", quota(100, 1));
    Map<String, TenantDefinition> result = new LinkedHashMap<>();
    result.put("alpha", definition);
    return result;
  }

  /** 构造场景配额；0 表示沿用租户对应预算。 */
  private static SceneQuotaDefinition quota(int qps, int concurrent) {
    SceneQuotaDefinition quota = new SceneQuotaDefinition();
    quota.setIngestQps(qps);
    quota.setMaxConcurrent(concurrent);
    return quota;
  }

  /** 构造打开实例所需的最小事件；openCase 不要求终态结果。 */
  private static EvidenceEvent event(String eventId) {
    EvidenceEvent event = new EvidenceEvent();
    event.eventId = eventId;
    event.appId = "trade-source";
    event.sceneId = "LIMIT_CHECK";
    event.planId = "limit-single";
    event.runId = "scene-quota-run";
    event.stage = "CALCULATION";
    event.matchKey = "scene-quota-business";
    return event;
  }

  /** 从Prometheus文本读取指定场景的拒绝指标。 */
  private static double sceneValue(PlatformMetrics metrics, String sceneId) {
    for (String line : metrics.scrape().split("\\n")) {
      if (line.startsWith("reconcile_platform_scene_quota_rejections_total")
          && line.contains("tenant=\"alpha\"")
          && line.contains("app=\"trade-source\"")
          && line.contains("scene=\"" + sceneId + "\"")) {
        return Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
      }
    }
    throw new AssertionError("Missing scene quota metric: " + sceneId);
  }
}

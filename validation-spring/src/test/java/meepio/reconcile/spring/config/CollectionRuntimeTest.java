package meepio.reconcile.spring.config;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.Collections;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.sdk.capture.CaptureBinding;
import meepio.reconcile.sdk.capture.Collector;
import meepio.reconcile.sdk.key.RuleKeyResolver;
import meepio.reconcile.spring.aop.CaptureAdvisor;
import org.junit.Test;

/** 验证配置热更新边界、失败降级和平台配置摘要校验。 */
public class CollectionRuntimeTest {
  /** 测试用配置通道；按测试要求返回成功、错误或篡改摘要。 */
  private static final class FakeTransport implements ConfigPullTransport {
    /** 当前待返回配置。 */
    private CollectionOptions payload;
    /** 是否模拟网络失败。 */
    private boolean fail;
    /** 是否故意返回错误摘要。 */
    private boolean wrongDigest;
    /** 注入测试行为。 */
    FakeTransport(CollectionOptions payload) {
      this.payload = payload;
    }
    /** 执行一次拉取，模拟配置服务返回。 */
    public ConfigPullResponse pull(ConfigPullRequest request) throws IOException {
      if (fail) throw new IOException("network unavailable");
      ConfigPullResponse response = new ConfigPullResponse();
      response.reconcile = Json.tree(payload);
      response.configDigest = wrongDigest ? "bad-digest" : Json.digest(payload);
      response.revision = 2;
      response.message = "test";
      return response;
    }
  }

  /** 采样比例热更新应立即生效，且不会改变投递池等运行期配置。 */
  @Test
  public void hotUpdateReplacesBindingsAtomically() {
    RuntimeFixture fixture = new RuntimeFixture();
    assertNotNull(
        fixture.collector.prepare(
            "binding", new Object[] {"key"}, "ok", Collections.emptyMap(), null, null));
    CollectionOptions next = fixture.options();
    next.bindings.get(0).sampleRate = 0;
    assertEquals(CollectionRuntime.ApplyResult.APPLIED, fixture.runtime.apply(next));
    assertNull(
        fixture.collector.prepare(
            "binding", new Object[] {"key"}, "ok", Collections.emptyMap(), null, null));
  }

  /** 运行期池参数变更不允许热更新，避免出现新旧对象使用不同投递资源。 */
  @Test
  public void runtimeOnlyChangesRequireRestart() {
    RuntimeFixture fixture = new RuntimeFixture();
    CollectionOptions next = fixture.options();
    next.workerThreads = 3;
    assertEquals(CollectionRuntime.ApplyResult.RESTART_REQUIRED, fixture.runtime.apply(next));
    assertEquals(2, fixture.runtime.current().workerThreads);
  }

  /** 摘要不合法时保留旧配置；后续正确配置仍可恢复热更新。 */
  @Test
  public void refreshFailuresKeepCurrentConfig() {
    RuntimeFixture fixture = new RuntimeFixture();
    CollectionOptions remote = fixture.options();
    remote.bindings.get(0).sampleRate = 0;
    FakeTransport transport = new FakeTransport(remote);
    CollectionConfigRefresher refresher =
        new CollectionConfigRefresher(
            transport,
            fixture.runtime,
            "app",
            null,
            Collections.singletonList("scene"),
            60000L);
    transport.wrongDigest = true;
    assertFalse(refresher.refreshNow());
    assertEquals("ERROR", refresher.status().state);
    assertNotNull(
        fixture.collector.prepare(
            "binding", new Object[] {"key"}, "ok", Collections.emptyMap(), null, null));

    transport.wrongDigest = false;
    assertTrue(refresher.refreshNow());
    assertEquals("READY", refresher.status().state);
    assertEquals(2, refresher.status().serverRevision);
    assertNull(
        fixture.collector.prepare(
            "binding", new Object[] {"key"}, "ok", Collections.emptyMap(), null, null));
  }

  /** 构造一套最小可运行配置、采集器和热更新网关。 */
  private static final class RuntimeFixture {
    /** 当前采集器。 */
    final Collector collector;
    /** 热更新网关。 */
    final CollectionRuntime runtime;
    /** 构造默认配置和运行对象。 */
    RuntimeFixture() {
      CollectionOptions options = CollectionRuntimeTest.options();
      collector = new Collector(options.bindings, new RuleKeyResolver(), null);
      CaptureAdvisor advisor = new CaptureAdvisor(collector, options.methods, options.scopes);
      runtime = new CollectionRuntime(options, collector, advisor);
    }
    /** 返回一份新的合法配置副本，测试可安全修改。 */
    CollectionOptions options() {
      return Json.copy(runtime.current(), CollectionOptions.class);
    }
  }

  /** 生成合法的最小采集配置，使用规则键从第一个入参提取关联键。 */
  private static CollectionOptions options() {
    CollectionOptions options = new CollectionOptions();
    CaptureBinding binding = new CaptureBinding();
    binding.bindingId = "binding";
    binding.appId = "app";
    binding.sceneId = "scene";
    binding.planId = "plan";
    binding.side = "BASELINE";
    binding.runId = "default";
    binding.stage = "CALCULATION";
    binding.correlationMode = CaptureBinding.CorrelationMode.RULE;
    binding.keyPaths.put("id", "/args/0");
    binding.sampleRate = 1;
    options.bindings.add(binding);
    options.validate();
    return options;
  }
}

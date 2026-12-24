package meepio.reconcile.monitoring.rocketmq;

import static org.junit.Assert.assertEquals;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/** 验证 RocketMQ 位点差指标的刷新、失败降级和生命周期行为。 */
public final class RocketMqBacklogMonitorTest {
  /** 测试用 Provider；按逻辑通道返回固定快照或抛出指定异常。 */
  private static final class FakeProvider implements RocketMqBacklogProvider {
    /** 逻辑通道到快照的映射，空值表示本轮采集失败。 */
    private final Map<String, RocketMqBacklogSnapshot> snapshots = new HashMap<>();
    /** close 调用次数，用于验证生命周期只释放一次。 */
    private final AtomicInteger closeCount = new AtomicInteger();

    /** 注册一个通道的下一轮快照。 */
    void put(String channel, RocketMqBacklogSnapshot snapshot) {
      snapshots.put(channel, snapshot);
    }

    /** 返回固定快照；未配置时模拟 NameServer 或 Broker 采集失败。 */
    @Override
    public RocketMqBacklogSnapshot snapshot(RocketMqConsumerChannel channel) {
      RocketMqBacklogSnapshot snapshot = snapshots.get(channel.channel());
      if (snapshot == null) throw new IllegalStateException("collection failed");
      return snapshot;
    }

    /** 记录关闭次数，供断言重复关闭安全。 */
    @Override
    public void close() {
      closeCount.incrementAndGet();
    }
  }

  /** 成功采集导出 backlog、inflight，并把 stale 清零。 */
  @Test
  public void exportsSuccessfulBacklogSnapshot() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    FakeProvider provider = new FakeProvider();
    provider.put("EVIDENCE", new RocketMqBacklogSnapshot(12, 3));
    RocketMqConsumerChannel channel =
        new RocketMqConsumerChannel("platform", "EVIDENCE", "topic", "group", "127.0.0.1:9876");
    AtomicLong clock = new AtomicLong(10_000L);
    try (RocketMqBacklogMonitor monitor =
        new RocketMqBacklogMonitor(
            registry, Arrays.asList(channel), provider, 30000L, clock::get)) {
      monitor.refresh();
      assertEquals(
          12.0,
          registry
              .get("reconcile.rocketmq.consumer.backlog")
              .tag("tenant", "platform")
              .tag("channel", "EVIDENCE")
              .gauge()
              .value(),
          0.0);
      assertEquals(
          3.0,
          registry
              .get("reconcile.rocketmq.consumer.inflight")
              .tag("topic", "topic")
              .tag("group", "group")
              .gauge()
              .value(),
          0.0);
      assertEquals(0.0, registry.get("reconcile.rocketmq.consumer.stale").gauge().value(), 0.0);
      assertEquals(
          0.0,
          registry
              .get("reconcile.rocketmq.consumer.last.success.age.seconds")
              .gauge()
              .value(),
          0.0);
    }
  }

  /** 采集失败保留最后一次成功值，同时暴露 stale、错误次数和成功数据年龄。 */
  @Test
  public void keepsLastSuccessfulValueWhenCollectionFails() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    FakeProvider provider = new FakeProvider();
    provider.put("DISPATCH", new RocketMqBacklogSnapshot(20, 5));
    RocketMqConsumerChannel channel =
        new RocketMqConsumerChannel("tenant-a", "DISPATCH", "topic", "group", "127.0.0.1:9876");
    AtomicLong clock = new AtomicLong(1_000_000L);
    RocketMqBacklogMonitor monitor =
        new RocketMqBacklogMonitor(
            registry, Arrays.asList(channel), provider, 30000L, clock::get);
    monitor.refresh();
    provider.put("DISPATCH", null);
    clock.set(1_006_500L);
    monitor.refresh();
    assertEquals(20.0, registry.get("reconcile.rocketmq.consumer.backlog").gauge().value(), 0.0);
    assertEquals(5.0, registry.get("reconcile.rocketmq.consumer.inflight").gauge().value(), 0.0);
    assertEquals(1.0, registry.get("reconcile.rocketmq.consumer.stale").gauge().value(), 0.0);
    assertEquals(
        1.0,
        registry.get("reconcile.rocketmq.consumer.collection.errors").gauge().value(),
        0.0);
    assertEquals(
        6.5,
        registry.get("reconcile.rocketmq.consumer.last.success.age.seconds").gauge().value(),
        0.0);
    monitor.close();
    monitor.close();
    assertEquals(1, provider.closeCount.get());
  }

  /** 监控关闭或后端未启用时不注册指标、不访问 Provider。 */
  @Test
  public void disabledMonitorCreatesNoResources() {
    RocketMqBacklogMonitor monitor =
        RocketMqBacklogMonitor.start(null, null, null, 30000L, System::currentTimeMillis);
    monitor.refresh();
    monitor.close();
    monitor.close();
  }

  /** 同一租户同一逻辑通道重复注册会启动期失败，防止 Gauge 标签冲突。 */
  @Test(expected = IllegalArgumentException.class)
  public void duplicateChannelIsRejected() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    RocketMqConsumerChannel channel =
        new RocketMqConsumerChannel("tenant-a", "EVIDENCE", "topic", "group", "127.0.0.1:9876");
    new RocketMqBacklogMonitor(
        registry,
        Arrays.asList(channel, channel),
        new FakeProvider(),
        30000L,
        System::currentTimeMillis);
  }
}

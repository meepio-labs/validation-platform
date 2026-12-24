package meepio.reconcile.server.monitoring;

import static org.junit.Assert.assertEquals;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import meepio.reconcile.monitoring.spi.MonitoringBackend;
import org.junit.Test;

/** 验证平台队列快照指标，防止看板引用的名称、标签或负数保护被误改。 */
public final class PlatformMetricsTest {
  /** 后台线程写入内存快照后，Prometheus 抓取只读数量和最老积压年龄，不再查数据库。 */
  @Test
  public void exportsDurableQueueStateGauges() {
    final MeterRegistry registry = new SimpleMeterRegistry();
    MonitoringBackend backend =
        new MonitoringBackend() {
          @Override
          public MeterRegistry registry() {
            return registry;
          }

          @Override
          public void close() {
            registry.close();
          }
        };
    try (PlatformMetrics metrics = new PlatformMetrics(backend)) {
      long now = 1_800_000_000_000L;
      metrics.queueStates(12, 3, now - 2500L, now - 60000L, now);
      assertEquals(
          12.0,
          registry.get("reconcile.platform.queue").tag("state", "PENDING").gauge().value(),
          0.0);
      assertEquals(
          3.0, registry.get("reconcile.platform.queue").tag("state", "DEAD").gauge().value(), 0.0);
      assertEquals(
          2.5,
          registry
              .get("reconcile.platform.queue.oldest.age.seconds")
              .tag("state", "PENDING")
              .gauge()
              .value(),
          0.0);
      assertEquals(
          60.0,
          registry
              .get("reconcile.platform.queue.oldest.age.seconds")
              .tag("state", "DEAD")
              .gauge()
              .value(),
          0.0);
      metrics.queueStates(-1, -2, now - 1000L, now - 1000L, now);
      assertEquals(
          0.0,
          registry.get("reconcile.platform.queue").tag("state", "PENDING").gauge().value(),
          0.0);
      assertEquals(
          0.0, registry.get("reconcile.platform.queue").tag("state", "DEAD").gauge().value(), 0.0);
      assertEquals(
          0.0,
          registry
              .get("reconcile.platform.queue.oldest.age.seconds")
              .tag("state", "PENDING")
              .gauge()
              .value(),
          0.0);
    }
  }
}

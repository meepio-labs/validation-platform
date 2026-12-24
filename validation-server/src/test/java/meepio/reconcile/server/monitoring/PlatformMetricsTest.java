package meepio.reconcile.server.monitoring;

import static org.junit.Assert.assertEquals;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import meepio.reconcile.monitoring.spi.MonitoringBackend;
import org.junit.Test;

/** 验证平台队列快照指标，防止看板引用的名称、标签或负数保护被误改。 */
public final class PlatformMetricsTest {
  /** 后台线程写入内存快照后，Prometheus 抓取只能读取 PENDING / DEAD 两个 Gauge。 */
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
      metrics.queueStates(12, 3);
      assertEquals(
          12.0,
          registry.get("reconcile.platform.queue").tag("state", "PENDING").gauge().value(),
          0.0);
      assertEquals(
          3.0, registry.get("reconcile.platform.queue").tag("state", "DEAD").gauge().value(), 0.0);
      metrics.queueStates(-1, -2);
      assertEquals(
          0.0,
          registry.get("reconcile.platform.queue").tag("state", "PENDING").gauge().value(),
          0.0);
      assertEquals(
          0.0, registry.get("reconcile.platform.queue").tag("state", "DEAD").gauge().value(), 0.0);
    }
  }
}

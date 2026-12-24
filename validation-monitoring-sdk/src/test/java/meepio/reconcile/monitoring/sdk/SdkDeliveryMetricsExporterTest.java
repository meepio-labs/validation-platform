package meepio.reconcile.monitoring.sdk;

import static org.junit.Assert.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import meepio.reconcile.sdk.capture.DeliveryMetrics;
import org.junit.*;

/** 验证 SDK 指标名称、标签和读取值，防止监控面板引用失效。 */
public class SdkDeliveryMetricsExporterTest {
  @Test
  public void exportsDeliveryAndFileMetrics() {
    DeliveryMetrics metrics = new DeliveryMetrics();
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SdkDeliveryMetricsExporter exporter = new SdkDeliveryMetricsExporter(metrics);
    exporter.bindTo(registry);
    metrics.dropped.incrementAndGet();
    metrics.filePending.set(7);
    metrics.fileBufferedBytes.set(1024);
    assertEquals(
        1.0,
        registry.get("reconcile.sdk.delivery").tag("outcome", "dropped").functionCounter().count(),
        0.0);
    assertEquals(
        7.0,
        registry.get("reconcile.sdk.file.current").tag("state", "pending").gauge().value(),
        0.0);
    assertEquals(
        1024.0,
        registry.get("reconcile.sdk.file.current")
            .tag("state", "buffered_bytes")
            .gauge()
            .value(),
        0.0);
  }

  @Test
  public void bindingSameRegistryIsIdempotent() {
    DeliveryMetrics metrics = new DeliveryMetrics();
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SdkDeliveryMetricsExporter exporter = new SdkDeliveryMetricsExporter(metrics);
    exporter.bindTo(registry);
    exporter.bindTo(registry);
    metrics.queued.incrementAndGet();
    assertEquals(
        1.0,
        registry.get("reconcile.sdk.delivery").tag("outcome", "queued").functionCounter().count(),
        0.0);
  }
}

package meepio.reconcile.monitoring.sdk;

import io.micrometer.core.instrument.MeterRegistry;
import meepio.reconcile.sdk.capture.DeliveryMetrics;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 普通 Spring 与 Boot 共用的 SDK 指标装配。
 *
 * <p>Boot 环境可被 starter 自动导入；普通 Spring MVC 可使用 {@code @Import} 显式导入。模块只声明
 * MeterBinder，实际是否绑定由当前容器中的 MeterRegistry 决定。
 */
@Configuration(proxyBeanMethods = false)
public class SdkMetricsConfiguration {
  /** 将采集链路共享的 DeliveryMetrics 绑定到使用方已有监控注册表。 */
  @Bean
  public SdkDeliveryMetricsExporter sdkDeliveryMetricsExporter(
      DeliveryMetrics metrics, MeterRegistry registry) {
    SdkDeliveryMetricsExporter exporter = new SdkDeliveryMetricsExporter(metrics);
    exporter.bindTo(registry);
    return exporter;
  }
}

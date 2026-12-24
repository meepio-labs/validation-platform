package meepio.reconcile.boot;

import meepio.reconcile.api.transport.EvidenceTransport;
import meepio.reconcile.api.http.HttpJsonClient;
import meepio.reconcile.spring.config.CollectionConfigRefresher;
import meepio.reconcile.spring.config.CollectionRuntime;
import meepio.reconcile.spring.config.HttpConfigPullTransport;
import meepio.reconcile.monitoring.sdk.SdkDeliveryMetricsExporter;
import meepio.reconcile.sdk.capture.AsyncEvidencePublisher;
import meepio.reconcile.sdk.capture.Collector;
import meepio.reconcile.sdk.capture.DeliveryMetrics;
import meepio.reconcile.sdk.context.ContextPropagation;
import meepio.reconcile.sdk.context.ContextTransportAdapter;
import meepio.reconcile.sdk.key.ReconcileKeyResolver;
import meepio.reconcile.sdk.key.RuleKeyResolver;
import meepio.reconcile.spring.aop.CaptureAdvisor;
import meepio.reconcile.spring.config.CollectionOptions;
import meepio.reconcile.spring.config.CollectionOptionsLoader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.core.io.Resource;

/** Boot 2 自动装配；只在提供上报通道且显式开启采集时生效，不创建 DataSource。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "reconcile.enabled", havingValue = "true")
public class CollectionAutoConfiguration {
  /** 从统一 JSON 配置读取绑定；业务可以自己提供同类型 Bean。 */
  @Bean
  @ConditionalOnMissingBean
  public CollectionOptions collectionOptions(
      @Value("${reconcile.config:classpath:reconcile.json}") Resource resource)
      throws java.io.IOException {
    return CollectionOptionsLoader.load(resource);
  }
  /** 发送和采集监控指标。 */
  @Bean
  @ConditionalOnMissingBean
  public DeliveryMetrics collectionMetrics() {
    return new DeliveryMetrics();
  }
  /** 应用已有 Micrometer 注册表时导出采集 SDK 指标；未接入监控系统不创建额外依赖。 */
  @Bean
  @ConditionalOnBean(io.micrometer.core.instrument.MeterRegistry.class)
  @ConditionalOnMissingBean(SdkDeliveryMetricsExporter.class)
  public SdkDeliveryMetricsExporter sdkDeliveryMetricsExporter(
      DeliveryMetrics metrics, io.micrometer.core.instrument.MeterRegistry registry) {
    SdkDeliveryMetricsExporter exporter = new SdkDeliveryMetricsExporter(metrics);
    exporter.bindTo(registry);
    return exporter;
  }
  /** 上下文透传与发送通道独立配置，缺省全部关闭。 */
  @Bean
  @ConditionalOnMissingBean(ContextPropagation.class)
  public ContextPropagation contextPropagation(
      CollectionOptions options, org.springframework.beans.factory.ListableBeanFactory beans) {
    return new ContextPropagation(
        options.propagation, beans.getBeansOfType(ContextTransportAdapter.class).values());
  }
  /** 缺省关联规则，可被使用方复杂键解析 Bean 替换。 */
  @Bean
  @ConditionalOnMissingBean(ReconcileKeyResolver.class)
  public ReconcileKeyResolver collectionKeyResolver() {
    return new RuleKeyResolver();
  }
  /** 业务需提供 RocketMQ、原生 HTTP、OpenFeign 或可选 RPC 通道，缺少通道时启动失败以避免静默漏采。 */
  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  public AsyncEvidencePublisher collectionPublisher(
      EvidenceTransport transport, CollectionOptions options, DeliveryMetrics metrics) {
    return new AsyncEvidencePublisher(transport, options, metrics);
  }
  /** 自动组装采集器；调用方无需编写校验程序。 */
  @Bean
  @ConditionalOnMissingBean
  public Collector collector(
      CollectionOptions options, ReconcileKeyResolver resolver, AsyncEvidencePublisher publisher) {
    return new Collector(options.bindings, resolver, publisher);
  }
  /** 显式采集门面与 AOP 共用 Collector 和指标，不创建额外线程池。 */
  @Bean
  @ConditionalOnMissingBean
  public meepio.reconcile.sdk.client.ReconcileClient reconcileClient(Collector collector, DeliveryMetrics metrics) {
    return new meepio.reconcile.sdk.client.ReconcileClient(collector, metrics);
  }
  /** 创建普通 Spring Advisor，支持配置式与注解式 AOP。 */
  @Bean
  @ConditionalOnMissingBean
  public CaptureAdvisor collectionAdvisor(Collector collector, CollectionOptions options) {
    return new CaptureAdvisor(collector, options.methods, options.scopes);
  }
  /** 提供热更新网关；Boot和普通Spring均使用同一套原子替换逻辑。 */
  @Bean
  @ConditionalOnMissingBean
  public CollectionRuntime collectionRuntime(
      CollectionOptions options, Collector collector, CaptureAdvisor advisor) {
    return new CollectionRuntime(options, collector, advisor);
  }
  /** 配置刷新默认关闭；开启后必须提供平台HTTP地址和SDK认证令牌。 */
  @Bean(initMethod = "start", destroyMethod = "stop")
  @ConditionalOnProperty(
      name = "reconcile.config-refresh.enabled",
      havingValue = "true",
      matchIfMissing = false)
  @ConditionalOnMissingBean(CollectionConfigRefresher.class)
  public CollectionConfigRefresher collectionConfigRefresher(
      CollectionOptions options,
      CollectionRuntime runtime,
      @Value("${reconcile.config-refresh.base-url}") String baseUrl,
      @Value("${reconcile.config-refresh.token}") String token,
      @Value("${reconcile.app-id:}") String configuredAppId,
      @Value("${reconcile.producer:}") String producer,
      @Value("${reconcile.config-refresh.scene-ids:}") String sceneIds,
      @Value("${reconcile.config-refresh.interval-ms:60000}") long intervalMs,
      @Value("${reconcile.config-refresh.timeout-ms:5000}") int timeoutMs) {
    String appId = configuredAppId == null || configuredAppId.isEmpty() ? defaultAppId(options) : configuredAppId;
    java.util.List<String> scenes = new java.util.ArrayList<String>();
    if (sceneIds != null && !sceneIds.isEmpty()) {
      for (String scene : sceneIds.split(",")) {
        String value = scene.trim();
        if (!value.isEmpty()) scenes.add(value);
      }
    }
    HttpConfigPullTransport transport =
        new HttpConfigPullTransport(new HttpJsonClient(baseUrl, token, timeoutMs));
    return new CollectionConfigRefresher(
        transport, runtime, appId, producer, scenes, intervalMs);
  }
  /** 未存在自动代理创建器时启用原生 Advisor 代理，避免重复代理。 */
  @Bean
  @ConditionalOnMissingBean(
      org.springframework.aop.framework.autoproxy.AbstractAutoProxyCreator.class)
  public static org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator
      collectionAutoProxyCreator() {
    return new org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator();
  }
  /** 未显式配置应用标识时使用首个绑定应用，保持与平台“单应用配置包”约束一致。 */
  private static String defaultAppId(CollectionOptions options) {
    if (options == null || options.bindings == null || options.bindings.isEmpty())
      throw new IllegalArgumentException("reconcile.app-id is required when bindings are empty");
    return options.bindings.get(0).appId;
  }
}

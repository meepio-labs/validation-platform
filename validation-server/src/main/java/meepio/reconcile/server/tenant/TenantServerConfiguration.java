package meepio.reconcile.server.tenant;

import meepio.reconcile.engine.operator.RuleOperatorRegistry;
import meepio.reconcile.server.schedule.PlatformWorker;
import meepio.reconcile.store.Database;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;

/** 多租户运行时配置；显式启用后替代单库和共享 Worker，复用原有全部 HTTP 控制器。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.tenancy.enabled", havingValue = "true")
@EnableConfigurationProperties(TenantProperties.class)
public class TenantServerConfiguration {
  /** 启动校验身份归属和配额。 */
  @Bean(destroyMethod = "close")
  public TenantRegistry tenantRegistry(
      TenantProperties p,
      meepio.reconcile.server.monitoring.PlatformMetrics metrics,
      TenantGlobalQuota globalQuota,
      TenantGlobalConcurrency globalConcurrency) {
    return new TenantRegistry(p.getTenants(), metrics, globalQuota, globalConcurrency);
  }
  /** 创建独立存储资源；容器关闭时统一回收。 */
  @Bean(destroyMethod = "close")
  public TenantResources tenantResources(
      TenantProperties p,
      meepio.reconcile.server.config.ValidationServerProperties serverProperties,
      meepio.reconcile.server.notification.NotificationRegistry notificationRegistry,
      meepio.reconcile.server.monitoring.PlatformMetrics metrics,
      meepio.reconcile.store.archive.ArchiveStorage archive) {
    TenantResources resources = new TenantResources(p);
    resources.configureArchives(archive);
    resources.setOperationalMetrics(metrics);
    resources.setNotificationRegistry(notificationRegistry);
    resources.setRetryPolicy(serverProperties.getWorkRetry().toPolicy());
    resources.setScheduling(serverProperties.getWorkScheduling());
    return resources;
  }
  /** 创建租户库全局令牌桶协调器；未配置全局限额时不建立数据库行。 */
  @Bean(destroyMethod = "close")
  public TenantGlobalQuota tenantGlobalQuota(
      TenantProperties p, TenantResources resources) {
    return new TenantGlobalQuota(p, resources);
  }
  /** 创建租户库全局并发槽协调器；未配置全局限额时不建立数据库行。 */
  @Bean
  public TenantGlobalConcurrency tenantGlobalConcurrency(
      TenantProperties p, TenantResources resources) {
    return new TenantGlobalConcurrency(p, resources);
  }
  /** 与原服务的 Qualifier 一致，已有业务及管理 Mapper 均经过可信租户路由。 */
  @Bean
  public Database platformDatabase(TenantResources resources) {
    return resources.routingDatabase();
  }
  /** 在已完成令牌认证之后执行，拒绝未知租户或越权租户提示。 */
  @Bean
  public FilterRegistrationBean<TenantAuthenticationFilter> tenantAuthentication(
      TenantRegistry registry) {
    FilterRegistrationBean<TenantAuthenticationFilter> bean =
        new FilterRegistrationBean<>(new TenantAuthenticationFilter(registry));
    bean.setOrder(-90);
    bean.addUrlPatterns("/*");
    return bean;
  }
  /** 默认租户 MYSQL 调度；选择 ROCKETMQ 时由可选多租户 MQ 模块装配，缺少模块必须启动失败。 */
  @Bean
  public org.springframework.beans.factory.SmartInitializingSingleton tenantWorkers(
      TenantResources resources,
      TenantProperties p,
      RuleOperatorRegistry operators,
      org.springframework.core.env.Environment env,
      org.springframework.context.ApplicationContext context) {
    return () -> {
      if (!context
          .getBean(meepio.reconcile.server.config.ValidationServerProperties.class)
          .getExecutorTokens()
          .isEmpty())
        throw new IllegalStateException(
            "Tenant mode requires tenant-scoped remote executor configuration; global executorTokens are not supported");
      String mode = env.getProperty("validation.server.scheduling-mode", "MYSQL");
      if ("ROCKETMQ".equalsIgnoreCase(mode)) {
        if (!context.containsBean("tenantRocketMqRuntime"))
          throw new IllegalStateException("Tenant RocketMQ module/configuration required");
        return;
      }
      p.getTenants()
          .forEach(
              (tenant, d) -> {
                PlatformWorker worker =
                    resources.configureWorker(tenant, d.getWorkerThreads(), operators, null);
                context
                    .getBeansOfType(meepio.reconcile.engine.spi.RuleExecutor.class)
                    .forEach(worker::registerRule);
                worker.start();
              });
    };
  }
}

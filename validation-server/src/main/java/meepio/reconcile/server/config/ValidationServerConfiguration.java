package meepio.reconcile.server.config;

import com.zaxxer.hikari.HikariDataSource;
import meepio.reconcile.api.model.Models.ExecutorType;
import meepio.reconcile.server.approval.DirectPublishApprovalService;
import meepio.reconcile.server.approval.PublishApprovalService;
import meepio.reconcile.server.approval.RequiredPublishApprovalService;
import meepio.reconcile.server.controller.ConsoleController;
import meepio.reconcile.server.controller.VueConsoleController;
import meepio.reconcile.server.schedule.PlatformScheduleTransport;
import meepio.reconcile.server.schedule.PlatformWorker;
import meepio.reconcile.server.schedule.RpcTaskDispatcher;
import meepio.reconcile.server.schedule.SchedulingMode;
import meepio.reconcile.server.service.ManagedDesignService;
import meepio.reconcile.server.service.ObservabilityService;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.store.Database;
import meepio.reconcile.web.config.ValidationJsonConfiguration;
import meepio.reconcile.web.exception.ValidationExceptionHandler;
import meepio.reconcile.web.security.BearerAuthenticationFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;

/** 平台 Spring Boot 装配。创建平台数据源、MyBatis-Plus 存储和异步规则调度器。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
  ValidationServerProperties.class,
  meepio.reconcile.server.service.ObservabilityProperties.class
})
@Import({
  meepio.reconcile.server.lifecycle.LifecycleConfiguration.class,
  ValidationExceptionHandler.class,
  ValidationService.class,
  meepio.reconcile.server.notification.NotificationConfiguration.class,
  ObservabilityService.class,
  meepio.reconcile.server.service.WorkOperationsService.class,
  ManagedDesignService.class,
  meepio.reconcile.server.statistics.StatisticsConfiguration.class,
  meepio.reconcile.server.workflow.FindingWorkflowConfiguration.class,
  ValidationJsonConfiguration.class,
  meepio.reconcile.server.tenant.TenantServerConfiguration.class,
  RuleOperatorConfiguration.class,
  meepio.reconcile.server.monitoring.PlatformMonitoringConfiguration.class
})
public class ValidationServerConfiguration {
  /** 构造平台池化数据源，连接参数来自部署配置，容器关闭时释放。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean(destroyMethod = "close")
  public HikariDataSource platformDataSource(ValidationServerProperties p) {
    HikariDataSource ds = new HikariDataSource();
    ds.setJdbcUrl(p.getJdbcUrl());
    ds.setUsername(p.getDbUser());
    ds.setPassword(p.getDbPassword());
    ds.setMaximumPoolSize(16);
    ds.setPoolName("validation-platform");
    return ds;
  }

  /** 创建 MyBatis-Plus 存储入口并按显式配置初始化本地 DDL。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean
  public Database platformDatabase(
      @Qualifier("platformDataSource") javax.sql.DataSource ds,
      ValidationServerProperties p,
      meepio.reconcile.store.archive.ArchiveStorage archive,
      meepio.reconcile.server.lifecycle.LifecycleProperties lifecycle) {
    Database db = new Database(ds);
    if (p.getInitializeSchema()) db.initialize(p.getSchema());
    db.configureArchive(archive, lifecycle.getNamespace());
    return db;
  }

  /** 创建平台异步调度器，平台规则默认本地执行，远程适配仅显式配置时注册。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean(initMethod = "start", destroyMethod = "close")
  public PlatformWorker platformWorker(
      @Qualifier("platformDatabase") Database db,
      ValidationService service,
      ValidationServerProperties p,
      meepio.reconcile.engine.operator.RuleOperatorRegistry operators,
      org.springframework.context.ApplicationContext context) {
    PlatformScheduleTransport transport = null;
    if (p.getSchedulingMode() == SchedulingMode.ROCKETMQ) {
      java.util.Map<String, PlatformScheduleTransport> transports =
          context.getBeansOfType(PlatformScheduleTransport.class);
      if (transports.size() != 1)
        throw new IllegalStateException(
            "ROCKETMQ scheduling requires exactly one PlatformScheduleTransport bean");
      transport = transports.values().iterator().next();
    }
    PlatformWorker worker =
        new PlatformWorker(db, service, operators, transport)
            .retryPolicy(p.getWorkRetry().toPolicy())
            .scheduling(p.getWorkScheduling());
    context
        .getBeansOfType(meepio.reconcile.engine.spi.RuleExecutor.class)
        .forEach((name, executor) -> worker.registerRule(name, executor));
    if (!p.getExecutorTokens().isEmpty()) {
      worker.register(ExecutorType.RPC, new RpcTaskDispatcher(service, p.getExecutorTokens()));
      worker.register(ExecutorType.REMOTE, new RpcTaskDispatcher(service, p.getExecutorTokens()));
    }
    return worker;
  }

  /** 注册容器关闭回调以停止平台后台执行线程。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean
  public org.springframework.context.ApplicationListener<
          org.springframework.context.event.ContextClosedEvent>
      validationPlatformShutdown(PlatformWorker worker) {
    return event -> worker.close();
  }

  /** 按部署配置装配发布审批扩展点；业务侧提供自定义Bean时优先生效。 */
  @Bean
  @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(
      PublishApprovalService.class)
  public PublishApprovalService publishApprovalService(
      ValidationServerProperties p,
      @Qualifier("platformDatabase") meepio.reconcile.store.Database db) {
    ValidationServerProperties.ApprovalMode mode = p.getApproval().getMode();
    if (mode == ValidationServerProperties.ApprovalMode.BUILTIN)
      return new meepio.reconcile.server.approval.BuiltinPublishApprovalService(db);
    if (mode == ValidationServerProperties.ApprovalMode.DIRECT)
      return new DirectPublishApprovalService();
    if (mode == ValidationServerProperties.ApprovalMode.EXTERNAL || p.getApproval().isRequired())
      return new RequiredPublishApprovalService();
    return new DirectPublishApprovalService();
  }

  /** 装配发布审批模式守卫；BUILTIN禁止混用外部实现，配置冲突时应用启动失败。 */
  @Bean
  public meepio.reconcile.server.approval.PublishApprovalModeGuard publishApprovalModeGuard(
      ValidationServerProperties p,
      org.springframework.context.ApplicationContext context) {
    return new meepio.reconcile.server.approval.PublishApprovalModeGuard(
        p, context.getBeansOfType(meepio.reconcile.server.approval.PublishApprovalService.class));
  }

  /** 为平台 HTTP 路由安装统一认证过滤器，并按角色执行默认最小权限策略。 */
  @Bean
  public FilterRegistrationBean<BearerAuthenticationFilter> platformAuthentication(
      ValidationServerProperties p,
      org.springframework.context.ApplicationContext context) {
    FilterRegistrationBean<BearerAuthenticationFilter> bean = new FilterRegistrationBean<>();
    // 两套工作台共用身份校验，仅将各自精确静态清单合并公开。
    java.util.Set<String> publicAssets =
        new java.util.LinkedHashSet<>(ConsoleController.PUBLIC_ASSETS);
    publicAssets.addAll(VueConsoleController.PUBLIC_ASSETS);
    publicAssets.addAll(meepio.reconcile.server.controller.ContractController.PUBLIC_ASSETS);
    java.util.Map<String, String> tokens = new java.util.LinkedHashMap<>();
    java.util.Map<String, BearerAuthenticationFilter.Role> roles =
        new java.util.LinkedHashMap<>();
    // 兼容旧tokens：admin显式归管理员，其余主体按业务应用处理。
    p.getTokens()
        .forEach(
            (principal, token) ->
                registerIdentity(
                    tokens,
                    roles,
                    principal,
                    token,
                    "admin".equals(principal)
                        ? BearerAuthenticationFilter.Role.ADMIN
                        : BearerAuthenticationFilter.Role.APPLICATION));
    p.getAuthentication()
        .getAdminTokens()
        .forEach(
            (principal, token) ->
                registerIdentity(tokens, roles, principal, token, BearerAuthenticationFilter.Role.ADMIN));
    p.getAuthentication()
        .getApplicationTokens()
        .forEach(
            (principal, token) ->
                registerIdentity(
                    tokens, roles, principal, token, BearerAuthenticationFilter.Role.APPLICATION));
    p.getAuthentication()
        .getTenantAdminTokens()
        .forEach(
            (principal, token) ->
                registerIdentity(
                    tokens,
                    roles,
                    principal,
                    token,
                    BearerAuthenticationFilter.Role.TENANT_ADMIN));
    p.getAuthentication()
        .getOperatorTokens()
        .forEach(
            (principal, token) ->
                registerIdentity(
                    tokens, roles, principal, token, BearerAuthenticationFilter.Role.OPERATOR));
    p.getAuthentication()
        .getViewerTokens()
        .forEach(
            (principal, token) ->
                registerIdentity(
                    tokens, roles, principal, token, BearerAuthenticationFilter.Role.VIEWER));
    meepio.reconcile.web.security.AuthenticationProvider provider;
    ValidationServerProperties.Authentication.Mode mode = p.getAuthentication().getMode();
    if (mode == ValidationServerProperties.Authentication.Mode.STATIC_TOKEN) {
      provider = new meepio.reconcile.web.security.StaticTokenAuthenticationProvider(tokens, roles);
    } else if (mode == ValidationServerProperties.Authentication.Mode.TRUSTED_HEADER) {
      ValidationServerProperties.Authentication.TrustedHeader h =
          p.getAuthentication().getTrustedHeader();
      provider =
          new meepio.reconcile.web.security.TrustedHeaderAuthenticationProvider(
              h.getUserHeader(),
              h.getRoleHeader(),
              h.getTimestampHeader(),
              h.getSignatureHeader(),
              h.getSecret(),
              h.getMaxSkewMs());
    } else {
      java.util.Map<String, meepio.reconcile.web.security.AuthenticationProvider> custom =
          context.getBeansOfType(meepio.reconcile.web.security.AuthenticationProvider.class);
      if (custom.size() != 1)
        throw new IllegalStateException(
            "CUSTOM authentication requires exactly one AuthenticationProvider bean");
      provider = custom.values().iterator().next();
    }
    meepio.reconcile.web.security.AuthorizationProvider authorizationProvider = null;
    java.util.Map<String, meepio.reconcile.web.security.AuthorizationProvider> authorizationProviders =
        context.getBeansOfType(meepio.reconcile.web.security.AuthorizationProvider.class);
    if (p.getAuthorization().getMode()
        == ValidationServerProperties.Authorization.Mode.EXTERNAL) {
      if (authorizationProviders.size() != 1)
        throw new IllegalStateException(
            "EXTERNAL authorization requires exactly one AuthorizationProvider bean");
      authorizationProvider = authorizationProviders.values().iterator().next();
    } else if (!authorizationProviders.isEmpty()) {
      throw new IllegalStateException(
          "AuthorizationProvider bean requires validation.server.authorization.mode=EXTERNAL");
    }
    bean.setFilter(
        new BearerAuthenticationFilter(
            provider,
            authorizationProvider,
            publicAssets,
            meepio.reconcile.web.security.HttpAccessPolicy.defaultPolicy()));
    bean.addUrlPatterns("/*");
    bean.setOrder(-100);
    return bean;
  }

  /** 合并主体令牌并拒绝同一主体获得冲突角色；令牌值唯一性由过滤器最终校验。 */
  private static void registerIdentity(
      java.util.Map<String, String> tokens,
      java.util.Map<String, BearerAuthenticationFilter.Role> roles,
      String principal,
      String token,
      BearerAuthenticationFilter.Role role) {
    BearerAuthenticationFilter.Role old = roles.put(principal, role);
    if (old != null && old != role)
      throw new IllegalStateException("Principal cannot be both admin and application: " + principal);
    tokens.put(principal, token);
  }

  /** 防止只打开协议开关却遗漏适配依赖，启动时明确反馈装配错误。 */
  @Bean
  public org.springframework.beans.factory.SmartInitializingSingleton requiredIngressModules(
      org.springframework.core.env.Environment environment,
      org.springframework.context.ApplicationContext context) {
    return () -> {
      for (String protocol :
          java.util.Arrays.asList("dubbo", "grpc", "thrift", "sofa", "brpc", "tars")) {
        if (environment.getProperty(
                "validation.server.ingress." + protocol + ".enabled", Boolean.class, false)
            && !context.containsBean(protocol + "EvidenceServer")) {
          throw new IllegalStateException(
              "Enabled ingress requires server adapter module: " + protocol);
        }
      }
    };
  }
}

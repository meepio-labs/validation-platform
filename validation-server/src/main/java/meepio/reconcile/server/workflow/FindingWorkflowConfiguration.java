package meepio.reconcile.server.workflow;

import meepio.reconcile.server.config.ValidationServerProperties;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.server.notification.NotificationRegistry;
import meepio.reconcile.server.notification.NotificationService;
import meepio.reconcile.server.schedule.WorkRetryPolicy;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.server.tenant.TenantProperties;
import meepio.reconcile.server.tenant.TenantResources;
import meepio.reconcile.store.Database;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.*;

/** 异常处理闭环装配；单租户复用平台服务，多租户为每个物理库创建专属服务和线程。 */
@Configuration(proxyBeanMethods = false)
public class FindingWorkflowConfiguration {
  /** 创建催办运行时；即使功能关闭也注册生命周期对象，便于部署配置切换后重启生效。 */
  @Bean(destroyMethod = "close")
  public Runtime findingWorkflowRuntime(
      @Qualifier("platformDatabase") Database db,
      ValidationService defaultService,
      ValidationServerProperties server,
      NotificationRegistry registry,
      PlatformMetrics metrics,
      org.springframework.context.ApplicationContext context) {
    ValidationServerProperties.FindingWorkflow policy =
        server.getFindingWorkflow().validated();
    List<Job> jobs = new ArrayList<>();
    if (context
        .getEnvironment()
        .getProperty("validation.server.tenancy.enabled", Boolean.class, false)) {
      TenantResources resources = context.getBean(TenantResources.class);
      TenantProperties tenants = context.getBean(TenantProperties.class);
      tenants
          .getTenants()
          .forEach(
              (tenant, definition) ->
                  jobs.add(
                      new Job(
                          tenant,
                          resources.database(tenant),
                          registry,
                          server,
                          metrics)));
    } else {
      jobs.add(new Job("default", db, defaultService, server.getWorkRetry().toPolicy(), metrics));
    }
    return new Runtime(jobs, policy);
  }

  /** 容器持有的催办线程集合；全部单例初始化完成后统一启动。 */
  public static final class Runtime
      implements AutoCloseable, org.springframework.beans.factory.SmartInitializingSingleton {
    /** 每个物理库一个催办任务。 */
    private final List<Job> jobs;
    /** 已校验的催办策略。 */
    private final ValidationServerProperties.FindingWorkflow policy;

    /** 保存固定任务和策略。 */
    private Runtime(
        List<Job> jobs, ValidationServerProperties.FindingWorkflow policy) {
      this.jobs = jobs;
      this.policy = policy;
    }

    /** 按配置启动全部线程；关闭开关时保持空转。 */
    @Override
    public void afterSingletonsInstantiated() {
      if (!policy.getEnabled()) return;
      jobs.forEach(
          job ->
              job.worker.start(
                  policy.getPollMs(), policy.getBatchSize(), policy.getLeaseMs()));
    }

    /** 停止全部催办线程。 */
    @Override
    public void close() {
      jobs.forEach(job -> job.worker.close());
    }
  }

  /** 单个租户的专属服务与执行器。 */
  private static final class Job {
    /** 租户标识。 */
    private final String tenant;
    /** 固定物理库。 */
    private final Database db;
    /** 使用固定库的服务。 */
    private final ValidationService service;
    /** 独立执行线程。 */
    private final FindingReminderWorker worker;

    /** 单租户直接复用容器服务；多租户则创建固定库服务。 */
    private Job(
        String tenant,
        Database db,
        ValidationService service,
        WorkRetryPolicy retry,
        PlatformMetrics metrics) {
      this.tenant = tenant;
      this.db = db;
      this.service = service;
      this.worker =
          new FindingReminderWorker(
              tenant, db, service, retry, System::currentTimeMillis, metrics);
    }

    /** 多租户构造：为固定库创建服务并注入通知、指标和催办策略。 */
    private Job(
        String tenant,
        Database db,
        NotificationRegistry registry,
        ValidationServerProperties server,
        PlatformMetrics metrics) {
      this(
          tenant,
          db,
          new ValidationService(db, System::currentTimeMillis),
          server.getWorkRetry().toPolicy(),
          metrics);
      this.service.setOperationalMetrics(metrics);
      this.service.setNotifications(
          new NotificationService(db, registry, System::currentTimeMillis));
      ValidationServerProperties.FindingWorkflow workflow =
          server.getFindingWorkflow().validated();
      this.service.configureFindingWorkflow(
          workflow.getReminderIntervalMs(), workflow.getMaxReminders());
    }
  }
}

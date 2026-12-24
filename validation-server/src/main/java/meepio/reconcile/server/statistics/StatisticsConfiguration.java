package meepio.reconcile.server.statistics;

import meepio.reconcile.server.tenant.*;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.store.Database;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

/** 小时级统计聚合装配；单租户使用平台库，多租户按固定物理库分别调度。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StatisticsProperties.class)
public class StatisticsConfiguration {
  /** 注册查询和聚合共用的服务；多租户下使用路由数据库。 */
  @Bean
  @ConditionalOnMissingBean(StatisticsService.class)
  public StatisticsService statisticsService(
      @Qualifier("platformDatabase") Database db, StatisticsProperties p) {
    return new StatisticsService(db, p);
  }

  /** 创建按租户隔离的后台运行时；容器关闭时停止全部线程。 */
  @Bean(destroyMethod = "close")
  public Runtime statisticsRuntime(
      @Qualifier("platformDatabase") Database db,
      StatisticsProperties p,
      PlatformMetrics metrics,
      org.springframework.context.ApplicationContext context) {
    p.validate();
    List<Runtime.Job> jobs = new ArrayList<>();
    if (context
        .getEnvironment()
        .getProperty("validation.server.tenancy.enabled", Boolean.class, false)) {
      TenantResources resources = context.getBean(TenantResources.class);
      context
          .getBean(TenantProperties.class)
          .getTenants()
          .forEach(
              (id, ignored) -> jobs.add(new Runtime.Job(id, resources.database(id), p, metrics)));
    } else jobs.add(new Runtime.Job(null, db, p, metrics));
    return new Runtime(jobs, p, metrics);
  }

  /** 固定线程、固定间隔的统计运行时；单轮异常只记录日志，下一轮继续。 */
  public static final class Runtime
      implements AutoCloseable, org.springframework.beans.factory.SmartInitializingSingleton {
    /** 后台异常日志，不输出业务数据。 */
    private static final org.slf4j.Logger LOG =
        org.slf4j.LoggerFactory.getLogger(Runtime.class);
    /** 每个物理库一个任务。 */
    private final List<Job> jobs;
    /** 部署配置。 */
    private final StatisticsProperties properties;
    /** 统计任务指标；用于启动期注册固定租户Gauge。 */
    private final PlatformMetrics metrics;
    /** 每个任务独立线程，避免一个租户慢查询阻塞其他租户。 */
    private final List<ScheduledExecutorService> pools = new ArrayList<>();

    /** 保存固定任务列表。 */
    private Runtime(
        List<Job> jobs, StatisticsProperties properties, PlatformMetrics metrics) {
      this.jobs = jobs;
      this.properties = properties;
      this.metrics = metrics;
    }

    /** 全部单例初始化完成后启动；关闭时中断等待中的线程。 */
    @Override
    public void afterSingletonsInstantiated() {
      if (!properties.getEnabled()) return;
      for (Job job : jobs) {
        metrics.registerStatisticsTenant(
            job.name(), () -> job.service.aggregationLagSeconds(System.currentTimeMillis()));
        ScheduledExecutorService pool =
            Executors.newSingleThreadScheduledExecutor(
                r -> {
                  Thread thread = new Thread(r, "reconcile-statistics-" + job.name());
                  thread.setDaemon(true);
                  return thread;
                });
        pools.add(pool);
        pool.scheduleWithFixedDelay(
            () -> {
              try {
                job.service.runOnce(System.currentTimeMillis());
              } catch (RuntimeException e) {
                LOG.warn("statistics aggregation failed tenant={}", job.tenant, e);
              }
            },
            properties.getPollMs(),
            properties.getPollMs(),
            TimeUnit.MILLISECONDS);
      }
    }

    /** 停止调度并释放线程。 */
    @Override
    public void close() {
      pools.forEach(ScheduledExecutorService::shutdownNow);
      pools.clear();
      long now = System.currentTimeMillis();
      jobs.forEach(job -> job.service.releaseLease(now));
    }

    /** 单个物理库的统计任务。 */
    private static final class Job {
      /** 租户标识；单租户为空。 */
      private final String tenant;
      /** 固定数据库上的聚合服务。 */
      private final StatisticsService service;

      /** 创建固定库任务，并把部署配置传递到聚合服务。 */
      private Job(
          String tenant,
          Database db,
          StatisticsProperties properties,
          PlatformMetrics metrics) {
        this.tenant = tenant;
        this.service = new StatisticsService(db, properties, metrics);
      }

      /** 生成线程名后缀。 */
      private String name() {
        return tenant == null ? "default" : tenant;
      }
    }
  }
}

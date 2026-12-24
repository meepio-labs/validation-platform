package meepio.reconcile.server.workflow;

import meepio.reconcile.api.security.TenantContext;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.server.monitoring.PlatformMetrics.WorkEvent;
import meepio.reconcile.server.schedule.WorkRetryPolicy;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.queue.DurableQueue;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

/** 每个租户一个独立催办线程；只处理持久队列引用，不扫描异常主表。 */
public final class FindingReminderWorker implements AutoCloseable {
  /** 当前资源所属租户；单租户使用default。 */
  private final String tenant;
  /** 催办工作所在固定数据库，禁止从工作内容选择业务库。 */
  private final Database db;
  /** 使用同一数据库的服务实例，保证状态更新和通知登记使用一个事务。 */
  private final ValidationService service;
  /** 催办失败的有限重试策略。 */
  private final WorkRetryPolicy retry;
  /** 可测试毫秒时钟。 */
  private final LongSupplier clock;
  /** 共享运行指标，不创建动态标签。 */
  private final PlatformMetrics metrics;
  /** 单线程串行处理，避免催办占满平台数据库连接。 */
  private final ScheduledExecutorService executor;

  /** 创建固定租户的催办执行器；线程由start方法按配置启动。 */
  public FindingReminderWorker(
      String tenant,
      Database db,
      ValidationService service,
      WorkRetryPolicy retry,
      LongSupplier clock,
      PlatformMetrics metrics) {
    this.tenant = tenant;
    this.db = db;
    this.service = service;
    this.retry = retry;
    this.clock = clock;
    this.metrics = metrics;
    this.executor =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "finding-reminder-" + tenant);
              thread.setDaemon(true);
              return thread;
            });
  }

  /** 启动固定延迟轮询；批量、租约和间隔均使用部署配置，关闭配置时线程不会启动。 */
  public void start(long pollMs, int batchSize, long leaseMs) {
    executor.scheduleWithFixedDelay(
        () -> {
          try {
            tick(batchSize, leaseMs);
          } catch (RuntimeException e) {
            metrics.work(WorkEvent.SCHEDULER_ERROR);
          }
        },
        pollMs,
        pollMs,
        TimeUnit.MILLISECONDS);
  }

  /** 单轮有界领取催办任务；异常只影响当前任务，不阻塞同轮其他任务。 */
  public void tick(int batchSize, long leaseMs) {
    try (TenantContext ignored = TenantContext.open(tenant)) {
      DurableQueue queue = new DurableQueue(db);
      List<DurableQueue.Item> items =
          queue.claim(ValidationService.FINDING_REMINDER, clock.getAsLong(), batchSize, leaseMs);
      for (DurableQueue.Item item : items) process(queue, item);
    }
  }

  /** 处理单个任务；服务事务成功后确认队列，失败则按策略重试或进入死信。 */
  private void process(DurableQueue queue, DurableQueue.Item item) {
    try (TenantContext ignored = TenantContext.open(tenant)) {
      boolean reminded = service.processFindingReminder(item, clock.getAsLong());
      metrics.work(reminded ? WorkEvent.REMINDER_OK : WorkEvent.REMINDER_SKIPPED);
    } catch (RuntimeException e) {
      boolean dead = retry.exhausted(item.attempts, false);
      try {
        queue.retry(
            item,
            retry.nextAt(clock.getAsLong(), item.attempts),
            e.getClass().getSimpleName(),
            dead);
        metrics.work(dead ? WorkEvent.REMINDER_DEAD : WorkEvent.REMINDER_RETRY);
      } catch (RuntimeException retryFailure) {
        // 租约丢失说明其他实例已接手；本轮不重复计数，等待新持有者提交结果。
      }
    }
  }

  /** 停止领取新任务，给当前事务留出退出时间。 */
  @Override
  public void close() {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }
}

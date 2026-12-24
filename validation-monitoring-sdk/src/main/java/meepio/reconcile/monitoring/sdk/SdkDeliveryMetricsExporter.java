package meepio.reconcile.monitoring.sdk;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import meepio.reconcile.sdk.capture.DeliveryMetrics;

/**
 * 采集 SDK 的投递与文件缓冲观测指标。
 *
 * <p>指标值直接读取 SDK 进程内的 AtomicLong 快照；绑定过程不创建线程，不访问业务数据库，也不读取业务
 * payload。计数器标签来自固定目录，避免按场景或业务键生成高基数标签。
 */
public final class SdkDeliveryMetricsExporter implements MeterBinder {
  /** SDK 原始计数快照，生命周期由采集器拥有。 */
  private final DeliveryMetrics metrics;
  /** 已绑定的注册表，防止 Spring 生命周期重复注册同名指标。 */
  private final Set<MeterRegistry> bound =
      Collections.newSetFromMap(new ConcurrentHashMap<MeterRegistry, Boolean>());

  /** 绑定指定的 SDK 指标对象；对象必须与实际采集链路共享。 */
  public SdkDeliveryMetricsExporter(DeliveryMetrics metrics) {
    this.metrics = java.util.Objects.requireNonNull(metrics, "metrics");
  }

  /** 声明投递阶段固定计数项；outcome 是低基数协议标签，不来自请求参数。 */
  private Map<String, AtomicLong> deliveryCounters() {
    Map<String, AtomicLong> values = new LinkedHashMap<>();
    values.put("queued", metrics.queued);
    values.put("delivered", metrics.delivered);
    values.put("failed", metrics.failed);
    values.put("fallback", metrics.fallback);
    values.put("capture_failed", metrics.captureFailed);
    values.put("dropped", metrics.dropped);
    values.put("caller_runs", metrics.callerRuns);
    values.put("synchronous", metrics.synchronous);
    values.put("timed_out", metrics.timedOut);
    values.put("transport_rejected", metrics.transportRejected);
    values.put("closed_rejected", metrics.closedRejected);
    values.put("snapshot_rejected", metrics.snapshotRejected);
    values.put("sampled_out", metrics.sampledOut);
    return values;
  }

  /** 声明文件缓冲的累计事件项；同一次事件可能出现在多个阶段，不能互相扣减求总数。 */
  private Map<String, AtomicLong> fileCounters() {
    Map<String, AtomicLong> values = new LinkedHashMap<>();
    values.put("persisted", metrics.filePersisted);
    values.put("recovered", metrics.fileRecovered);
    values.put("acknowledged", metrics.fileAcknowledged);
    values.put("retries", metrics.fileRetries);
    values.put("rejected", metrics.fileRejected);
    values.put("direct_queued", metrics.fileDirectQueued);
    values.put("io_errors", metrics.fileIoErrors);
    return values;
  }

  /** 声明文件缓冲的当前状态项；这些值可能随文件删除下降，只能使用 Gauge。 */
  private Map<String, AtomicLong> fileGauges() {
    Map<String, AtomicLong> values = new LinkedHashMap<>();
    values.put("pending", metrics.filePending);
    values.put("quarantined", metrics.fileQuarantined);
    values.put("buffered_bytes", metrics.fileBufferedBytes);
    values.put("retained_files", metrics.fileRetainedFiles);
    return values;
  }

  /** 将 SDK 快照注册到指定注册表；同一个注册表只绑定一次。 */
  @Override
  public void bindTo(MeterRegistry registry) {
    java.util.Objects.requireNonNull(registry, "registry");
    if (!bound.add(registry)) return;
    for (Map.Entry<String, AtomicLong> entry : deliveryCounters().entrySet())
      FunctionCounter.builder("reconcile.sdk.delivery", entry.getValue(), AtomicLong::get)
          .description("Reconcile SDK delivery events by outcome")
          .tag("outcome", entry.getKey())
          .register(registry);
    for (Map.Entry<String, AtomicLong> entry : fileCounters().entrySet())
      FunctionCounter.builder("reconcile.sdk.file", entry.getValue(), AtomicLong::get)
          .description("Reconcile SDK file buffer events by outcome")
          .tag("outcome", entry.getKey())
          .register(registry);
    for (Map.Entry<String, AtomicLong> entry : fileGauges().entrySet())
      Gauge.builder("reconcile.sdk.file.current", entry.getValue(), AtomicLong::get)
          .description("Reconcile SDK file buffer current state")
          .tag("state", entry.getKey())
          .register(registry);
  }
}

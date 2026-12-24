package meepio.reconcile.monitoring.rocketmq;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * RocketMQ 消费位点差低频采集器。
 *
 * <p>后台线程按固定间隔读取 Provider 快照并更新内存 Gauge；Prometheus 抓取只读内存，不访问 NameServer 或
 *Broker。采集失败时保留最后一次成功值并标记 stale，避免监控故障影响业务消费。
 */
public final class RocketMqBacklogMonitor implements AutoCloseable {
  /** 指标注册表；为空表示监控关闭，不会创建线程或网络客户端。 */
  private final MeterRegistry registry;
  /** 启动期固定的通道状态目录；key 为 tenant + channel。 */
  private final Map<String, ChannelState> states = new LinkedHashMap<String, ChannelState>();
  /** 位点差来源，生命周期由本监控器管理。 */
  private final RocketMqBacklogProvider provider;
  /** 采集间隔，毫秒。 */
  private final long intervalMs;
  /** 测试可注入的毫秒时钟。 */
  private final LongSupplier clock;
  /** 后台采集线程，只在 start 后创建。 */
  private ScheduledExecutorService scheduler;
  /** 保证 start/close 生命周期只执行一次。 */
  private final AtomicBoolean started = new AtomicBoolean();
  /** 关闭后禁止继续刷新或重新启动。 */
  private final AtomicBoolean closed = new AtomicBoolean();

  /** 创建并注册固定通道指标；不启动线程，便于测试和装配顺序控制。 */
  public RocketMqBacklogMonitor(
      MeterRegistry registry,
      List<RocketMqConsumerChannel> channels,
      RocketMqBacklogProvider provider,
      long intervalMs,
      LongSupplier clock) {
    if (intervalMs < 1000 || intervalMs > 300000)
      throw new IllegalArgumentException("RocketMQ monitor interval must be 1-300 seconds");
    this.registry = registry;
    this.provider = provider;
    this.intervalMs = intervalMs;
    this.clock = clock;
    if (registry == null) {
      if (channels != null && !channels.isEmpty())
        throw new IllegalArgumentException("RocketMQ channels require metrics registry");
      return;
    }
    if (channels == null || channels.isEmpty() || provider == null)
      throw new IllegalArgumentException("RocketMQ channels and provider required");
    for (RocketMqConsumerChannel channel : channels) {
      channel.validate();
      if (states.put(channel.metricKey(), new ChannelState(channel)) != null)
        throw new IllegalArgumentException("Duplicate RocketMQ channel metrics");
    }
    bind();
  }

  /** 创建关闭监控时的空对象；不注册指标、不创建线程、不访问网络。 */
  public static RocketMqBacklogMonitor disabled() {
    return new RocketMqBacklogMonitor(null, Collections.<RocketMqConsumerChannel>emptyList(), null,
        30000, System::currentTimeMillis);
  }

  /** 创建并启动监控；registry 为空时返回空对象，调用方无需额外判断。 */
  public static RocketMqBacklogMonitor start(
      MeterRegistry registry,
      List<RocketMqConsumerChannel> channels,
      RocketMqBacklogProvider provider,
      long intervalMs,
      LongSupplier clock) {
    if (registry == null) return disabled();
    RocketMqBacklogMonitor monitor =
        new RocketMqBacklogMonitor(registry, channels, provider, intervalMs, clock);
    monitor.start();
    return monitor;
  }

  /** 启动单个守护采集线程；异常由 refresh 内部吞掉，调度任务不能因网络故障退出。 */
  public void start() {
    if (registry == null || !started.compareAndSet(false, true)) return;
    if (closed.get()) throw new IllegalStateException("RocketMQ monitor closed");
    ThreadFactory factory =
        new ThreadFactory() {
          @Override
          public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "reconcile-rocketmq-backlog");
            thread.setDaemon(true);
            return thread;
          }
        };
    scheduler = Executors.newSingleThreadScheduledExecutor(factory);
    scheduler.scheduleWithFixedDelay(
        new Runnable() {
          @Override
          public void run() {
            refresh();
          }
        },
        0,
        intervalMs,
        TimeUnit.MILLISECONDS);
  }

  /** 手动刷新一轮；测试和生产后台线程共用此入口。 */
  public void refresh() {
    if (registry == null || closed.get()) return;
    long now = clock.getAsLong();
    for (ChannelState state : states.values()) {
      try {
        RocketMqBacklogSnapshot snapshot = provider.snapshot(state.channel);
        state.backlog.set(snapshot.backlog());
        state.inflight.set(snapshot.inflight());
        state.stale.set(0);
        state.lastSuccessAt.set(now);
        state.lastSuccessAgeMs.set(0);
      } catch (Exception failure) {
        state.errors.incrementAndGet();
        state.stale.set(1);
        long last = state.lastSuccessAt.get();
        state.lastSuccessAgeMs.set(last <= 0 ? 0 : Math.max(0, now - last));
      }
    }
  }

  /** 停止采集线程并释放 Provider；业务消费器不归本对象管理。 */
  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) return;
    if (scheduler != null) scheduler.shutdownNow();
    if (provider != null) provider.close();
  }

  /** 注册固定标签 Gauge；标签全部来自启动期通道配置。 */
  private void bind() {
    for (ChannelState state : states.values()) {
      RocketMqConsumerChannel channel = state.channel;
      Gauge.builder("reconcile.rocketmq.consumer.backlog", state.backlog, AtomicLong::get)
          .description("RocketMQ consumer broker offset minus committed offset")
          .tags("tenant", channel.tenant(), "channel", channel.channel(), "topic", channel.topic(),
              "group", channel.group())
          .register(registry);
      Gauge.builder("reconcile.rocketmq.consumer.inflight", state.inflight, AtomicLong::get)
          .description("RocketMQ consumer pulled offset minus committed offset")
          .tags("tenant", channel.tenant(), "channel", channel.channel(), "topic", channel.topic(),
              "group", channel.group())
          .register(registry);
      Gauge.builder("reconcile.rocketmq.consumer.stale", state.stale, AtomicLong::get)
          .description("Whether RocketMQ backlog collection is stale")
          .tags("tenant", channel.tenant(), "channel", channel.channel(), "topic", channel.topic(),
              "group", channel.group())
          .register(registry);
      Gauge.builder(
              "reconcile.rocketmq.consumer.collection.errors", state.errors, AtomicLong::get)
          .description("RocketMQ backlog collection failures")
          .tags("tenant", channel.tenant(), "channel", channel.channel(), "topic", channel.topic(),
              "group", channel.group())
          .register(registry);
      Gauge.builder(
              "reconcile.rocketmq.consumer.last.success.age.seconds",
              state.lastSuccessAgeMs,
              value -> Math.max(0, value.get()) / 1000.0)
          .description("Seconds since RocketMQ backlog collection last succeeded")
          .tags("tenant", channel.tenant(), "channel", channel.channel(), "topic", channel.topic(),
              "group", channel.group())
          .register(registry);
    }
  }

  /** 单个固定通道的内存快照；采集失败时保留最后一次成功值并标记 stale。 */
  private static final class ChannelState {
    /** 启动期固定的通道配置。 */
    private final RocketMqConsumerChannel channel;
    /** 当前未提交消费位点差。 */
    private final AtomicLong backlog = new AtomicLong();
    /** 当前已拉取未提交位点差。 */
    private final AtomicLong inflight = new AtomicLong();
    /** 采集失败标记；1 表示 stale。 */
    private final AtomicLong stale = new AtomicLong(1);
    /** 累计采集失败次数。 */
    private final AtomicLong errors = new AtomicLong();
    /** 最近一次成功采集的毫秒时间。 */
    private final AtomicLong lastSuccessAt = new AtomicLong();
    /** 最近一次成功采集距今的毫秒数。 */
    private final AtomicLong lastSuccessAgeMs = new AtomicLong();

    /** 创建初始 stale 状态，等待第一轮成功采集。 */
    private ChannelState(RocketMqConsumerChannel channel) {
      this.channel = channel;
    }
  }
}

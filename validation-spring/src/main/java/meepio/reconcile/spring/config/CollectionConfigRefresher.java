package meepio.reconcile.spring.config;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import meepio.reconcile.api.support.Json;

/**
 * SDK 配置定时刷新器。
 *
 * <p>刷新失败时保留当前配置并继续按周期重试；配置校验失败或修改了需要重启的运行期参数时，
 * 同样不会清空线上配置。刷新器只负责采集配置，不加载规则计划，规则计算始终收敛在平台服务端。
 */
public final class CollectionConfigRefresher {
  /** 刷新器对外状态，便于接入方暴露到健康检查或运维接口。 */
  public static final class Status {
    /** STOPPED、REFRESHING、READY、ERROR 或 RESTART_REQUIRED。 */
    public final String state;
    /** 最近一次发起拉取的时间，Unix毫秒。 */
    public final long lastAttemptAt;
    /** 最近一次成功完成校验或保持不变的时间，Unix毫秒。 */
    public final long lastSuccessAt;
    /** 当前本地配置摘要。 */
    public final String currentDigest;
    /** 平台返回的最大场景版本；未成功拉取过为0。 */
    public final long serverRevision;
    /** 连续失败次数，成功后归零。 */
    public final int consecutiveFailures;
    /** 成功发生配置替换的次数；UNCHANGED不计入。 */
    public final long updateCount;
    /** 最近一次失败说明，不包含异常堆栈和网络敏感信息。 */
    public final String lastError;
    /** 创建不可变状态快照。 */
    Status(
        String state,
        long lastAttemptAt,
        long lastSuccessAt,
        String currentDigest,
        long serverRevision,
        int failures,
        long updates,
        String lastError) {
      this.state = state;
      this.lastAttemptAt = lastAttemptAt;
      this.lastSuccessAt = lastSuccessAt;
      this.currentDigest = currentDigest;
      this.serverRevision = serverRevision;
      this.consecutiveFailures = failures;
      this.updateCount = updates;
      this.lastError = lastError;
    }
  }

  /** 平台配置拉取通道。 */
  private final ConfigPullTransport transport;
  /** 本地配置热更新网关。 */
  private final CollectionRuntime runtime;
  /** 配置归属应用标识。 */
  private final String appId;
  /** 可选实际生产者标识；默认与应用一致。 */
  private final String producer;
  /** 固定场景过滤集合；为空表示由平台返回全部已发布场景。 */
  private final Set<String> sceneIds;
  /** 拉取间隔，范围1分钟到24小时。 */
  private final long intervalMs;
  /** 定时执行器；关闭时中断等待中的刷新，不再影响业务进程退出。 */
  private volatile ScheduledExecutorService scheduler;
  /** 防止网络慢或线程池异常导致同一次刷新重叠执行。 */
  private final AtomicBoolean refreshing = new AtomicBoolean(false);
  /** 刷新器是否已启动；stop后不允许重复使用，避免悬挂任务。 */
  private final AtomicBoolean running = new AtomicBoolean(false);
  /** 连续失败计数，成功后归零。 */
  private final AtomicLong failures = new AtomicLong();
  /** 实际发生配置替换的次数。 */
  private final AtomicLong updates = new AtomicLong();
  /** 最近一次成功拉取的平台场景版本。 */
  private volatile long serverRevision;
  /** 最近一次拉取说明。 */
  private volatile String lastError;
  /** 最近一次尝试时间。 */
  private volatile long lastAttemptAt;
  /** 最近一次成功时间。 */
  private volatile long lastSuccessAt;
  /** 当前状态；REFRESHING只在执行线程内短暂出现。 */
  private volatile String state = "STOPPED";

  /** 固定刷新参数并校验应用标识；场景列表允许为空表示拉取全部已发布配置。 */
  public CollectionConfigRefresher(
      ConfigPullTransport transport,
      CollectionRuntime runtime,
      String appId,
      String producer,
      List<String> sceneIds,
      long intervalMs) {
    if (transport == null || runtime == null) throw new IllegalArgumentException("Transport and runtime required");
    Json.id(appId);
    if (producer != null && !producer.isEmpty()) Json.id(producer);
    if (intervalMs < 60000L || intervalMs > 86400000L)
      throw new IllegalArgumentException("Refresh interval must be 60000..86400000ms");
    this.transport = transport;
    this.runtime = runtime;
    this.appId = appId;
    this.producer = producer == null || producer.isEmpty() ? appId : producer;
    Set<String> scenes = new LinkedHashSet<String>();
    if (sceneIds != null) {
      for (String scene : sceneIds) {
        Json.id(scene);
        scenes.add(scene);
      }
    }
    this.sceneIds = Collections.unmodifiableSet(scenes);
    this.intervalMs = intervalMs;
  }

  /** 启动单线程定时刷新；立即执行一次，之后按上次完成时间固定间隔调度。 */
  public synchronized void start() {
    if (!running.compareAndSet(false, true))
      throw new IllegalStateException("Config refresher already started");
    final ScheduledExecutorService service =
        Executors.newSingleThreadScheduledExecutor(
            new ThreadFactory() {
              /** 使用独立守护线程，配置刷新异常不得阻止业务进程退出。 */
              public Thread newThread(Runnable task) {
                Thread thread = new Thread(task, "reconcile-config-refresher");
                thread.setDaemon(true);
                return thread;
              }
            });
    scheduler = service;
    state = "READY";
    service.scheduleWithFixedDelay(
        new Runnable() {
          /** 每轮刷新内部已做异常隔离，防止调度线程被单次网络错误终止。 */
          public void run() {
            refreshNow();
          }
        },
        0,
        intervalMs,
        TimeUnit.MILLISECONDS);
  }

  /** 停止刷新器并中断等待中的拉取；当前配置保持不变。 */
  public synchronized void stop() {
    ScheduledExecutorService service = scheduler;
    if (!running.compareAndSet(true, false) || service == null) return;
    service.shutdownNow();
    try {
      if (!service.awaitTermination(5000, TimeUnit.MILLISECONDS))
        service.shutdownNow();
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      service.shutdownNow();
    }
    scheduler = null;
    state = "STOPPED";
  }

  /**
   * 同步执行一次配置拉取。
   *
   * <p>该方法可供启动检查、运维接口和定时任务复用；返回false表示本次没有生成新的可用配置，
   * 但不代表当前采集能力不可用。
   */
  public boolean refreshNow() {
    if (!refreshing.compareAndSet(false, true)) return false;
    state = "REFRESHING";
    lastAttemptAt = System.currentTimeMillis();
    try {
      ConfigPullRequest request = new ConfigPullRequest();
      request.appId = appId;
      request.producer = producer;
      request.sceneIds = new ArrayList<String>(sceneIds);
      request.currentDigest = runtime.digest();
      ConfigPullResponse response = transport.pull(request);
      if (response == null || response.reconcile == null || response.reconcile.isNull())
        throw new IllegalStateException("Platform returned empty config");
      CollectionOptions next =
          Json.read(Json.write(response.reconcile), CollectionOptions.class);
      String localDigest = Json.digest(next);
      if (response.configDigest == null || !response.configDigest.equals(localDigest))
        throw new IllegalStateException("Config digest mismatch");
      CollectionRuntime.ApplyResult result = runtime.apply(next);
      if (result == CollectionRuntime.ApplyResult.RESTART_REQUIRED) {
        lastError = "New config changes runtime-only options; restart required";
        state = "RESTART_REQUIRED";
        failures.incrementAndGet();
        return false;
      }
      serverRevision = response.revision;
      lastError = null;
      lastSuccessAt = System.currentTimeMillis();
      failures.set(0);
      state = "READY";
      if (result == CollectionRuntime.ApplyResult.APPLIED) updates.incrementAndGet();
      return true;
    } catch (IOException error) {
      return failed("Config pull transport failed");
    } catch (RuntimeException error) {
      return failed("Config pull rejected");
    } finally {
      refreshing.set(false);
    }
  }

  /** 返回不可变状态快照，调用方可直接序列化到健康检查接口。 */
  public Status status() {
    return new Status(
        state,
        lastAttemptAt,
        lastSuccessAt,
        runtime.digest(),
        serverRevision,
        (int) Math.min(failures.get(), Integer.MAX_VALUE),
        updates.get(),
        lastError);
  }

  /** 统一记录失败并保持旧配置；错误分类不暴露具体网络地址和异常堆栈。 */
  private boolean failed(String message) {
    lastError = message;
    state = "ERROR";
    failures.incrementAndGet();
    return false;
  }
}

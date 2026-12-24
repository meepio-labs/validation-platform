package meepio.reconcile.server.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.model.Models.Receipt;
import meepio.reconcile.monitoring.MonitoringBackends;
import meepio.reconcile.monitoring.spi.MonitoringBackend;
import meepio.reconcile.server.tenant.TenantRegistry;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** 平台进程运行指标。只操作内存计数器，抓取不查数据库、不发网络请求，不记录业务正文或业务键。 */
public final class PlatformMetrics implements AutoCloseable {
  /** 有限操作目录，禁止以场景、请求 URL 或用户输入动态创建标签。 */
  public enum Operation {
    /** 接收一侧证据。 */
    EVIDENCE,
    /** 登记应对账实例。 */
    OPEN_CASE,
    /** 接收规则报告。 */
    REPORT,
    /** 查询单个实例。 */
    QUERY_CASE,
    /** 查询单个异常。 */
    QUERY_FINDING,
    /** 保存人工处理结论。 */
    HANDLE_FINDING,
    /** 分页查询实例。 */
    RESULT_LIST,
    /** 加载完整排查详情。 */
    RESULT_DETAIL,
    /** 执行有界在线分析。 */
    RESULT_ANALYSIS,
    /** 执行一个平台校验任务，包含读取和报告提交。 */
    DISPATCH
  }
  /** 调用结果目录；SUCCESS 是本次调用成功，不表示业务结果一致。 */
  public enum Outcome {
    /** 正常完成，包括接受证据或查询成功。 */
    SUCCESS,
    /** 相同事件或相同报告重投。 */
    DUPLICATE,
    /** 重复标识携带冲突内容，或其他协议冲突。 */
    CONFLICT,
    /** 容量限制导致拒绝。 */
    BUSY,
    /** 权限、参数或不存在的资源等客户端错误。 */
    REJECTED,
    /** 平台执行或存储失败。 */
    ERROR
  }
  /** 后台投递尝试，不是去重后的业务数量。 */
  public enum WorkEvent {
    /** 数据库任务执行并登记完成。 */
    DISPATCH_OK,
    /** 任务失败后已登记重试。 */
    DISPATCH_RETRY,
    /** 任务失败后已登记死信。 */
    DISPATCH_DEAD,
    /** 到期检查完成。 */
    DEADLINE_OK,
    /** 到期检查已登记重试。 */
    DEADLINE_RETRY,
    /** 到期检查失败耗尽，登记为平台死信。 */
    DEADLINE_DEAD,
    /** 调度消息发送并登记完成。 */
    MQ_SEND_OK,
    /** 调度消息发送失败并登记重试。 */
    MQ_SEND_RETRY,
    /** 平台待发消息失败耗尽，尚未获得可靠完成记录。 */
    MQ_SEND_DEAD,
    /** 内部消息处理成功，包括幂等跳过。 */
    MQ_CONSUME_OK,
    /** 内部消息处理失败，交给 Broker 重投。 */
    MQ_CONSUME_RETRY,
    /** 业务通知获得渠道确认并提交本地完成记录。 */
    NOTIFICATION_OK,
    /** 业务通知失败已登记重试。 */
    NOTIFICATION_RETRY,
    /** 业务通知耗尽重试，需人工检查渠道并补投。 */
    NOTIFICATION_DEAD,
    /** 问题催办已生成通知或完成状态更新。 */
    REMINDER_OK,
    /** 问题已处理、取消指派或期限变化，催办任务幂等跳过。 */
    REMINDER_SKIPPED,
    /** 问题催办失败，已按队列策略登记重试。 */
    REMINDER_RETRY,
    /** 问题催办耗尽重试，需人工检查持久队列。 */
    REMINDER_DEAD,
    /** 后台轮询本身异常。 */
    SCHEDULER_ERROR,
    /** 归档校验及数据库清空已提交。 */
    ARCHIVE_OK,
    /** 快照变化或另一个实例已归档，本次不清空。 */
    ARCHIVE_SKIPPED,
    /** 写入、校验或提交失败，需查看平台错误日志。 */
    ARCHIVE_ERROR,
    /** 单实例超过归档容量预算，在线数据保留。 */
    ARCHIVE_OVERSIZE,
    /** 一次低频补偿检查完成，包含幂等跳过。 */
    COMPENSATION_CHECK,
    /** 补偿检查失败，下轮游标周期再访。 */
  COMPENSATION_ERROR,
  /** 一轮到期数据治理完成，包含没有可清理数据的空转。 */
  GOVERNANCE_OK,
  /** 到期数据治理失败，下一轮按索引重新领取，不跳过未提交数据。 */
  GOVERNANCE_ERROR,
  /** 一轮冷存储孤立段治理完成，包含没有可删除段的空转。 */
  ARCHIVE_SEGMENT_CLEAN_OK,
  /** 一个孤立冷存储段已通过引用核验并安全删除。 */
  ARCHIVE_SEGMENT_DELETED,
  /** 冷存储段列举、引用查询或删除失败，本轮停止并保留全部候选文件。 */
  ARCHIVE_SEGMENT_CLEAN_ERROR,
  /** 一轮冷数据实例到期删除完成，包含没有候选的空转。 */
  ARCHIVE_CASE_EXPIRE_OK,
  /** 一个已归档实例及其全部运行明细已通过锁内复核并安全删除。 */
  ARCHIVE_CASE_EXPIRED,
  /** 冷实例未到期、存在OPEN异常或仍有未完成工作通知，本轮跳过。 */
  ARCHIVE_CASE_EXPIRE_SKIPPED,
  /** 冷实例删除事务失败，全部子表和主行保持原子回滚。 */
  ARCHIVE_CASE_EXPIRE_ERROR
  }
  /** 兼容手工装配与关闭监控时的空实现，不创建注册表或线程。 */
  public static final PlatformMetrics DISABLED = new PlatformMetrics(false);
  /** 统计聚合任务的固定运行结果；用于区分正常空转、租约竞争和真实错误。 */
  public enum StatisticsEvent {
    /** 一轮聚合成功提交，包含没有脏数据的空转。 */
    RUN_OK,
    /** 其他实例持有统计租约，本实例本轮未执行。 */
    RUN_BUSY,
    /** 重算前或提交前租约丢失，本轮没有写入聚合表。 */
    RUN_LOST,
    /** 聚合任务抛出异常，需要结合平台日志定位数据库或配置问题。 */
    RUN_ERROR
  }

  /** 私有注册表，不与其他应用的全局注册表混用，也不注册用户提供的采集回调。 */
  private final MeterRegistry registry;
  /** 本组件拥有的适配器；为空表示禁用，销毁时统一关闭。 */
  private final MonitoringBackend backend;
  /** 与运行指标共用后端的对账业务指标。 */
  private final BusinessMetrics business;
  /** 读取业务埋点目录，不创建额外注册表。 */
  public BusinessMetrics business() {
    return business;
  }

  /** 暴露平台持有的 Micrometer 注册表；仅供平台内部监控扩展绑定指标。 */
  public MeterRegistry registry() {
    return registry;
  }

  /** 每种操作一组固定标签指标。 */
  private final Map<Operation, OperationMeters> operations = new EnumMap<>(Operation.class);
  /** 固定后台事件计数。 */
  private final Map<WorkEvent, Counter> work = new EnumMap<>(WorkEvent.class);
  /** 统计任务固定结果计数。 */
  private final Map<StatisticsEvent, Counter> statisticsEvents =
      new EnumMap<>(StatisticsEvent.class);
  /** 统计任务单轮耗时，不区分空转与重算，避免为每轮生成动态标签。 */
  private Timer statisticsTimer;
  /** 已知租户的聚合延迟Gauge；标签只允许统计运行时注册，不来自请求参数。 */
  private final Map<String, Gauge> statisticsLag = new java.util.concurrent.ConcurrentHashMap<>();
  /** 已提交的结果变更计数；同一实例可有多次变更，不等于当前状态数量。 */
  private final Map<String, Counter> results = new LinkedHashMap<>();
  /** 已配置租户的拒绝次数；只能在启动时注册标签，不能由请求内容创建。 */
  private final Map<String, Counter> tenantRejections =
      new java.util.concurrent.ConcurrentHashMap<>();
  /** 已配置租户按读写方向拆分的拒绝次数；兼容原总量指标并支持容量排查。 */
  private final Map<String, Map<TenantRegistry.Direction, Counter>> tenantLaneRejections =
      new java.util.concurrent.ConcurrentHashMap<>();
  /** 已配置场景的独立拒绝次数；key 使用 NUL 分隔，避免业务标识中出现自然分隔符冲突。 */
  private final Map<String, Counter> sceneRejections =
      new java.util.concurrent.ConcurrentHashMap<>();
  /** 当前负责逻辑桶内的待处理持久任务数；由后台线程低频刷新，抓取路径不查库。 */
  private final AtomicLong queuePending = new AtomicLong();
  /** 当前负责逻辑桶内的死信任务数；持续大于0需要人工补偿。 */
  private final AtomicLong queueDead = new AtomicLong();
  /** 当前负责逻辑桶内最老待处理任务超过可竞争时间的毫秒数；计划内延迟为0。 */
  private final AtomicLong queuePendingAgeMs = new AtomicLong();
  /** 当前负责逻辑桶内最老死信停留的毫秒数；死信数量为0时为0。 */
  private final AtomicLong queueDeadAgeMs = new AtomicLong();
  /** 已配置租户的独立队列快照；key来自部署配置，禁止请求内容创建新标签。 */
  private final Map<String, TenantQueueState> tenantQueues =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** 单个可信租户的持久队列内存快照，与全局单租户指标隔离。 */
  private static final class TenantQueueState {
    /** 该租户当前负责逻辑桶内的待处理任务数。 */
    private final AtomicLong pending = new AtomicLong();
    /** 该租户当前负责逻辑桶内的死信任务数。 */
    private final AtomicLong dead = new AtomicLong();
    /** 该租户最老待处理任务超过可竞争时间的毫秒数；计划内延迟为0。 */
    private final AtomicLong pendingAgeMs = new AtomicLong();
    /** 该租户最老死信停留的毫秒数；死信数量为0时为0。 */
    private final AtomicLong deadAgeMs = new AtomicLong();
  }

  /** 初始化有界指标目录；关闭时保留直接调用业务的行为。 */
  public PlatformMetrics(boolean enabled) {
    this(enabled ? MonitoringBackends.open(Collections.singletonList("PROMETHEUS")) : null);
  }

  /** 使用显式后端；所有权交给当前组件，支持单后端或组合后端，核心不依赖任何厂商类型。 */
  public PlatformMetrics(MonitoringBackend backend) {
    this.backend = backend;
    this.registry = backend == null ? null : backend.registry();
    this.business = new BusinessMetrics(registry);
    if (registry == null) return;
    Gauge.builder(
            "reconcile.platform.monitoring.heartbeat",
            this,
            ignored -> System.currentTimeMillis() / 1000.0)
        .description("Platform metric collection Unix timestamp in seconds")
        .register(registry);
    for (Operation operation : Operation.values())
      operations.put(operation, new OperationMeters(operation));
    for (WorkEvent event : WorkEvent.values())
      work.put(
          event,
          Counter.builder("reconcile.platform.work")
              .description("Background delivery attempts by outcome")
              .tag("event", event.name())
              .register(registry));
    for (StatisticsEvent event : StatisticsEvent.values())
      statisticsEvents.put(
          event,
          Counter.builder("reconcile.platform.statistics.runs")
              .description("Statistics aggregation rounds by outcome")
              .tag("outcome", event.name())
              .register(registry));
    statisticsTimer =
        Timer.builder("reconcile.platform.statistics.duration")
            .description("Statistics aggregation round duration")
            .serviceLevelObjectives(
                Duration.ofMillis(5),
                Duration.ofMillis(25),
                Duration.ofMillis(100),
                Duration.ofMillis(500),
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                Duration.ofSeconds(15),
                Duration.ofSeconds(30))
            .register(registry);
    for (String status :
        Arrays.asList(
            "WAIT", "MATCH", "PASS", "DIFF", "MISSING", "UNCOMPARABLE", "ERROR", "OBSERVED"))
      results.put(
          status,
          Counter.builder("reconcile.platform.result.changes")
              .description("Committed result transitions, not unique cases")
              .tag("status", status)
              .register(registry));
    Gauge.builder("reconcile.platform.queue", queuePending, AtomicLong::get)
        .description("Durable queue tasks in current assigned buckets")
        .tag("state", "PENDING")
        .register(registry);
    Gauge.builder("reconcile.platform.queue", queueDead, AtomicLong::get)
        .description("Durable queue tasks in current assigned buckets")
        .tag("state", "DEAD")
        .register(registry);
    Gauge.builder("reconcile.platform.queue.oldest.age.seconds", queuePendingAgeMs, ageMsSeconds())
        .description("Seconds since the oldest overdue pending durable work")
        .tag("state", "PENDING")
        .register(registry);
    Gauge.builder("reconcile.platform.queue.oldest.age.seconds", queueDeadAgeMs, ageMsSeconds())
        .description("Seconds since the oldest dead durable work became terminal")
        .tag("state", "DEAD")
        .register(registry);
  }

  /** 固定操作的并发数、耗时分桶和调用结果。 */
  private final class OperationMeters {
    /** 当前执行中的调用数，失败也会归还。 */
    private final AtomicInteger active = new AtomicInteger();
    /** 操作耗时，Prometheus 导出秒、SkyWalking 导出毫秒；仅使用固定 SLO 桶，不额外生成动态分位数。 */
    private final Timer timer;
    /** 每种调用结果的单调计数。 */
    private final Map<Outcome, Counter> outcomes = new EnumMap<>(Outcome.class);
    /** 启动时一次注册，无业务数据参与标签。 */
    private OperationMeters(Operation operation) {
      Gauge.builder("reconcile.platform.inflight", active, AtomicInteger::get)
          .description("Currently executing platform calls")
          .tag("operation", operation.name())
          .register(registry);
      timer =
          Timer.builder("reconcile.platform.operation.duration")
              .description("Platform operation duration including storage")
              .tag("operation", operation.name())
              .serviceLevelObjectives(
                  Duration.ofMillis(5),
                  Duration.ofMillis(25),
                  Duration.ofMillis(100),
                  Duration.ofMillis(500),
                  Duration.ofSeconds(1),
                  Duration.ofSeconds(5),
                  Duration.ofSeconds(15))
              .register(registry);
      for (Outcome outcome : Outcome.values())
        outcomes.put(
            outcome,
            Counter.builder("reconcile.platform.operations")
                .description("Completed platform calls by outcome")
                .tags("operation", operation.name(), "outcome", outcome.name())
                .register(registry));
    }
  }

  /** 执行业务并在返回后统计；保留原始返回值和异常，不改变幂等、事务或重试语义。 */
  public <T> T measure(Operation operation, Supplier<T> action) {
    if (registry == null) return action.get();
    OperationMeters meters = operations.get(operation);
    long start = System.nanoTime();
    meters.active.incrementAndGet();
    Outcome outcome = Outcome.ERROR;
    try {
      T value = action.get();
      outcome =
          value instanceof Receipt && "DUPLICATE".equals(((Receipt) value).status)
              ? Outcome.DUPLICATE
              : Outcome.SUCCESS;
      return value;
    } catch (ProtocolException failure) {
      outcome = classify(failure.status);
      throw failure;
    } finally {
      meters.active.decrementAndGet();
      final Outcome completed = outcome;
      recordSafely(
          () -> {
            meters.outcomes.get(completed).increment();
            meters.timer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
          });
    }
  }

  /** 允许后台执行器保留受检异常，避免为埋点改变异常类型。 */
  @FunctionalInterface
  public interface CheckedAction {
    /** 执行一次后台动作；失败由原调度器决定重试或死信。 */
    void run() throws Exception;
  }

  /** 记录后台动作耗时，原始受检异常直接传递给调用方。 */
  public void measureChecked(Operation operation, CheckedAction action) throws Exception {
    if (registry == null) {
      action.run();
      return;
    }
    OperationMeters meters = operations.get(operation);
    long start = System.nanoTime();
    meters.active.incrementAndGet();
    Outcome outcome = Outcome.ERROR;
    try {
      action.run();
      outcome = Outcome.SUCCESS;
    } catch (ProtocolException failure) {
      outcome = classify(failure.status);
      throw failure;
    } finally {
      meters.active.decrementAndGet();
      final Outcome completed = outcome;
      recordSafely(
          () -> {
            meters.outcomes.get(completed).increment();
            meters.timer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
          });
    }
  }

  /** 将状态码归入固定分类；异常消息不能作为标签。 */
  private Outcome classify(int status) {
    if (status == 409) return Outcome.CONFLICT;
    if (status == 429) return Outcome.BUSY;
    return status >= 500 ? Outcome.ERROR : Outcome.REJECTED;
  }

  /** 事务提交后记录结果变更；未知状态不产生新标签。 */
  public void resultCommitted(String status) {
    if (registry != null && results.containsKey(status))
      recordSafely(() -> results.get(status).increment());
  }

  /** 在投递结果已确定之后记录一次后台尝试；不把等待轮询计成业务工作量。 */
  public void work(WorkEvent event) {
    if (registry != null) recordSafely(() -> work.get(event).increment());
  }

  /** 后台低频刷新持久队列状态快照；调用方负责限制频率和数据库访问。 */
  public void queueStates(long pending, long dead) {
    queueStates(pending, dead, 0, 0, 0);
  }

  /** 后台低频刷新队列数量与最老积压年龄；未来重试或租约未到期时年龄按0处理。 */
  public void queueStates(
      long pending,
      long dead,
      long pendingOldestNextClaimAt,
      long deadOldestNextClaimAt,
      long now) {
    queuePending.set(Math.max(0, pending));
    queueDead.set(Math.max(0, dead));
    queuePendingAgeMs.set(
        pending > 0 ? overdueAgeMs(now, pendingOldestNextClaimAt) : 0);
    queueDeadAgeMs.set(dead > 0 ? overdueAgeMs(now, deadOldestNextClaimAt) : 0);
  }

  /** 后台低频刷新指定可信租户的队列快照；多租户实例必须使用此入口避免互相覆盖。 */
  public void queueStates(
      String tenant,
      long pending,
      long dead,
      long pendingOldestNextClaimAt,
      long deadOldestNextClaimAt,
      long now) {
    if (tenant == null || tenant.trim().isEmpty()) {
      queueStates(pending, dead, pendingOldestNextClaimAt, deadOldestNextClaimAt, now);
      return;
    }
    TenantQueueState state = tenantQueues.computeIfAbsent(tenant, this::createTenantQueueState);
    state.pending.set(Math.max(0, pending));
    state.dead.set(Math.max(0, dead));
    state.pendingAgeMs.set(
        pending > 0 ? overdueAgeMs(now, pendingOldestNextClaimAt) : 0);
    state.deadAgeMs.set(dead > 0 ? overdueAgeMs(now, deadOldestNextClaimAt) : 0);
  }

  /** 为部署配置的租户预注册队列指标；监控关闭时仅保留内存对象，不访问注册表。 */
  public void registerTenantQueue(String tenant) {
    if (tenant == null || tenant.trim().isEmpty() || tenant.length() > 128)
      throw new IllegalArgumentException("Trusted tenant id required for queue metrics");
    tenantQueues.computeIfAbsent(tenant, this::createTenantQueueState);
  }

  /** 注册固定租户标签的四个队列Gauge；失败抛出并阻止Worker继续启动。 */
  private TenantQueueState createTenantQueueState(String tenant) {
    TenantQueueState state = new TenantQueueState();
    if (registry == null) return state;
    Gauge.builder("reconcile.platform.queue", state.pending, AtomicLong::get)
        .description("Durable queue tasks in current tenant assigned buckets")
        .tags("tenant", tenant, "state", "PENDING")
        .register(registry);
    Gauge.builder("reconcile.platform.queue", state.dead, AtomicLong::get)
        .description("Durable queue tasks in current tenant assigned buckets")
        .tags("tenant", tenant, "state", "DEAD")
        .register(registry);
    Gauge.builder(
            "reconcile.platform.queue.oldest.age.seconds",
            state.pendingAgeMs,
            ageMsSeconds())
        .description("Seconds since tenant oldest overdue pending durable work")
        .tags("tenant", tenant, "state", "PENDING")
        .register(registry);
    Gauge.builder(
            "reconcile.platform.queue.oldest.age.seconds",
            state.deadAgeMs,
            ageMsSeconds())
        .description("Seconds since tenant oldest dead durable work became terminal")
        .tags("tenant", tenant, "state", "DEAD")
        .register(registry);
    return state;
  }

  /** 将毫秒时间戳快照转换为秒级Gauge取值函数；负数表示尚未到期，导出为0。 */
  private static java.util.function.ToDoubleFunction<AtomicLong> ageMsSeconds() {
    return value -> Math.max(0, value.get()) / 1000.0;
  }

  /** 计算当前时间相对最早可竞争时间的超期毫秒；未来时间为0。 */
  private static long overdueAgeMs(long now, long oldestNextClaimAt) {
    return oldestNextClaimAt <= 0 ? 0 : Math.max(0, now - oldestNextClaimAt);
  }

  /** 记录一轮统计聚合结果；计数只描述任务尝试，不代表业务对账结果。 */
  public void statistics(StatisticsEvent event) {
    if (registry != null) recordSafely(() -> statisticsEvents.get(event).increment());
  }

  /** 记录统计聚合单轮耗时；监控失败不影响聚合事务。 */
  public void statisticsDuration(long nanos) {
    if (registry != null && statisticsTimer != null)
      recordSafely(() -> statisticsTimer.record(Math.max(0, nanos), TimeUnit.NANOSECONDS));
  }

  /** 注册固定租户的聚合延迟Gauge；供运行时装配调用，租户值必须来自可信配置。 */
  public void registerStatisticsTenant(String tenant, Supplier<Number> lagSeconds) {
    if (registry == null) return;
    statisticsLag.computeIfAbsent(
        tenant,
        value ->
            Gauge.builder(
                    "reconcile.platform.statistics.lag.seconds",
                    lagSeconds,
                    ignored -> lagSeconds.get().doubleValue())
                .description(
                    "Seconds between current time and statistics completedThrough; -1 means no successful round")
                .tag("tenant", value)
                .register(registry));
  }

  /** 仅供可信租户配置初始化时调用；内存开销与已配置租户数成正比。 */
  public void registerTenant(String tenant) {
    if (registry != null) {
      tenantRejections.computeIfAbsent(
          tenant,
          value ->
              Counter.builder("reconcile.platform.tenant.rejections")
                  .description("Tenant quota rejections before business database access")
                  .tag("tenant", value)
                  .register(registry));
      tenantLaneRejections.computeIfAbsent(
          tenant,
          value -> {
            Map<TenantRegistry.Direction, Counter> lanes =
                new EnumMap<>(TenantRegistry.Direction.class);
            for (TenantRegistry.Direction direction : TenantRegistry.Direction.values()) {
              lanes.put(
                  direction,
                  Counter.builder("reconcile.platform.tenant.lane.rejections")
                      .description("Tenant quota rejections by traffic direction")
                      .tag("tenant", value)
                      .tag("direction", direction.name())
                      .register(registry));
            }
            return lanes;
          });
    }
  }

  /** 仅供可信租户配置初始化时调用；内存开销与显式配置的场景数成正比。 */
  public void registerScene(String tenant, String appId, String sceneId) {
    if (registry != null) {
      sceneRejections.computeIfAbsent(
          sceneMetricKey(tenant, appId, sceneId),
          ignored ->
              Counter.builder("reconcile.platform.scene.quota.rejections")
                  .description("Local scene quota rejections before database access")
                  .tags("tenant", tenant, "app", appId, "scene", sceneId)
                  .register(registry));
    }
  }

  /** 已知租户过载拒绝计数；伪造或未知租户不会增加指标基数。 */
  public void tenantRejected(String tenant) {
    Counter counter = tenantRejections.get(tenant);
    if (counter != null) recordSafely(counter::increment);
  }

  /** 已知租户指定方向过载拒绝计数；总量指标继续保留，旧看板不需要同时改造。 */
  public void tenantRejected(String tenant, TenantRegistry.Direction direction) {
    tenantRejected(tenant);
    Map<TenantRegistry.Direction, Counter> lanes = tenantLaneRejections.get(tenant);
    Counter counter = lanes == null ? null : lanes.get(direction);
    if (counter != null) recordSafely(counter::increment);
  }

  /** 已知场景过载拒绝计数；未配置场景不会创建动态标签。 */
  public void sceneRejected(String tenant, String appId, String sceneId) {
    Counter counter = sceneRejections.get(sceneMetricKey(tenant, appId, sceneId));
    if (counter != null) recordSafely(counter::increment);
  }

  /** 生成场景指标内部键；三个标识均已通过启动期格式校验。 */
  private static String sceneMetricKey(String tenant, String appId, String sceneId) {
    return tenant + '\u0000' + appId + '\u0000' + sceneId;
  }

  /** 运行指标失败不能覆盖业务异常，也不能把已提交数据伪装为提交失败。 */
  private void recordSafely(Runnable action) {
    try {
      action.run();
    } catch (RuntimeException ignored) {
      // 私有内存注册表无远程调用；监控失败时仍保持原业务执行结果。
    }
  }

  /** 导出当前进程内存指标；没有任何数据库依赖，关闭时返回空文本。 */
  public String scrape() {
    return backend == null ? "" : backend.scrape();
  }

  /** 只有部署选择 Prometheus 适配器时才开放抓取；SkyWalking 模式不需要抓取令牌。 */
  public boolean prometheusEnabled() {
    return backend != null && backend.supportsPrometheus();
  }

  /** 是否创建了运行指标注册表。 */
  public boolean enabled() {
    return registry != null;
  }

  /** 关闭本组件拥有的注册表；推送后端同时停止采集线程并执行有界关闭。 */
  @Override
  public void close() {
    if (backend != null) backend.close();
  }
}

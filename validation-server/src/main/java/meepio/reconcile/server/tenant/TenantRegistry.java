package meepio.reconcile.server.tenant;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.security.TenantContext;
import meepio.reconcile.api.support.Json;
import java.util.*;
import java.util.concurrent.Semaphore;

/** 从已认证主体解析租户及租户内部身份，入口限流在执行 SQL 前生效。 */
public final class TenantRegistry implements AutoCloseable {
  /** 入口流量方向；读写使用独立令牌桶和并发槽，避免查询洪峰挤占上报通道。 */
  public enum Direction {
    /** 数据上报、回报和管理变更等写路径。 */
    WRITE,
    /** 结果查询、详情分析、配置查看等读路径。 */
    READ
  }

  /** 与平台入口共享的运行指标；只接受启动时配置的租户标签。 */
  private final meepio.reconcile.server.monitoring.PlatformMetrics metrics;
  /** 外部认证主体的固定授权记录。 */
  private final Map<String, Grant> grants = new LinkedHashMap<>();
  /** 各租户定义的不可变快照。 */
  private final Map<String, TenantDefinition> definitions = new LinkedHashMap<>();
  /** 各租户本节点配额。 */
  private final Map<String, Quota> quotas = new LinkedHashMap<>();
  /** 可选的多实例全局配额协调器；null 表示只使用本节点配额。 */
  private final TenantGlobalQuota globalQuota;
  /** 可选的多实例全局并发协调器；null 表示不启用全局并发配额。 */
  private final TenantGlobalConcurrency globalConcurrency;
  /** 各租户显式配置的场景配额；key 由租户、应用和场景组成，不从请求动态扩容。 */
  private final Map<SceneKey, Lane> sceneLanes = new LinkedHashMap<>();
  /** 对外只读的身份授权。 */
  public static final class Grant {
    /** 数据所属租户。 */
    public final String tenantId;
    /** 租户内部身份，继续使用已有场景 side 授权逻辑。 */
    public final String principal;
    /** 仅注册表构造授权。 */
    private Grant(String tenant, String principal) {
      this.tenantId = tenant;
      this.principal = principal;
    }
  }
  /** 注册并检查租户配置，一名认证主体只能明确归属一个租户。 */
  public TenantRegistry(Map<String, TenantDefinition> source) {
    this(source, meepio.reconcile.server.monitoring.PlatformMetrics.DISABLED, null);
  }
  /** 使用平台共享指标记录本节点租户配额拒绝；配置仍独立校验。 */
  public TenantRegistry(
      Map<String, TenantDefinition> source,
      meepio.reconcile.server.monitoring.PlatformMetrics metrics) {
    this(source, metrics, null);
  }

  /**
   * 使用平台共享指标和可选全局配额创建注册表。
   *
   * <p>全局配额在本地租户配额通过后执行。它失败时按容量不可用处理并释放本地并发槽位，不能放大本
   * 节点预算绕过集群限制。
   */
  public TenantRegistry(
      Map<String, TenantDefinition> source,
      meepio.reconcile.server.monitoring.PlatformMetrics metrics,
      TenantGlobalQuota globalQuota) {
    this(source, metrics, globalQuota, null);
  }

  /**
   * 使用平台共享指标、可选全局速率配额和可选全局并发配额创建注册表。
   *
   * <p>全局并发槽在本地租户配额通过后执行；全局速率在并发槽通过后执行。任何一步失败都会释放
   * 本地并发槽位，避免已经通过的本地预算被长时间占用。
   */
  public TenantRegistry(
      Map<String, TenantDefinition> source,
      meepio.reconcile.server.monitoring.PlatformMetrics metrics,
      TenantGlobalQuota globalQuota,
      TenantGlobalConcurrency globalConcurrency) {
    this.globalQuota = globalQuota;
    this.globalConcurrency = globalConcurrency;
    this.metrics = java.util.Objects.requireNonNull(metrics, "metrics");
    if (source.isEmpty()) throw new IllegalArgumentException("At least one tenant required");
    source.forEach(
        (id, original) -> {
          Json.id(id);
          TenantDefinition d = Json.copy(original, TenantDefinition.class);
          int readQps = d.getReadQps() == 0 ? d.getIngestQps() : d.getReadQps();
          int readConcurrent =
              d.getMaxReadConcurrent() == 0 ? d.getMaxConcurrent() : d.getMaxReadConcurrent();
          boolean splitReadQuota = d.getReadQps() != 0 || d.getMaxReadConcurrent() != 0;
          if (d.getPrincipals().isEmpty()
              || d.getIngestQps() < 1
              || d.getMaxConcurrent() < 1
              || readQps < 1
              || readConcurrent < 1)
            throw new IllegalArgumentException("Tenant identities and positive quotas required");
          definitions.put(id, d);
          quotas.put(
              id,
              new Quota(
                  d.getIngestQps(),
                  d.getMaxConcurrent(),
                  readQps,
                  readConcurrent,
                  splitReadQuota));
          Set<String> allowedApps = d.getAppIds();
          d.getSceneQuotas()
              .forEach(
                  (appId, scenes) -> {
                    Json.id(appId);
                    if (!allowedApps.isEmpty() && !allowedApps.contains(appId))
                      throw new IllegalArgumentException("Scene quota outside tenant applications");
                    scenes.forEach(
                        (sceneId, quota) -> {
                          Json.id(sceneId);
                          if (quota == null)
                            throw new IllegalArgumentException("Scene quota required");
                          int sceneQps =
                              quota.getIngestQps() == 0
                                  ? d.getIngestQps()
                                  : quota.getIngestQps();
                          int sceneConcurrent =
                              quota.getMaxConcurrent() == 0
                                  ? d.getMaxConcurrent()
                                  : quota.getMaxConcurrent();
                          if (sceneQps < 1 || sceneConcurrent < 1)
                            throw new IllegalArgumentException("Positive scene quota required");
                          sceneLanes.put(
                              new SceneKey(id, appId, sceneId),
                              new Lane(sceneQps, sceneConcurrent));
                          metrics.registerScene(id, appId, sceneId);
                        });
                  });
          metrics.registerTenant(id);
          d.getPrincipals()
              .forEach(
                  (external, local) -> {
                    Json.id(external);
                    Json.id(local);
                    if ("platform".equals(local))
                      throw new IllegalArgumentException("Internal platform identity reserved");
                    if (grants.put(external, new Grant(id, local)) != null)
                      throw new IllegalArgumentException("Principal belongs to multiple tenants");
                  });
        });
  }
  /** 认证成功不等于租户授权，未知主体拒绝。 */
  public Grant resolve(String authenticated) {
    Grant grant = grants.get(authenticated);
    if (grant == null) throw new ProtocolException(403, "No tenant grant");
    return grant;
  }
  /** 验证客户端提示和端口/Topic 绑定租户是否一致。 */
  public void verify(Grant grant, String hint) {
    if (hint != null && !grant.tenantId.equals(hint))
      throw new ProtocolException(403, "Tenant mismatch");
  }
  /** 固定资源的调用前验证 appId 范围。 */
  public void verifyApp(String tenant, String appId) {
    Set<String> allowed = definitions.get(tenant).getAppIds();
    if (!allowed.isEmpty() && !allowed.contains(appId))
      throw new ProtocolException(403, "Application outside tenant grant");
  }
  /** 取得本节点配额和可信上下文，使用 try-with-resources 保证异常时释放。 */
  public Permit enter(Grant grant) {
    return enter(grant, Direction.WRITE);
  }
  /** 按请求方向取得对应配额；旧调用默认写路径，保持既有SDK和测试兼容。 */
  public Permit enter(Grant grant, Direction direction) {
    Quota q = quotas.get(grant.tenantId);
    try {
      q.acquire(direction);
    } catch (ProtocolException failure) {
      metrics.tenantRejected(grant.tenantId, direction);
      throw failure;
    }
    AutoCloseable concurrencyPermit = null;
    if (globalConcurrency != null) {
      try {
        concurrencyPermit =
            globalConcurrency.acquire(
                grant.tenantId,
                direction,
                localWeight(definitions.get(grant.tenantId), direction),
                System.nanoTime() / 1000000L);
      } catch (RuntimeException failure) {
        q.release(direction);
        metrics.tenantRejected(grant.tenantId, direction);
        throw new ProtocolException(503, "Global tenant concurrency unavailable", failure);
      }
      if (concurrencyPermit == null) {
        q.release(direction);
        metrics.tenantRejected(grant.tenantId, direction);
        throw new ProtocolException(429, "Global tenant concurrency exceeded");
      }
    }
    boolean globalAllowed;
    try {
      globalAllowed =
          globalQuota == null
              || globalQuota.acquire(grant.tenantId, direction, System.nanoTime() / 1000000L);
    } catch (RuntimeException failure) {
      closeSafely(concurrencyPermit);
      q.release(direction);
      metrics.tenantRejected(grant.tenantId, direction);
      throw new ProtocolException(503, "Global tenant quota unavailable", failure);
    }
    if (!globalAllowed) {
      closeSafely(concurrencyPermit);
      q.release(direction);
      metrics.tenantRejected(grant.tenantId, direction);
      throw new ProtocolException(429, "Global tenant capacity exceeded");
    }
    return new Permit(q, direction, concurrencyPermit, TenantContext.open(grant.tenantId));
  }

  /** 容器销毁前归还全局租约中的闲置令牌，避免滚动发布浪费容量。 */
  @Override
  public void close() {
    if (globalQuota != null) globalQuota.close();
    if (globalConcurrency != null) globalConcurrency.close();
  }

  /** 计算本节点在指定方向上的全局并发权重；未显式配置时沿用本地并发容量。 */
  private static int localWeight(TenantDefinition definition, Direction direction) {
    if (direction == Direction.READ) {
      return Math.max(
          1,
          definition.getMaxReadConcurrent() == 0
              ? definition.getMaxConcurrent()
              : definition.getMaxReadConcurrent());
    }
    return Math.max(1, definition.getMaxConcurrent());
  }

  /** 尽力释放全局并发许可；释放失败依赖租约到期回收，不向业务请求关闭链路抛出。 */
  private static void closeSafely(AutoCloseable permit) {
    if (permit == null) return;
    try {
      permit.close();
    } catch (Exception ignored) {
      // 租约有固定TTL，短暂释放失败不会造成永久容量损失。
    }
  }

  /**
   * 取得租户内指定场景的本节点配额。
   *
   * <p>必须在已经打开的租户上下文中调用。未配置场景返回无界许可，继续只受租户总预算约束。
   */
  public ScenePermit enterScene(String tenant, String appId, String sceneId) {
    Json.id(tenant);
    Json.id(appId);
    Json.id(sceneId);
    Lane lane = sceneLanes.get(new SceneKey(tenant, appId, sceneId));
    if (lane == null) return ScenePermit.unbounded();
    try {
      lane.acquire();
    } catch (ProtocolException failure) {
      metrics.sceneRejected(tenant, appId, sceneId);
      throw failure;
    }
    return new ScenePermit(lane);
  }
  /** 请求持有的上下文和并发配额。 */
  public static final class Permit implements AutoCloseable {
    /** 租户配额。 */
    private final Quota quota;
    /** 本次占用的流量方向。 */
    private final Direction direction;
    /** 本线程上下文。 */
    private final TenantContext context;
    /** 全局并发槽许可；null 表示未启用全局并发。 */
    private final AutoCloseable globalConcurrency;
    /** 防止重复释放。 */
    private boolean closed;
    /** 内部构造。 */
    private Permit(
        Quota quota, Direction direction, AutoCloseable globalConcurrency, TenantContext context) {
      this.quota = quota;
      this.direction = direction;
      this.globalConcurrency = globalConcurrency;
      this.context = context;
    }
    /** 先恢复上下文，再释放并发槽位。 */
    public void close() {
      if (!closed) {
        closeSafely(globalConcurrency);
        context.close();
        quota.release(direction);
        closed = true;
      }
    }
  }

  /** 场景配额许可；close 时释放该场景的并发槽位。 */
  public static final class ScenePermit implements AutoCloseable {
    /** 本次占用的场景通道；null 表示该场景未配置独立配额。 */
    private final Lane lane;
    /** 防止重复释放。 */
    private boolean closed;

    /** 内部构造。 */
    private ScenePermit(Lane lane) {
      this.lane = lane;
    }

    /** 返回未配置场景的无界许可，保持既有租户总预算行为。 */
    public static ScenePermit unbounded() {
      return new ScenePermit(null);
    }

    /** 释放场景并发槽位；未配置场景无需处理。 */
    public void close() {
      if (!closed && lane != null) {
        lane.release();
        closed = true;
      }
    }
  }
  /** 一个方向上的固定容量令牌桶和独立并发槽位，使用单调时钟。 */
  private static final class Lane {
    /** 每秒补充令牌数。 */
    private final int rate;
    /** 当前可用令牌。 */
    private double tokens;
    /** 上次补充时间。 */
    private long last = System.nanoTime();
    /** 当前并发配额。 */
    private final Semaphore concurrent;

    /** 初始化一秒突发容量。 */
    private Lane(int rate, int parallel) {
      this.rate = rate;
      tokens = rate;
      concurrent = new Semaphore(parallel);
    }

    /** 过载立即拒绝，不阻塞其他租户或其他方向。 */
    private synchronized void acquire() {
      long now = System.nanoTime();
      tokens = Math.min(rate, tokens + (now - last) / 1000000000.0 * rate);
      last = now;
      if (tokens < 1 || !concurrent.tryAcquire())
        throw new ProtocolException(429, "Tenant capacity exceeded");
      tokens--;
    }

    /** 释放当前方向占用的并发槽位。 */
    private void release() {
      concurrent.release();
    }
  }

  /** 同一租户的读写预算；未显式配置读预算时沿用原共享预算，避免升级后容量翻倍。 */
  private static final class Quota {
    /** 写方向预算。 */
    private final Lane write;
    /** 读方向预算。 */
    private final Lane read;

    /** 创建读写独立预算。 */
    private Quota(
        int writeRate,
        int writeParallel,
        int readRate,
        int readParallel,
        boolean splitReadQuota) {
      write = new Lane(writeRate, writeParallel);
      read = splitReadQuota ? new Lane(readRate, readParallel) : write;
    }

    /** 获取指定方向预算；方向目录固定，不接收请求内容。 */
    private void acquire(Direction direction) {
      lane(direction).acquire();
    }

    /** 释放指定方向预算。 */
    private void release(Direction direction) {
      lane(direction).release();
    }

    /** 返回方向对应预算。 */
    private Lane lane(Direction direction) {
      return direction == Direction.READ ? read : write;
    }
  }

  /** 启动期固定场景标识，避免用请求内容拼接出无限指标或配额键。 */
  private static final class SceneKey {
    /** 场景所属租户。 */
    private final String tenant;
    /** 场景归属应用。 */
    private final String appId;
    /** 场景标识。 */
    private final String sceneId;

    /** 创建不可变场景键。 */
    private SceneKey(String tenant, String appId, String sceneId) {
      this.tenant = tenant;
      this.appId = appId;
      this.sceneId = sceneId;
    }

    /** 按三元组比较，不拼接字符串，避免分隔符冲突。 */
    @Override
    public boolean equals(Object other) {
      if (this == other) return true;
      if (!(other instanceof SceneKey)) return false;
      SceneKey key = (SceneKey) other;
      return tenant.equals(key.tenant)
          && appId.equals(key.appId)
          && sceneId.equals(key.sceneId);
    }

    /** 返回固定三元组哈希。 */
    @Override
    public int hashCode() {
      return Objects.hash(tenant, appId, sceneId);
    }
  }
}

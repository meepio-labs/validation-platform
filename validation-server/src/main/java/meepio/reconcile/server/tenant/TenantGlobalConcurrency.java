package meepio.reconcile.server.tenant;

import meepio.reconcile.store.Database;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 多实例共享的租户全局并发准入协调器。
 *
 * <p>全局并发槽存放在该租户自己的业务库中，按“实例 + 方向”记录一条租约。每次请求申请一个槽，
 * 请求结束时立即归还；实例异常退出后，租约到期，其他实例可以回收其占用的容量。协调器还会根据
 * 各实例的本地容量权重计算公平份额，避免大流量实例长期挤占小容量实例的可用并发。
 */
public final class TenantGlobalConcurrency implements AutoCloseable {
  /** 全局并发表内固定的写方向键。 */
  private static final String WRITE_KEY = "WRITE";
  /** 全局并发表内固定的读方向键。 */
  private static final String READ_KEY = "READ";
  /** 租户到写方向全局并发槽的固定映射；未启用时没有条目。 */
  private final Map<String, DirectionSlots> writeSlots = new LinkedHashMap<>();
  /** 租户到读方向全局并发槽的固定映射；未启用时没有条目。 */
  private final Map<String, DirectionSlots> readSlots = new LinkedHashMap<>();
  /** 本进程内稳定的实例标识；不同协调器对象也保持独立，便于测试多实例行为。 */
  private static final AtomicReference<String> INSTANCE_ID = new AtomicReference<>();

  /**
   * 创建全局并发协调器并初始化租户库中的并发租约表。
   *
   * @param properties 启动期租户配置，运行期不可修改
   * @param databases 租户资源持有的固定数据库，不经过请求上下文路由
   */
  public TenantGlobalConcurrency(TenantProperties properties, TenantResources databases) {
    properties
        .getTenants()
        .forEach(
            (tenant, definition) -> {
              boolean writeEnabled = definition.getGlobalMaxConcurrent() > 0;
              boolean readEnabled = definition.getGlobalMaxReadConcurrent() > 0;
              if (!writeEnabled && !readEnabled) {
                if (definition.getGlobalConcurrencyLeaseMs() != 5000
                    || definition.getGlobalConcurrencyWeight() != 0) {
                  throw new IllegalArgumentException(
                      "global concurrency lease/weight requires global concurrency quota");
                }
                return;
              }
              int leaseMs = definition.getGlobalConcurrencyLeaseMs();
              if (leaseMs < 1000 || leaseMs > 60000) {
                throw new IllegalArgumentException(
                    "Global concurrency lease must be between 1000 and 60000 ms");
              }
              if (writeEnabled) {
                writeSlots.put(
                    tenant,
                    new DirectionSlots(
                        databases.database(tenant),
                        WRITE_KEY,
                        definition.getGlobalMaxConcurrent(),
                        leaseMs,
                        weight(definition, false)));
              }
              if (readEnabled) {
                readSlots.put(
                    tenant,
                    new DirectionSlots(
                        databases.database(tenant),
                        READ_KEY,
                        definition.getGlobalMaxReadConcurrent(),
                        leaseMs,
                        weight(definition, true)));
              } else if (writeEnabled) {
                readSlots.put(tenant, writeSlots.get(tenant));
              }
            });
  }

  /**
   * 尝试为一次请求占用一个全局并发槽。
   *
   * @param tenant 已认证租户，不允许请求方动态指定
   * @param direction 读写方向；未启用时返回无操作许可
   * @param localWeight 本实例在该方向上的容量权重，通常来自本地并发配置
   * @param now 当前 Unix 毫秒时间
   * @return 全局并发许可；关闭时归还槽位
   */
  public AutoCloseable acquire(
      String tenant, TenantRegistry.Direction direction, int localWeight, long now) {
    DirectionSlots slots =
        direction == TenantRegistry.Direction.READ ? readSlots.get(tenant) : writeSlots.get(tenant);
    if (slots == null) return NoOpPermit.INSTANCE;
    if (!slots.acquire(localWeight, now)) return null;
    return new SlotPermit(slots);
  }

  /** 精确槽位由每个请求关闭时归还；协调器关闭无需额外清理，异常实例依赖租约到期回收。 */
  @Override
  public void close() {
    // 每个许可独立归还，避免容器关闭时误释放仍在执行的请求。
  }

  /** 从租户配置推导公平权重；未显式配置时按本地对应方向的并发容量。 */
  private static int weight(TenantDefinition definition, boolean read) {
    int configured = definition.getGlobalConcurrencyWeight();
    if (configured > 0) return configured;
    return read
        ? Math.max(1, definition.getMaxReadConcurrent() == 0
            ? definition.getMaxConcurrent()
            : definition.getMaxReadConcurrent())
        : Math.max(1, definition.getMaxConcurrent());
  }

  /** 一次请求持有的全局并发槽；关闭时尽力归还，数据库异常依赖租约到期回收。 */
  private static final class SlotPermit implements AutoCloseable {
    /** 本次占用的方向槽。 */
    private final DirectionSlots slots;
    /** 防止重复释放。 */
    private boolean closed;

    /** 绑定方向槽。 */
    private SlotPermit(DirectionSlots slots) {
      this.slots = slots;
    }

    /** 归还全局槽位；失败不向业务请求抛出，租约到期后自动回收。 */
    @Override
    public void close() {
      if (!closed) {
        closed = true;
        slots.releaseSafely();
      }
    }
  }

  /** 未启用全局并发时返回的空许可，保持既有本节点行为。 */
  private enum NoOpPermit implements AutoCloseable {
    /** 单例空许可。 */
    INSTANCE;

    /** 无需释放。 */
    @Override
    public void close() {
      // 未启用全局并发时没有外部资源。
    }
  }

  /** 一个租户一个方向的全局并发槽集合。 */
  private static final class DirectionSlots {
    /** 租户固定数据库；全局并发槽与业务数据同库，天然保持租户隔离。 */
    private final Database database;
    /** 表内固定方向键，不拼接租户或业务输入。 */
    private final String directionKey;
    /** 全局同时执行的请求上限。 */
    private final int globalLimit;
    /** 实例租约有效期，毫秒。 */
    private final int leaseMs;
    /** 默认公平权重；可在每次申请时用本实例当前容量覆盖。 */
    private final int defaultWeight;

    /** 创建方向槽集合。 */
    private DirectionSlots(
        Database database, String directionKey, int globalLimit, int leaseMs, int weight) {
      if (globalLimit < 1) throw new IllegalArgumentException("Global concurrency must be positive");
      this.database = database;
      this.directionKey = directionKey;
      this.globalLimit = globalLimit;
      this.leaseMs = leaseMs;
      this.defaultWeight = Math.max(1, weight);
    }

    /** 尝试占用一个全局并发槽；false 表示公平份额或总容量已满。 */
    private boolean acquire(int localWeight, long now) {
      int weight = localWeight > 0 ? localWeight : defaultWeight;
      return reserveSlot(weight, now);
    }

    /** 在短事务中按权重和总容量占用一个槽。 */
    private boolean reserveSlot(int weight, long now) {
      Boolean granted =
          database.tx(
              connection -> {
                List<Lease> leases = selectLiveLeases(connection, now, true);
                Lease found = null;
                long totalWeight = 0;
                int totalReserved = 0;
                for (Lease lease : leases) {
                  if (lease.instanceId.equals(instanceId())) {
                    found = lease;
                    totalReserved += lease.reserved;
                  } else {
                    totalWeight += lease.weight;
                    totalReserved += lease.reserved;
                  }
                }
                Lease current = found;
                int effectiveWeight =
                    current == null ? weight : Math.max(weight, current.weight);
                totalWeight += effectiveWeight;
                long fairLimit =
                    Math.max(1L, (globalLimit * (long) effectiveWeight + totalWeight - 1) / totalWeight);
                if (current != null && current.reserved >= fairLimit) return false;
                if (totalReserved >= globalLimit) return false;
                int nextReserved = (current == null ? 0 : current.reserved) + 1;
                upsertLease(connection, nextReserved, effectiveWeight, now + leaseMs);
                return true;
              });
      return granted != null && granted;
    }

    /** 归还一个槽位；失败由调用方忽略，依赖租约到期。 */
    private void release() {
    database.tx(
        connection -> {
          try (PreparedStatement statement =
              connection.prepareStatement(
                  "UPDATE tenant_global_concurrency SET reserved_slots=reserved_slots-1"
                      + ",lease_expires_at=CASE WHEN reserved_slots-1=0 THEN ? ELSE ? END"
                      + ",updated_at=?"
                      + " WHERE direction_key=? AND instance_id=? AND reserved_slots>0")) {
            long now = System.currentTimeMillis();
            statement.setLong(1, now);
            statement.setLong(2, now + leaseMs);
            statement.setLong(3, now);
            statement.setString(4, directionKey);
            statement.setString(5, instanceId());
            statement.executeUpdate();
          }
          return null;
        });
    }

    /** 归还失败不向请求关闭链路抛出；租约到期后其他实例可回收容量。 */
    private void releaseSafely() {
      try {
        release();
      } catch (RuntimeException ignored) {
        // 全局并发租约有固定TTL，短暂数据库异常不会造成永久容量损失。
      }
    }

    /** 查询同方向所有未过期租约；locked=true时加行锁串行化公平分配。 */
    private List<Lease> selectLiveLeases(
        Connection connection, long now, boolean locked) throws SQLException {
      String sql =
          "SELECT instance_id,weight,reserved_slots,lease_expires_at FROM tenant_global_concurrency"
              + " WHERE direction_key=?" + (locked ? " FOR UPDATE" : "");
      try (PreparedStatement statement = connection.prepareStatement(sql)) {
        statement.setString(1, directionKey);
        try (ResultSet result = statement.executeQuery()) {
          List<Lease> leases = new ArrayList<>();
          while (result.next()) {
            long expires = result.getLong(4);
            if (expires > now) {
              leases.add(new Lease(result.getString(1), result.getInt(2), result.getInt(3), expires));
            }
          }
          return leases;
        }
      }
    }

    /** 更新本实例租约。 */
    private void upsertLease(
        Connection connection, int reserved, int weight, long expiresAt) throws SQLException {
      try (PreparedStatement statement =
          connection.prepareStatement(
              "UPDATE tenant_global_concurrency SET weight=?,reserved_slots=?,lease_expires_at=?,updated_at=?"
                  + " WHERE direction_key=? AND instance_id=?")) {
        statement.setInt(1, weight);
        statement.setInt(2, reserved);
        statement.setLong(3, expiresAt);
        statement.setLong(4, System.currentTimeMillis());
        statement.setString(5, directionKey);
        statement.setString(6, instanceId());
        if (statement.executeUpdate() > 0) return;
      }
      insertLease(connection, reserved, weight, expiresAt);
    }

    /** 首次出现时插入本实例租约；若已有行则由调用方统一更新。 */
    private void insertLease(
        Connection connection, int reserved, int weight, long expiresAt) throws SQLException {
      try (PreparedStatement statement =
          connection.prepareStatement(
              "INSERT INTO tenant_global_concurrency"
                  + "(instance_id,direction_key,weight,reserved_slots,lease_expires_at,updated_at)"
                  + " VALUES(?,?,?,?,?,?)")) {
        statement.setString(1, instanceId());
        statement.setString(2, directionKey);
        statement.setInt(3, weight);
        statement.setInt(4, reserved);
        statement.setLong(5, expiresAt);
        statement.setLong(6, System.currentTimeMillis());
        statement.executeUpdate();
      }
    }

    /** 本实例唯一ID；同一进程内多个协调器用于测试时也应区分。 */
    private String instanceId() {
      String value = INSTANCE_ID.get();
      if (value == null) {
        value = UUID.randomUUID().toString();
        INSTANCE_ID.compareAndSet(null, value);
        value = INSTANCE_ID.get();
      }
      return value + ":" + System.identityHashCode(this);
    }

    /** 数据库中的实例租约快照。 */
    private static final class Lease {
      /** 实例唯一标识。 */
      private final String instanceId;
      /** 实例容量权重。 */
      private final int weight;
      /** 当前占用的全局并发槽。 */
      private final int reserved;
      /** 租约到期时间，Unix毫秒。 */
      private final long expiresAt;

      /** 保存查询结果。 */
      private Lease(String instanceId, int weight, int reserved, long expiresAt) {
        this.instanceId = instanceId;
        this.weight = weight;
        this.reserved = reserved;
        this.expiresAt = expiresAt;
      }
    }
  }
}

package meepio.reconcile.server.tenant;

import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.store.Database;
import java.sql.*;
import java.util.*;

/**
 * 多实例共享的租户速率准入协调器。
 *
 * <p>每个租户的全局令牌桶存放在该租户自己的业务库中；未单独配置读限额时，读路径复用写方向桶。
 * 服务实例先使用本地租户配额过滤明显过载，
 * 再从全局桶按小块租约取令牌；本地租约到期或进程关闭时，未用完的令牌会归还全局桶。这样既能限制
 * 多实例合计速率，也避免每条上报请求都锁定一次数据库行。
 */
public final class TenantGlobalQuota implements AutoCloseable {
  /** 全局桶表内固定的写方向键。 */
  private static final String WRITE_KEY = "WRITE";
  /** 全局桶表内固定的读方向键。 */
  private static final String READ_KEY = "READ";
  /** 租户到两个全局方向的固定映射；启动后不允许请求动态新增。 */
  private final Map<String, DirectionQuota> writeQuotas = new LinkedHashMap<>();
  /** 租户到全局读方向的固定映射；未启用时没有条目。 */
  private final Map<String, DirectionQuota> readQuotas = new LinkedHashMap<>();

  /**
   * 创建全局配额协调器并初始化租户库中的令牌桶行。
   *
   * @param properties 启动期租户配置，运行期不可修改
   * @param databases 租户资源持有的固定数据库，不经过请求上下文路由
   */
  public TenantGlobalQuota(TenantProperties properties, TenantResources databases) {
    properties
        .getTenants()
        .forEach(
            (tenant, definition) -> {
              if (definition.getGlobalIngestQps() > 0) {
                DirectionQuota write =
                    new DirectionQuota(
                        databases.database(tenant),
                        WRITE_KEY,
                        definition.getGlobalIngestQps(),
                        definition.getGlobalBurstSeconds(),
                        definition.getGlobalLeaseTokens());
                write.ensureBucket();
                writeQuotas.put(tenant, write);
                int readRate =
                    definition.getGlobalReadQps() == 0
                        ? definition.getGlobalIngestQps()
                        : definition.getGlobalReadQps();
                if (definition.getGlobalReadQps() > 0) {
                  DirectionQuota read =
                      new DirectionQuota(
                          databases.database(tenant),
                          READ_KEY,
                          readRate,
                          definition.getGlobalBurstSeconds(),
                          definition.getGlobalLeaseTokens());
                  read.ensureBucket();
                  readQuotas.put(tenant, read);
                } else {
                  readQuotas.put(tenant, write);
                }
              } else if (definition.getGlobalReadQps() > 0) {
                throw new IllegalArgumentException(
                    "global-read-qps requires global-ingest-qps");
              } else if (definition.getGlobalBurstSeconds() != 1
                  || definition.getGlobalLeaseTokens() != 0) {
                throw new IllegalArgumentException(
                    "global burst/lease requires global-ingest-qps");
              }
            });
  }

  /** 尝试为一个请求消耗一个全局令牌；false 表示全局速率已满或处于短暂冷却窗口。 */
  public boolean acquire(String tenant, TenantRegistry.Direction direction, long now) {
    DirectionQuota quota =
        direction == TenantRegistry.Direction.READ
            ? readQuotas.get(tenant)
            : writeQuotas.get(tenant);
    return quota == null || quota.acquire(now);
  }

  /** 进程关闭前归还所有本地租约中未使用的令牌；数据库异常不阻止容器继续销毁。 */
  @Override
  public synchronized void close() {
    Set<DirectionQuota> all = new LinkedHashSet<>();
    all.addAll(writeQuotas.values());
    all.addAll(readQuotas.values());
    all.forEach(DirectionQuota::returnLeaseSafely);
  }

  /**
   * 一个租户一个方向的全局准入状态。
   *
   * <p>数据库行保存全局令牌余额；进程内存只保存本实例当前租约。所有修改都在这个小对象内同步执行，
   * 数据库行只在租约耗尽或到期时被短暂锁定。
   */
  private static final class DirectionQuota {
    /** 租户固定数据库；全局桶与业务数据同库，天然保持租户隔离。 */
    private final Database database;
    /** 表内固定方向键，不拼接租户或业务输入。 */
    private final String quotaKey;
    /** 全局每秒令牌补充速率。 */
    private final int rate;
    /** 全局桶最大令牌数，等于 rate * burstSeconds。 */
    private final double burst;
    /** 单次向数据库申请的令牌数；1表示逐条准入，适合极低速率租户。 */
    private final int leaseTokens;
    /** 本地租约有效期，毫秒；到期后未使用令牌归还全局桶。 */
    private final long leaseTtlMs;
    /** 全局令牌耗尽后的最短重试间隔，避免过载请求持续锁定数据库。 */
    private final long retryDelayMs;
    /** 当前本地租约剩余令牌。 */
    private double remainingTokens;
    /** 当前本地租约到期时间，Unix毫秒；0表示没有租约。 */
    private long leaseExpiresAt;
    /** 下一次允许访问全局桶的时间；用于过载冷却。 */
    private long nextAttemptAt;

    /** 创建方向配额并推导适合该速率的租约参数。 */
    private DirectionQuota(
        Database database, String quotaKey, int rate, int burstSeconds, int configuredLease) {
      if (rate < 1 || burstSeconds < 1 || burstSeconds > 60)
        throw new IllegalArgumentException("Global quota rate and burst must be positive");
      this.database = database;
      this.quotaKey = quotaKey;
      this.rate = rate;
      this.burst = (double) rate * burstSeconds;
      this.leaseTokens =
          configuredLease > 0
              ? configuredLease
              : Math.max(1, Math.min(100, rate / 10));
      if (this.leaseTokens > rate)
        throw new IllegalArgumentException("Global lease exceeds one second of quota");
      this.leaseTtlMs =
          Math.max(50L, Math.min(1000L, this.leaseTokens * 1000L / rate));
      this.retryDelayMs = Math.max(25L, Math.min(200L, this.leaseTtlMs));
    }

    /** 启动时确保全局桶行存在；已有行不会被重置。 */
    private void ensureBucket() {
      database.tx(
          connection -> {
            if (select(connection, false) != null) return null;
            try (PreparedStatement insert =
                connection.prepareStatement(
                    "INSERT INTO tenant_global_quota"
                        + "(quota_key,tokens,last_refill_ms,updated_at)"
                        + " VALUES(?,?,?,?)")) {
              insert.setString(1, quotaKey);
              insert.setDouble(2, burst);
              insert.setLong(3, System.currentTimeMillis());
              insert.setLong(4, System.currentTimeMillis());
              insert.executeUpdate();
              return null;
            }
          });
    }

    /** 尝试消耗一个本地令牌；租约耗尽或到期时向数据库续租。 */
    private synchronized boolean acquire(long now) {
      if (leaseExpiresAt > 0 && now >= leaseExpiresAt) returnLease(now, remainingTokens);
      if (remainingTokens >= 1) {
        remainingTokens--;
        return true;
      }
      if (now < nextAttemptAt) return false;
      double granted = leaseFromDatabase(now, leaseTokens);
      if (granted < 1) {
        nextAttemptAt = now + retryDelayMs;
        return false;
      }
      remainingTokens = granted - 1;
      leaseExpiresAt = now + leaseTtlMs;
      return true;
    }

    /** 在短事务中锁定全局桶并取回一小块令牌；返回0表示当前无令牌。 */
    private double leaseFromDatabase(long now, int wanted) {
      Double granted =
          database.tx(
              connection -> {
                Bucket bucket = select(connection, true);
                if (bucket == null) throw new IllegalStateException("Missing global quota bucket");
                double tokens =
                    Math.min(burst, bucket.tokens + elapsedTokens(bucket.lastRefillMs, now));
                double count = Math.min(wanted, tokens);
                if (count >= 1) {
                  updateBucket(connection, tokens - count, now);
                  return count;
                }
                updateBucket(connection, tokens, now);
                return 0.0;
              });
      return granted == null ? 0 : granted;
    }

    /** 归还未使用令牌并清空本地租约；调用方必须已持有对象锁。 */
    private void returnLease(long now, double tokens) {
      if (tokens > 0) {
        try {
          database.tx(
              connection -> {
                Bucket bucket = select(connection, true);
                if (bucket == null) throw new IllegalStateException("Missing global quota bucket");
                double refreshed =
                    Math.min(burst, bucket.tokens + elapsedTokens(bucket.lastRefillMs, now));
                updateBucket(connection, Math.min(burst, refreshed + tokens), now);
                return null;
              });
        } finally {
          remainingTokens = 0;
          leaseExpiresAt = 0;
        }
      } else {
        remainingTokens = 0;
        leaseExpiresAt = 0;
      }
    }

    /** 关闭路径只尽力归还令牌，数据库异常由部署日志暴露，不能阻塞容器销毁。 */
    private void returnLeaseSafely() {
      synchronized (this) {
        if (remainingTokens <= 0) return;
        try {
          returnLease(System.currentTimeMillis(), remainingTokens);
        } catch (RuntimeException ignored) {
          // 未归还令牌会随全局桶自然补充；进程崩溃场景同样依赖该补偿。
        }
      }
    }

    /** 按全局速率计算两次访问之间补充的令牌，时钟回退时不扣减已有令牌。 */
    private double elapsedTokens(long previous, long now) {
      return now > previous ? (now - previous) * rate / 1000.0 : 0.0;
    }

    /** 读取全局桶；locked=true 时使用FOR UPDATE串行化同租户同方向的租约操作。 */
    private Bucket select(Connection connection, boolean locked) throws SQLException {
      String sql =
          "SELECT tokens,last_refill_ms FROM tenant_global_quota WHERE quota_key=?"
              + (locked ? " FOR UPDATE" : "");
      try (PreparedStatement statement = connection.prepareStatement(sql)) {
        statement.setString(1, quotaKey);
        try (ResultSet result = statement.executeQuery()) {
          return result.next() ? new Bucket(result.getDouble(1), result.getLong(2)) : null;
        }
      }
    }

    /** 写回全局桶余额；调用方事务持有行锁，保证多实例看到同一余额。 */
    private void updateBucket(Connection connection, double tokens, long now)
        throws SQLException {
      try (PreparedStatement statement =
          connection.prepareStatement(
              "UPDATE tenant_global_quota SET tokens=?,last_refill_ms=?,updated_at=?"
                  + " WHERE quota_key=?")) {
        statement.setDouble(1, tokens);
        statement.setLong(2, now);
        statement.setLong(3, now);
        statement.setString(4, quotaKey);
        statement.executeUpdate();
      }
    }

    /** 数据库中的全局桶快照。 */
    private static final class Bucket {
      /** 当前可用令牌。 */
      private final double tokens;
      /** 上次补充令牌时间，Unix毫秒。 */
      private final long lastRefillMs;

      /** 保存查询结果。 */
      private Bucket(double tokens, long lastRefillMs) {
        this.tokens = tokens;
        this.lastRefillMs = lastRefillMs;
      }
    }
  }
}

package meepio.reconcile.server.statistics;

import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 小时级统计聚合的后台配置；只影响平台库，不影响业务采集链路。 */
@ConfigurationProperties(prefix = "validation.server.statistics")
public final class StatisticsProperties {
  /** 是否启动后台聚合线程；查询服务仍会读取已生成的聚合数据。 */
  private boolean enabled = true;
  /** 两次聚合之间的固定间隔，单位毫秒。 */
  private long pollMs = 30000;
  /** 每轮最多扫描的实例更新数，范围100~5000。 */
  private int batchSize = 500;
  /** 扫描安全滞后，用于降低长事务晚提交造成水位越界的概率。 */
  private long scanLagMs = 5000;
  /** 每轮最多重算的应用+场景+小时桶数量，防止一轮任务占用过多数据库时间。 */
  private int maxBucketsPerRun = 64;
  /** 多实例部署时的统计任务租约持有者；默认为进程内唯一标识。 */
  private String leaseOwner = UUID.randomUUID().toString();
  /** 统计任务租约时长，单位毫秒；超时后其他实例可以接管。 */
  private long leaseMs = 120000;

  /** 读取后台开关。 */
  public boolean getEnabled() {
    return enabled;
  }

  /** 配置后台开关。 */
  public void setEnabled(boolean value) {
    this.enabled = value;
  }

  /** 读取轮询间隔。 */
  public long getPollMs() {
    return pollMs;
  }

  /** 配置轮询间隔。 */
  public void setPollMs(long value) {
    this.pollMs = value;
  }

  /** 读取单轮扫描批量。 */
  public int getBatchSize() {
    return batchSize;
  }

  /** 配置单轮扫描批量。 */
  public void setBatchSize(int value) {
    this.batchSize = value;
  }

  /** 读取扫描安全滞后。 */
  public long getScanLagMs() {
    return scanLagMs;
  }

  /** 配置扫描安全滞后。 */
  public void setScanLagMs(long value) {
    this.scanLagMs = value;
  }

  /** 读取单轮最多重算桶数。 */
  public int getMaxBucketsPerRun() {
    return maxBucketsPerRun;
  }

  /** 配置单轮最多重算桶数。 */
  public void setMaxBucketsPerRun(int value) {
    this.maxBucketsPerRun = value;
  }

  /** 读取统计任务租约持有者。 */
  public String getLeaseOwner() {
    return leaseOwner;
  }

  /** 配置统计任务租约持有者；同一物理库的每个服务实例必须唯一。 */
  public void setLeaseOwner(String value) {
    this.leaseOwner = value;
  }

  /** 读取统计任务租约时长。 */
  public long getLeaseMs() {
    return leaseMs;
  }

  /** 配置统计任务租约时长。 */
  public void setLeaseMs(long value) {
    this.leaseMs = value;
  }

  /** 启动前校验配置，避免运行期出现零间隔或无界批量。 */
  void validate() {
    if (pollMs < 1000 || batchSize < 100 || batchSize > 5000
        || scanLagMs < 0 || maxBucketsPerRun < 1 || maxBucketsPerRun > 500
        || leaseOwner == null || leaseOwner.trim().isEmpty() || leaseOwner.length() > 128
        || leaseMs < 5000)
      throw new IllegalArgumentException(
          "statistics requires pollMs>=1000, batchSize=100~5000, scanLagMs>=0, "
              + "maxBuckets=1~500, leaseOwner non-empty and <=128 chars, leaseMs>=5000");
  }
}

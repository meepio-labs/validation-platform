package meepio.reconcile.server.lifecycle;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 数据生命周期部署配置；默认不写归档不补偿，读归档仍装配，切勿迁移后更换已使用的命名空间。 */
@ConfigurationProperties("validation.server.lifecycle")
public class LifecycleProperties {
  /** 是否执行归档写入和在线大字段清理；默认关闭。 */
  private boolean enabled = false;
  /** 获取是否执行归档写入和在线大字段清理；默认关闭。 */
  public boolean getEnabled() {
    return enabled;
  }
  /** 配置是否执行归档写入和在线大字段清理；默认关闭。 */
  public void setEnabled(boolean value) {
    enabled = value;
  }
  /** 本地持久归档根目录；多实例必须共享，同库不同部署必须一致。 */
  private String directory = "./data/archive";
  /** 获取本地持久归档根目录；多实例必须共享，同库不同部署必须一致。 */
  public String getDirectory() {
    return directory;
  }
  /** 配置本地持久归档根目录；多实例必须共享，同库不同部署必须一致。 */
  public void setDirectory(String value) {
    directory = value;
  }
  /** 单租户存储命名空间；多租户使用可信租户ID。 */
  private String namespace = "default";
  /** 获取单租户存储命名空间；多租户使用可信租户ID。 */
  public String getNamespace() {
    return namespace;
  }
  /** 配置单租户存储命名空间；多租户使用可信租户ID。 */
  public void setNamespace(String value) {
    namespace = value;
  }
  /** 每个租户归档轮次完成后的等待毫秒，不能小于1000。 */
  private long pollMs = 60000;
  /** 获取每个租户归档轮次完成后的等待毫秒，不能小于1000。 */
  public long getPollMs() {
    return pollMs;
  }
  /** 配置每个租户归档轮次完成后的等待毫秒，不能小于1000。 */
  public void setPollMs(long value) {
    pollMs = value;
  }
  /** 每轮只处理一个终态，最多读取的候选数，范围1至500。 */
  private int batchSize = 100;
  /** 获取每轮只处理一个终态，最多读取的候选数，范围1至500。 */
  public int getBatchSize() {
    return batchSize;
  }
  /** 配置每轮只处理一个终态，最多读取的候选数，范围1至500。 */
  public void setBatchSize(int value) {
    batchSize = value;
  }
  /** MATCH/PASS/OBSERVED保留毫秒，默认7天；0表示不归档。 */
  private long successRetentionMs = 604800000L;
  /** 获取MATCH/PASS/OBSERVED保留毫秒，默认7天；0表示不归档。 */
  public long getSuccessRetentionMs() {
    return successRetentionMs;
  }
  /** 配置MATCH/PASS/OBSERVED保留毫秒，默认7天；0表示不归档。 */
  public void setSuccessRetentionMs(long value) {
    successRetentionMs = value;
  }
  /** 已关闭DIFF/ERROR/UNCOMPARABLE保留毫秒，默认30天；0关闭。 */
  private long resolvedRetentionMs = 2592000000L;
  /** 获取已关闭DIFF/ERROR/UNCOMPARABLE保留毫秒，默认30天；0关闭。 */
  public long getResolvedRetentionMs() {
    return resolvedRetentionMs;
  }
  /** 配置已关闭DIFF/ERROR/UNCOMPARABLE保留毫秒，默认30天；0关闭。 */
  public void setResolvedRetentionMs(long value) {
    resolvedRetentionMs = value;
  }
  /** 已关闭MISSING保留毫秒，默认30天；OPEN不归档。 */
  private long missingRetentionMs = 2592000000L;
  /** 获取已关闭MISSING保留毫秒，默认30天；OPEN不归档。 */
  public long getMissingRetentionMs() {
    return missingRetentionMs;
  }
  /** 配置已关闭MISSING保留毫秒，默认30天；OPEN不归档。 */
  public void setMissingRetentionMs(long value) {
    missingRetentionMs = value;
  }
  /** 单实例归档最大字节数，默认8MiB；超限跳过且告警。 */
  private int maxEntryBytes = 8388608;
  /** 获取单实例归档最大字节数，默认8MiB；超限跳过且告警。 */
  public int getMaxEntryBytes() {
    return maxEntryBytes;
  }
  /** 配置单实例归档最大字节数，默认8MiB；超限跳过且告警。 */
  public void setMaxEntryBytes(int value) {
    maxEntryBytes = value;
  }
  /** 单个归档段最大字节数，默认100MiB；达到上限提前封口。 */
  private long maxBatchBytes = 104857600L;
  /** 获取单个归档段最大字节数，默认100MiB；达到上限提前封口。 */
  public long getMaxBatchBytes() {
    return maxBatchBytes;
  }
  /** 配置单个归档段最大字节数，默认100MiB；达到上限提前封口。 */
  public void setMaxBatchBytes(long value) {
    maxBatchBytes = value;
  }
  /** 是否启用低频超时补偿；与归档开关独立，默认关闭。 */
  private boolean compensationEnabled = false;
  /** 获取是否启用低频超时补偿；与归档开关独立，默认关闭。 */
  public boolean getCompensationEnabled() {
    return compensationEnabled;
  }
  /** 配置是否启用低频超时补偿；与归档开关独立，默认关闭。 */
  public void setCompensationEnabled(boolean value) {
    compensationEnabled = value;
  }
  /** 每轮补偿完成后的等待毫秒，最小1000。 */
  private long compensationIntervalMs = 60000;
  /** 获取每轮补偿完成后的等待毫秒，最小1000。 */
  public long getCompensationIntervalMs() {
    return compensationIntervalMs;
  }
  /** 配置每轮补偿完成后的等待毫秒，最小1000。 */
  public void setCompensationIntervalMs(long value) {
    compensationIntervalMs = value;
  }
  /** 正常截止时间后额外等待毫秒，默认5分钟；不修改业务deadline。 */
  private long compensationGraceMs = 300000;
  /** 获取正常截止时间后额外等待毫秒，默认5分钟；不修改业务deadline。 */
  public long getCompensationGraceMs() {
    return compensationGraceMs;
  }
  /** 配置正常截止时间后额外等待毫秒，默认5分钟；不修改业务deadline。 */
  public void setCompensationGraceMs(long value) {
    compensationGraceMs = value;
  }
  /** 每轮分别读取最多多少实例和任务，范围1至500。 */
  private int compensationBatchSize = 100;
  /** 获取每轮分别读取最多多少实例和任务，范围1至500。 */
  public int getCompensationBatchSize() {
    return compensationBatchSize;
  }
  /** 配置每轮分别读取最多多少实例和任务，范围1至500。 */
  public void setCompensationBatchSize(int value) {
    compensationBatchSize = value;
  }
  /** 是否执行归档后的流水与去重墓碑到期清理；与归档开关独立，默认关闭。 */
  private boolean governanceEnabled = false;
  /** 获取是否执行归档后的流水与去重墓碑到期清理。 */
  public boolean getGovernanceEnabled() {
    return governanceEnabled;
  }
  /** 配置是否执行归档后的流水与去重墓碑到期清理。 */
  public void setGovernanceEnabled(boolean value) {
    governanceEnabled = value;
  }
  /** 每轮治理完成后的等待毫秒，最小1000，默认5分钟。 */
  private long governanceIntervalMs = 300000L;
  /** 获取每轮治理完成后的等待毫秒。 */
  public long getGovernanceIntervalMs() {
    return governanceIntervalMs;
  }
  /** 配置每轮治理完成后的等待毫秒。 */
  public void setGovernanceIntervalMs(long value) {
    governanceIntervalMs = value;
  }
  /** 每轮治理最多处理的已归档实例或墓碑数，范围1至1000，默认500。 */
  private int governanceBatchSize = 500;
  /** 获取每轮治理最多处理的已归档实例或墓碑数。 */
  public int getGovernanceBatchSize() {
    return governanceBatchSize;
  }
  /** 配置每轮治理最多处理的已归档实例或墓碑数。 */
  public void setGovernanceBatchSize(int value) {
    governanceBatchSize = value;
  }
  /** 已归档实例追加认定流水的保留毫秒，默认30天；0表示不清理。 */
  private long outcomeRetentionMs = 2592000000L;
  /** 获取已归档实例追加认定流水的保留毫秒。 */
  public long getOutcomeRetentionMs() {
    return outcomeRetentionMs;
  }
  /** 配置已归档实例追加认定流水的保留毫秒。 */
  public void setOutcomeRetentionMs(long value) {
    outcomeRetentionMs = value;
  }
  /** 去重墓碑保留毫秒，默认180天；墓碑到期后不再识别超长重投。 */
  private long tombstoneRetentionMs = 15552000000L;
  /** 获取去重墓碑保留毫秒。 */
  public long getTombstoneRetentionMs() {
    return tombstoneRetentionMs;
  }
  /** 配置去重墓碑保留毫秒。 */
  public void setTombstoneRetentionMs(long value) {
    tombstoneRetentionMs = value;
  }
  /** 是否清理冷存储中无实例指针引用的孤立段；默认关闭。 */
  private boolean segmentCleanupEnabled = false;
  /** 获取是否清理冷存储中无实例指针引用的孤立段。 */
  public boolean getSegmentCleanupEnabled() {
    return segmentCleanupEnabled;
  }
  /** 配置是否清理冷存储中无实例指针引用的孤立段。 */
  public void setSegmentCleanupEnabled(boolean value) {
    segmentCleanupEnabled = value;
  }
  /** 每轮冷存储段治理完成后的等待毫秒，最小1000，默认5分钟。 */
  private long segmentCleanupIntervalMs = 300000L;
  /** 获取每轮冷存储段治理完成后的等待毫秒。 */
  public long getSegmentCleanupIntervalMs() {
    return segmentCleanupIntervalMs;
  }
  /** 配置每轮冷存储段治理完成后的等待毫秒。 */
  public void setSegmentCleanupIntervalMs(long value) {
    segmentCleanupIntervalMs = value;
  }
  /** 每轮最多列出的冷存储段数，范围1至1000，默认500。 */
  private int segmentCleanupBatchSize = 500;
  /** 获取每轮最多列出的冷存储段数。 */
  public int getSegmentCleanupBatchSize() {
    return segmentCleanupBatchSize;
  }
  /** 配置每轮最多列出的冷存储段数。 */
  public void setSegmentCleanupBatchSize(int value) {
    segmentCleanupBatchSize = value;
  }
  /** 段最后修改后必须等待的保护毫秒，最小60秒，默认30分钟。 */
  private long orphanSegmentGraceMs = 1800000L;
  /** 获取段最后修改后必须等待的保护毫秒。 */
  public long getOrphanSegmentGraceMs() {
    return orphanSegmentGraceMs;
  }
  /** 配置段最后修改后必须等待的保护毫秒。 */
  public void setOrphanSegmentGraceMs(long value) {
    orphanSegmentGraceMs = value;
  }
  /** 是否删除超过冷保留期的已归档实例及其全部运行明细；默认关闭。 */
  private boolean caseExpiryEnabled = false;
  /** 获取是否删除超过冷保留期的已归档实例及其全部运行明细。 */
  public boolean getCaseExpiryEnabled() {
    return caseExpiryEnabled;
  }
  /** 配置是否删除超过冷保留期的已归档实例及其全部运行明细。 */
  public void setCaseExpiryEnabled(boolean value) {
    caseExpiryEnabled = value;
  }
  /** 冷数据到期轮次完成后的等待毫秒，最小1000，默认5分钟。 */
  private long caseExpiryIntervalMs = 300000L;
  /** 获取冷数据到期轮次完成后的等待毫秒。 */
  public long getCaseExpiryIntervalMs() {
    return caseExpiryIntervalMs;
  }
  /** 配置冷数据到期轮次完成后的等待毫秒。 */
  public void setCaseExpiryIntervalMs(long value) {
    caseExpiryIntervalMs = value;
  }
  /** 每轮最多删除的已归档实例数，范围1至1000，默认500。 */
  private int caseExpiryBatchSize = 500;
  /** 获取每轮最多删除的已归档实例数。 */
  public int getCaseExpiryBatchSize() {
    return caseExpiryBatchSize;
  }
  /** 配置每轮最多删除的已归档实例数。 */
  public void setCaseExpiryBatchSize(int value) {
    caseExpiryBatchSize = value;
  }
  /**
   * 已归档实例在数据库中的最终保留毫秒，从archived_at计算，默认180天。
   * 该值必须不小于认定流水和去重墓碑保留期；到期后删除实例行、运行明细和归档引用。
   */
  private long coldRetentionMs = 15552000000L;
  /** 获取已归档实例在数据库中的最终保留毫秒。 */
  public long getColdRetentionMs() {
    return coldRetentionMs;
  }
  /** 配置已归档实例在数据库中的最终保留毫秒。 */
  public void setColdRetentionMs(long value) {
    coldRetentionMs = value;
  }
  /** 启动前校验容量、周期及保留期，防止负值造成误清理或忙轮询。 */
  public void validate() {
    if (directory == null
        || directory.trim().isEmpty()
        || namespace == null
        || namespace.trim().isEmpty()
        || pollMs < 1000
        || compensationIntervalMs < 1000
        || governanceIntervalMs < 1000
        || compensationGraceMs < 1000
        || successRetentionMs < 0
        || resolvedRetentionMs < 0
        || missingRetentionMs < 0
        || batchSize < 1
        || batchSize > 500
        || compensationBatchSize < 1
        || compensationBatchSize > 500
        || governanceBatchSize < 1
        || governanceBatchSize > 1000
        || outcomeRetentionMs < 0
        || tombstoneRetentionMs < 0
        || segmentCleanupIntervalMs < 1000
        || segmentCleanupBatchSize < 1
        || segmentCleanupBatchSize > 1000
        || orphanSegmentGraceMs < 60000
        || caseExpiryIntervalMs < 1000
        || caseExpiryBatchSize < 1
        || caseExpiryBatchSize > 1000
        || coldRetentionMs < 86400000L
        || coldRetentionMs < outcomeRetentionMs
        || coldRetentionMs < tombstoneRetentionMs
        || maxEntryBytes < 1024
        || maxEntryBytes > 67108864
        || maxBatchBytes < maxEntryBytes
        || maxBatchBytes > 1073741824L)
      throw new IllegalArgumentException("Invalid lifecycle retention, interval or capacity");
  }
}

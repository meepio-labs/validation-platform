package meepio.reconcile.store.entity;

/** 生命周期候选实例；在实例字段外携带当前场景的保留期覆盖值。 */
public final class LifecycleCandidate extends CaseRecord {
  /** 场景覆盖的成功类保留毫秒；null表示继承部署配置。 */
  private Long successRetentionMs;

  /** 获取场景覆盖的成功类保留毫秒。 */
  public Long getSuccessRetentionMs() {
    return successRetentionMs;
  }

  /** 设置场景覆盖的成功类保留毫秒。 */
  public void setSuccessRetentionMs(Long value) {
    this.successRetentionMs = value;
  }

  /** 场景覆盖的已关闭异常类保留毫秒；null表示继承部署配置。 */
  private Long resolvedRetentionMs;

  /** 获取场景覆盖的已关闭异常类保留毫秒。 */
  public Long getResolvedRetentionMs() {
    return resolvedRetentionMs;
  }

  /** 设置场景覆盖的已关闭异常类保留毫秒。 */
  public void setResolvedRetentionMs(Long value) {
    this.resolvedRetentionMs = value;
  }

  /** 场景覆盖的已关闭缺边类保留毫秒；null表示继承部署配置。 */
  private Long missingRetentionMs;

  /** 获取场景覆盖的已关闭缺边类保留毫秒。 */
  public Long getMissingRetentionMs() {
    return missingRetentionMs;
  }

  /** 设置场景覆盖的已关闭缺边类保留毫秒。 */
  public void setMissingRetentionMs(Long value) {
    this.missingRetentionMs = value;
  }
}

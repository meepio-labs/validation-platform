package meepio.reconcile.monitoring.rocketmq;

/**
 * 一个 RocketMQ 消费通道在某一轮采集得到的位点差快照。
 *
 * <p>backlog 是 Broker 最大位点减消费提交位点；inflight 是已拉取但尚未提交消费的位点差。两者都不是业务
 *消息数量语义的替代品，只用于发现消费进度落后。
 */
public final class RocketMqBacklogSnapshot {
  /** 该 Topic/消费组当前未提交消费的位点差。 */
  private final long backlog;
  /** 该 Topic/消费组当前已拉取但未提交的位点差。 */
  private final long inflight;

  /** 创建快照并拒绝负数，位点回拨时按零处理由 Provider 负责。 */
  public RocketMqBacklogSnapshot(long backlog, long inflight) {
    if (backlog < 0 || inflight < 0)
      throw new IllegalArgumentException("RocketMQ offsets must be monotonic");
    this.backlog = backlog;
    this.inflight = inflight;
  }

  /** 返回未提交消费的位点差。 */
  public long backlog() {
    return backlog;
  }

  /** 返回已拉取但未提交的位点差。 */
  public long inflight() {
    return inflight;
  }
}

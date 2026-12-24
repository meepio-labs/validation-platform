package meepio.reconcile.monitoring.rocketmq;

/**
 * RocketMQ 位点差采集扩展点。
 *
 * <p>默认实现使用 RocketMQ Admin API。测试或特殊部署可替换为本地实现，但必须在 Provider 内处理资源生命
 *周期，不能在 Prometheus 抓取线程中发起网络查询。
 */
public interface RocketMqBacklogProvider extends AutoCloseable {
  /** 读取一个固定通道的位点差；失败必须抛出异常，由监控器标记 stale。 */
  RocketMqBacklogSnapshot snapshot(RocketMqConsumerChannel channel) throws Exception;

  /** 释放 Provider 持有的 Admin 客户端；必须支持重复关闭。 */
  @Override
  void close();
}

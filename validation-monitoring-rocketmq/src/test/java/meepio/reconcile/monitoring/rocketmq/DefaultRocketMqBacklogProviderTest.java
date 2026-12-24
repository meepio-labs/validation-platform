package meepio.reconcile.monitoring.rocketmq;

import static org.junit.Assert.assertEquals;

import java.util.HashMap;
import java.util.Map;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.admin.ConsumeStats;
import org.apache.rocketmq.remoting.protocol.admin.OffsetWrapper;
import org.junit.Test;

/** 验证 RocketMQ Admin 返回位点的过滤、位点差计算和错误配置识别。 */
public final class DefaultRocketMqBacklogProviderTest {
  /** 构造一条队列位点，便于表达 Broker、拉取和提交三类位点。 */
  private static OffsetWrapper offset(long broker, long pull, long consumer) {
    OffsetWrapper value = new OffsetWrapper();
    value.setBrokerOffset(broker);
    value.setPullOffset(pull);
    value.setConsumerOffset(consumer);
    return value;
  }

  /** 只统计目标 Topic，并正确区分 backlog 与 inflight。 */
  @Test
  public void computesTopicBacklogAndInflight() {
    ConsumeStats stats = new ConsumeStats();
    Map<MessageQueue, OffsetWrapper> table = new HashMap<>();
    table.put(new MessageQueue("target", "broker-a", 0), offset(100, 90, 80));
    table.put(new MessageQueue("target", "broker-a", 1), offset(100, 95, 85));
    table.put(new MessageQueue("other", "broker-a", 0), offset(1000, 1000, 1));
    stats.setOffsetTable(table);
    RocketMqBacklogSnapshot snapshot = DefaultRocketMqBacklogProvider.snapshot(stats, "target");
    assertEquals(35, snapshot.backlog());
    assertEquals(20, snapshot.inflight());
  }

  /** 位点短暂回拨不导出负数，避免破坏 Gauge 和告警语义。 */
  @Test
  public void clampsTemporaryOffsetRegressionToZero() {
    ConsumeStats stats = new ConsumeStats();
    Map<MessageQueue, OffsetWrapper> table = new HashMap<>();
    table.put(new MessageQueue("target", "broker-a", 0), offset(90, 80, 100));
    stats.setOffsetTable(table);
    RocketMqBacklogSnapshot snapshot = DefaultRocketMqBacklogProvider.snapshot(stats, "target");
    assertEquals(0, snapshot.backlog());
    assertEquals(0, snapshot.inflight());
  }

  /** Admin 返回中没有目标 Topic 时必须失败，不能把配置错误伪装成零积压。 */
  @Test(expected = IllegalStateException.class)
  public void missingTopicQueuesAreRejected() {
    ConsumeStats stats = new ConsumeStats();
    Map<MessageQueue, OffsetWrapper> table = new HashMap<>();
    table.put(new MessageQueue("other", "broker-a", 0), offset(10, 10, 0));
    stats.setOffsetTable(table);
    DefaultRocketMqBacklogProvider.snapshot(stats, "target");
  }

  /** 空 Admin 结果直接失败，等待下一轮 stale 重试。 */
  @Test(expected = IllegalStateException.class)
  public void emptyConsumeStatsAreRejected() {
    DefaultRocketMqBacklogProvider.snapshot(new ConsumeStats(), "target");
  }
}

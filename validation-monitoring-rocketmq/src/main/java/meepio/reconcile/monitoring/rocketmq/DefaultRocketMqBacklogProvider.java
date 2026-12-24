package meepio.reconcile.monitoring.rocketmq;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.admin.ConsumeStats;
import org.apache.rocketmq.remoting.protocol.admin.OffsetWrapper;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;

/**
 * 基于 RocketMQ Admin API 的默认位点差采集器。
 *
 * <p>Admin 客户端按 NameServer 地址懒启动：NameServer 暂不可用时本轮标记 stale，下一轮仍会重试；这避免
 *监控初始化失败阻断平台启动。所有网络访问只发生在监控线程。
 */
public final class DefaultRocketMqBacklogProvider implements RocketMqBacklogProvider {
  /** 本 Provider 允许访问的固定 NameServer 集合，来自启动期通道配置。 */
  private final Set<String> namesrvAddrs = new LinkedHashSet<String>();
  /** 已成功启动的 Admin 客户端；key 为 NameServer 地址。 */
  private final Map<String, DefaultMQAdminExt> admins =
      new ConcurrentHashMap<String, DefaultMQAdminExt>();
  /** Admin 实例名序号，避免多 NameServer 客户端重名。 */
  private final AtomicInteger instanceSequence = new AtomicInteger();
  /** 防止关闭后继续懒启动网络客户端。 */
  private final AtomicBoolean closed = new AtomicBoolean();

  /** 保存并校验固定通道集合，不在构造期建立网络连接。 */
  public DefaultRocketMqBacklogProvider(Collection<RocketMqConsumerChannel> channels) {
    if (channels == null || channels.isEmpty())
      throw new IllegalArgumentException("RocketMQ channels required");
    for (RocketMqConsumerChannel channel : channels) {
      channel.validate();
      namesrvAddrs.add(channel.namesrvAddr());
    }
  }

  /** 查询固定消费组并按 Topic 过滤队列位点；未匹配队列视为配置或路由错误。 */
  @Override
  public RocketMqBacklogSnapshot snapshot(RocketMqConsumerChannel channel) throws Exception {
    if (closed.get()) throw new IllegalStateException("RocketMQ provider closed");
    channel.validate();
    if (!namesrvAddrs.contains(channel.namesrvAddr()))
      throw new IllegalStateException("RocketMQ nameserver not configured");
    ConsumeStats stats = adminFor(channel.namesrvAddr()).examineConsumeStats(channel.group());
    return snapshot(stats, channel.topic());
  }

  /** 从 RocketMQ ConsumeStats 中计算单个 Topic 的 backlog 和 inflight。 */
  public static RocketMqBacklogSnapshot snapshot(ConsumeStats stats, String topic) {
    if (stats == null || stats.getOffsetTable() == null || stats.getOffsetTable().isEmpty())
      throw new IllegalStateException("RocketMQ consume stats unavailable");
    long backlog = 0;
    long inflight = 0;
    boolean matched = false;
    for (Map.Entry<MessageQueue, OffsetWrapper> entry : stats.getOffsetTable().entrySet()) {
      MessageQueue queue = entry.getKey();
      OffsetWrapper offset = entry.getValue();
      if (queue == null || offset == null || !topic.equals(queue.getTopic())) continue;
      matched = true;
      backlog += Math.max(0, offset.getBrokerOffset() - offset.getConsumerOffset());
      inflight += Math.max(0, offset.getPullOffset() - offset.getConsumerOffset());
    }
    if (!matched) throw new IllegalStateException("RocketMQ topic queues unavailable");
    return new RocketMqBacklogSnapshot(backlog, inflight);
  }

  /** 获取或懒启动指定 NameServer 的 Admin 客户端；启动失败时回收新客户端并抛出原异常。 */
  private DefaultMQAdminExt adminFor(String namesrvAddr) throws Exception {
    DefaultMQAdminExt existing = admins.get(namesrvAddr);
    if (existing != null) return existing;
    DefaultMQAdminExt admin = new DefaultMQAdminExt();
    try {
      admin.setNamesrvAddr(namesrvAddr);
      admin.setInstanceName("reconcile-backlog-" + instanceSequence.incrementAndGet());
      admin.start();
      DefaultMQAdminExt raced = admins.putIfAbsent(namesrvAddr, admin);
      if (raced != null) {
        admin.shutdown();
        return raced;
      }
      return admin;
    } catch (Exception failure) {
      try {
        admin.shutdown();
      } catch (RuntimeException ignored) {
        // 关闭失败不能掩盖原始连接错误。
      }
      throw failure;
    }
  }

  /** 关闭已启动的 Admin 客户端；重复关闭是空操作。 */
  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) return;
    for (DefaultMQAdminExt admin : admins.values()) {
      try {
        admin.shutdown();
      } catch (RuntimeException ignored) {
        // 监控资源释放失败不阻止其他客户端释放。
      }
    }
    admins.clear();
  }
}

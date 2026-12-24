package meepio.reconcile.rocketmq.server.config;

import java.util.Arrays;
import java.util.List;
import meepio.reconcile.rocketmq.server.consumer.RocketMqPlatformListener;
import meepio.reconcile.rocketmq.server.schedule.DefaultRocketMqScheduledMessageSender;
import meepio.reconcile.rocketmq.server.schedule.RocketMqScheduleListener;
import meepio.reconcile.rocketmq.server.schedule.RocketMqScheduleTransport;
import meepio.reconcile.monitoring.rocketmq.DefaultRocketMqBacklogProvider;
import meepio.reconcile.monitoring.rocketmq.RocketMqBacklogMonitor;
import meepio.reconcile.monitoring.rocketmq.RocketMqConsumerChannel;
import meepio.reconcile.server.monitoring.PlatformMetrics;
import meepio.reconcile.server.config.ValidationServerProperties;
import meepio.reconcile.server.schedule.PlatformScheduleTransport;
import meepio.reconcile.server.schedule.PlatformWorker;
import meepio.reconcile.server.schedule.SchedulingMode;
import meepio.reconcile.server.service.ValidationService;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.context.annotation.*;

/** 普通 Spring 与 Boot 共用装配；生产者、证据消费者与调度消费者随容器管理生命周期。 */
@Configuration
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="validation.server.tenancy.enabled",havingValue="false",matchIfMissing=true)
public class RocketMqServerConfiguration {
  /** 启动发送端并设置有限确认预算；NameServer/Broker 必须由部署环境提供。 */
  @Bean(destroyMethod = "shutdown")
  public DefaultMQProducer platformRocketMqProducer(
      RocketMqServerOptions options, ValidationServerProperties server) throws Exception {
    options.validate();
    if (server.getSchedulingMode() != SchedulingMode.ROCKETMQ)
      throw new IllegalStateException("RocketMQ application requires ROCKETMQ scheduling mode");
    DefaultMQProducer producer = new DefaultMQProducer(options.getProducerGroup());
    producer.setNamesrvAddr(options.getNamesrvAddr());
    producer.setSendMsgTimeout(options.getSendTimeoutMs());
    try {
      producer.start();
      return producer;
    } catch (Exception failure) {
      producer.shutdown();
      throw failure;
    }
  }
  /** 为平台持久调度队列提供普通消息和时间戳延迟消息传输。 */
  @Bean
  public PlatformScheduleTransport platformScheduleTransport(
      DefaultMQProducer producer, RocketMqServerOptions options) {
    return new RocketMqScheduleTransport(
        new DefaultRocketMqScheduledMessageSender(
            producer,
            options.getSendTimeoutMs(),
            options.getMaxDelayMs(),
            System::currentTimeMillis),
        options.getDispatchTopic(),
        options.getDeadlineTopic(),
        options.getPlatformSecret());
  }
  /** 采集消息在平台事务落库后才 ACK；失败由 RocketMQ 重试。 */
  @Bean(destroyMethod = "shutdown")
  public DefaultMQPushConsumer platformEvidenceConsumer(
      ValidationService service, RocketMqServerOptions options) throws Exception {
    return consumer(
        options.getEvidenceGroup(),
        options,
        new RocketMqPlatformListener(
            service, options.getProducerSecrets(), RocketMqPlatformListener.Kind.EVIDENCE),
        options.getEvidenceTopic());
  }
  /** 普通调度与延迟检查共用内部签名协议，消费调用平台幂等入口。 */
  @Bean(destroyMethod = "shutdown")
  public DefaultMQPushConsumer platformScheduleConsumer(
      PlatformWorker worker, RocketMqServerOptions options) throws Exception {
    if (worker == null) throw new IllegalArgumentException("Platform worker required");
    return consumer(
        options.getScheduleGroup(),
        options,
        new RocketMqScheduleListener(worker, options.getPlatformSecret()),
        options.getDispatchTopic(),
        options.getDeadlineTopic());
  }
  /** 低频采集平台三个内部消费通道的位点差；网络失败只标记 stale，不影响业务消费。 */
  @Bean(destroyMethod = "close")
  public RocketMqBacklogMonitor platformRocketMqBacklogMonitor(
      PlatformMetrics metrics, RocketMqServerOptions options) {
    options.validate();
    if (!options.isBacklogMonitorEnabled() || metrics == null || metrics.registry() == null)
      return RocketMqBacklogMonitor.disabled();
    List<RocketMqConsumerChannel> channels =
        Arrays.asList(
            new RocketMqConsumerChannel(
                "platform",
                "EVIDENCE",
                options.getEvidenceTopic(),
                options.getEvidenceGroup(),
                options.getNamesrvAddr()),
            new RocketMqConsumerChannel(
                "platform",
                "DISPATCH",
                options.getDispatchTopic(),
                options.getScheduleGroup(),
                options.getNamesrvAddr()),
            new RocketMqConsumerChannel(
                "platform",
                "DEADLINE",
                options.getDeadlineTopic(),
                options.getScheduleGroup(),
                options.getNamesrvAddr()));
    return RocketMqBacklogMonitor.start(
        metrics.registry(),
        channels,
        new DefaultRocketMqBacklogProvider(channels),
        options.getBacklogMonitorIntervalMs(),
        System::currentTimeMillis);
  }
  /** 配置统一重试、单条批次和受限线程数；首次启动从可用最早消息开始，避免跳过历史积压。 */
  private DefaultMQPushConsumer consumer(
      String group,
      RocketMqServerOptions options,
      MessageListenerConcurrently listener,
      String... topics)
      throws Exception {
    options.validate();
    DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group);
    consumer.setNamesrvAddr(options.getNamesrvAddr());
    consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
    consumer.setConsumeThreadMin(options.getConsumeThreadMin());
    consumer.setConsumeThreadMax(options.getConsumeThreadMax());
    consumer.setMaxReconsumeTimes(options.getMaxReconsumeTimes());
    consumer.setConsumeMessageBatchMaxSize(1);
    consumer.registerMessageListener(listener);
    try {
      for (String topic : topics) consumer.subscribe(topic, "*");
      consumer.start();
      return consumer;
    } catch (Exception failure) {
      consumer.shutdown();
      throw failure;
    }
  }
}

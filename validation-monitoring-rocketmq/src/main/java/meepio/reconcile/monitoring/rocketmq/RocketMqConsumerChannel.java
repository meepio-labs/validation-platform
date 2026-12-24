package meepio.reconcile.monitoring.rocketmq;

import java.util.Objects;

/**
 * RocketMQ 消费通道的启动期固定描述。
 *
 * <p>一个对象代表“某个租户在某个逻辑通道上消费哪个 Topic”。所有字段只能来自部署配置，不能来自消息内容，
 *避免运行期生成高基数监控标签。
 */
public final class RocketMqConsumerChannel {
  /** 租户标识；单租户部署使用 platform，多租户部署使用可信租户 ID。 */
  private final String tenant;
  /** 逻辑通道名，例如 EVIDENCE、DISPATCH、DEADLINE、SOURCE。 */
  private final String channel;
  /** 精确监控的 Topic。 */
  private final String topic;
  /** 精确监控的消费组。 */
  private final String group;
  /** 该通道使用的 RocketMQ NameServer 地址。 */
  private final String namesrvAddr;

  /** 创建并校验固定消费通道；重复或空配置在启动期直接失败。 */
  public RocketMqConsumerChannel(
      String tenant, String channel, String topic, String group, String namesrvAddr) {
    this.tenant = tenant;
    this.channel = channel;
    this.topic = topic;
    this.group = group;
    this.namesrvAddr = namesrvAddr;
    validate();
  }

  /** 返回固定租户标签。 */
  public String tenant() {
    return tenant;
  }

  /** 返回固定逻辑通道标签。 */
  public String channel() {
    return channel;
  }

  /** 返回固定 Topic 标签。 */
  public String topic() {
    return topic;
  }

  /** 返回固定消费组标签。 */
  public String group() {
    return group;
  }

  /** 返回该通道使用的 NameServer 地址。 */
  public String namesrvAddr() {
    return namesrvAddr;
  }

  /** 生成内部去重键，避免同一租户同一逻辑通道被重复注册。 */
  public String metricKey() {
    return tenant + '\u0000' + channel;
  }

  /** 启动期校验固定标签和连接信息；非法值直接拒绝，不在指标中暴露原始异常。 */
  public void validate() {
    requireLabel(tenant, "tenant", 64);
    requireLabel(channel, "channel", 64);
    requireText(topic, "topic", 128);
    requireText(group, "group", 128);
    requireText(namesrvAddr, "namesrvAddr", 256);
  }

  /** 校验低基数标签，只允许字母、数字、下划线和短横线。 */
  private static void requireLabel(String value, String name, int maxLength) {
    requireText(value, name, maxLength);
    if (!value.matches("[A-Za-z][A-Za-z0-9_-]*"))
      throw new IllegalArgumentException("Invalid RocketMQ metric " + name + ": " + name);
  }

  /** 校验非空文本和最大长度，避免把空配置或超长值注册成指标标签。 */
  private static void requireText(String value, String name, int maxLength) {
    Objects.requireNonNull(value, "RocketMQ " + name + " required");
    if (value.trim().isEmpty() || value.length() > maxLength)
      throw new IllegalArgumentException("Invalid RocketMQ " + name + " length");
  }
}

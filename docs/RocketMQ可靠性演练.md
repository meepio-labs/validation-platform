# RocketMQ 可靠性演练

## 一、解决什么问题

RocketMQ 只解决消息传输，不自动保证“业务不丢、结果不重、故障可见”。平台必须在四个边界上做出明确行为：

| 边界 | 平台行为 |
|---|---|
| 发送确认 | 只有 `SEND_OK` 才算 Broker 接收；刷盘超时、副本异常都按失败处理 |
| 本地登记 | 采集入库与 `durable_work` 登记同事务；Broker 确认后本地更新失败时允许重发 |
| 消费确认 | 平台事务提交成功才返回 `CONSUME_SUCCESS`；失败返回 `RECONSUME_LATER` |
| 重复消息 | 事件、任务、报告和实例终态都有固定幂等键，重复投递不产生重复结论 |

```mermaid
flowchart TD
  A[业务证据入库] --> B[事务内登记 durable_work]
  B --> C[ROCKETMQ_OUTBOUND 待发项]
  C --> D{发送 Broker}
  D -->|SEND_OK| E{本地完成登记}
  D -->|失败或无确认| F[保留待发项并退避重试]
  E -->|成功| G[消息进入 Topic]
  E -->|进程崩溃| G
  F -->|预算耗尽| H[DEAD 死信页可见]
  G --> I[平台消费者验签]
  I -->|失败| J[RECONSUME_LATER]
  I -->|有效| K{平台事务处理}
  K -->|成功| L[CONSUME_SUCCESS]
  K -->|失败或未到执行时间| J
  J -->|超过消费次数| M[Broker 死信队列]
  L --> N[结果、看板和异常处理]
```

## 二、自动化演练覆盖

`RocketMqReliabilityDrillTest` 不连接真实 Broker，但使用真实 Apache 消息对象、真实签名协议、真实 H2 事务和平台消费入口，因此能稳定验证协议与数据库交界处的关键行为。CI 每次后端测试都会执行。

| 演练 | 故障窗口 | 通过标准 |
|---|---|---|
| Broker 确认后进程崩溃 | 消息已入 Broker，本地 `durable_work` 还没改成 `DONE` | 重发同一 `eventId`；消费者重复处理只保留一份任务报告 |
| Broker 不可用 | 发送一直没有 `SEND_OK` | 待发项按退避重试；预算耗尽进入 `DEAD`，不伪装已发送 |
| 毒消息 | 乱码、验签失败、消息键与事件号不一致 | 返回 `RECONSUME_LATER`，等待 Broker 重试或死信，绝不误确认 |
| 延迟消息提前到达 | `executeAt` 未到 | 返回重试，不把等待实例提前判成 `MISSING` |
| 到期消息重复投递 | 平台已记录 `MISSING`，ACK 前进程崩溃 | 重复消费保持 `MISSING`，结果流水不重复 |

本地执行：

```bash
env JAVA_HOME=/Library/Java/JavaVirtualMachines/zulu-8.jdk/Contents/Home \
  mvn -s config/maven-settings.xml \
  -pl validation-transport-rocketmq-server -am test
```

测试结果要求 `RocketMqReliabilityDrillTest` 4 个用例全部通过，且模块总计无失败。

## 三、真实 Broker 验收

自动化演练验证的是协议和平台事务边界；接入生产前还必须在独立测试环境使用真实 NameServer、Broker 和平台服务完成以下验收。演练只使用平台专用 Topic，不改业务数据源。

| 步骤 | 操作 | 验收 |
|---|---|---|
| 1 | 启动测试 MySQL、RocketMQ 和平台 RocketMQ 服务 | 消费者全部启动成功，无签名配置错误 |
| 2 | 向 evidence Topic 发送一条合法签名事件 | 平台落库，实例进入等待或终态，消费位点推进 |
| 3 | 使用同一 `eventId` 重发该事件 | 返回重复处理，不新增实例或结果 |
| 4 | 停止平台消费者后发送事件，再恢复消费者 | 恢复后处理积压消息，不跳过历史消息 |
| 5 | 发送乱码、错误签名、错误 Topic 的事件 | 消费重试后进入死信，平台无业务落库 |
| 6 | 关闭 Broker 或阻塞发送链路 | `MQ_SEND_RETRY` 上升；预算耗尽后 `MQ_SEND_DEAD` 上升，死信页可见 |
| 7 | 恢复 Broker 并在死信页补投 | 补投有审计记录，原消息正常进入平台 |
| 8 | 制造慢消费者或限制消费线程 | 处理速率下降但不丢失消息；容量恢复后积压下降 |

验收时同时观察四类指标：

| 指标 | 含义 |
|---|---|
| `reconcile_platform_work_total{event="MQ_SEND_RETRY"}` | 平台待发项进入重试 |
| `reconcile_platform_work_total{event="MQ_SEND_DEAD"}` | 发送预算耗尽，需要人工处理 |
| `reconcile_platform_work_total{event="MQ_CONSUME_RETRY"}` | 消费失败，等待 RocketMQ 重投 |
| Broker 消费组和死信队列积压 | 真实消息链路的最终积压状态 |

## 四、演练结论与边界

已验证的行为：发送确认、本地事务登记、有限重试、死信、消费重投、毒消息拒绝、提前到达重试、重复投递幂等。

仍需环境专项验证：真实 Broker 主备切换、磁盘满、NameServer 不可用、跨机房网络抖动、Broker 死信队列自动告警和长时间积压恢复。自动化测试不能替代这些生产环境演练，也不能证明容量上限。

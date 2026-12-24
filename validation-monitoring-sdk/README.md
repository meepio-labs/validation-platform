# SDK 指标导出模块

`validation-monitoring-sdk` 面向业务应用，把采集 SDK 进程内的投递与文件缓冲指标绑定到使用方已有的 Micrometer `MeterRegistry`。它不创建发送线程，不访问业务数据库，不落盘业务数据，也不把平台服务端指标混入业务应用。

## 依赖

```xml
<dependency>
  <groupId>meepio.reconcile</groupId>
  <artifactId>validation-monitoring-sdk</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

模块依赖 `validation-sdk`、`micrometer-core` 和普通 Spring `spring-context`，没有 Spring Boot 强依赖。

## 接入方式

Spring Boot 使用 `validation-spring-boot-starter` 时，只要业务容器中存在 `MeterRegistry`，SDK 指标装配条件即成立，无需额外配置。

普通 Spring 或 Spring MVC 在采集配置旁显式导入：

```java
@Configuration
@Import(SdkMetricsConfiguration.class)
public class AppMonitoringConfiguration {
}
```

也可以直接声明 Bean。传入的 `DeliveryMetrics` 必须与实际 Collector/Publisher 共享，不能手工构造一份孤立计数对象。

## 指标

| Prometheus 名称 | 标签 | 含义 |
|---|---|---|
| `reconcile_sdk_delivery_total` | `outcome` | 投递结果：queued、delivered、failed、fallback、capture_failed、dropped、caller_runs、synchronous、timed_out、transport_rejected、closed_rejected、snapshot_rejected、sampled_out |
| `reconcile_sdk_file_total` | `outcome` | 文件缓冲累计事件：persisted、recovered、acknowledged、retries、rejected、direct_queued、io_errors |
| `reconcile_sdk_file_current` | `state` | 当前状态：pending、quarantined、buffered_bytes、retained_files |

同一次采集事件可能经历多个阶段，例如先 queued 后 delivered，因此各 Counter 不能相加或互相扣减求事件总数。`file.current` 是 Gauge，会随文件确认和删除下降。业务进程重启后 Counter 从 0 开始，文件缓冲恢复的权威状态仍在本地缓冲文件中。

## 部署要求

Prometheus 需要为业务应用配置独立抓取目标，例如 `/actuator/prometheus`。这些指标来自业务应用进程，不是平台服务端 `/internal/prometheus`。Grafana 查询时按业务应用的 job 和 instance 区分来源；多租户业务不要将用户、单号、场景 ID 追加为指标标签。

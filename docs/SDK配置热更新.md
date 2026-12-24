# SDK 配置热更新

SDK 配置热更新用于缩短“平台发布”和“业务应用生效”之间的时间。平台发布新采集配置后，开启该能力的 Java Spring SDK 会定时调用 `/sdk/config` 拉取已发布产物，校验通过后原子替换当前采集配置，业务进程不需要重新部署。

该能力默认关闭。未开启时仍使用启动文件 `reconcile.json`；开启后，启动文件仍用于初始化组件，运行期由拉取到的发布产物驱动可热更新字段。

## 一、整体流程

```mermaid
flowchart LR
    A[平台发布场景] --> B[冻结已发布 reconcile.json]
    C[CollectionConfigRefresher 定时器] -->|POST /sdk/config| D[平台 HTTP 入口]
    D --> E{身份与租户授权}
    E -->|通过| F[按 appId 和 producer 合并已发布场景]
    E -->|拒绝| G[返回认证或权限错误]
    F --> H[返回配置、摘要和场景快照]
    H --> C
    C --> I{本地重新计算摘要}
    I -->|不一致| J[拒绝本次配置]
    I -->|一致| K[CollectionOptions.validate]
    K -->|失败| J
    K -->|通过| L{运行期不可变摘要}
    L -->|一致| M[原子更新 Collector 与 CaptureAdvisor]
    L -->|变更| N[标记 RESTART_REQUIRED]
    J --> O[保持旧配置并记录错误]
    N --> O
    M --> P[新 bindings/methods/scopes 生效]
    P --> Q[业务请求继续采集并上报]
```

刷新线程独立于业务线程。单次拉取失败、校验失败或需要重启的配置，都不会改变当前正在生效的采集配置。

## 二、Spring Boot 接入

在现有 starter 接入基础上增加配置：

```yaml
reconcile:
  enabled: true
  config: classpath:reconcile.json
  app-id: order-app
  producer: order-app
  config-refresh:
    enabled: true
    base-url: https://reconcile.example.internal
    token: ${RECONCILE_APP_TOKEN}
    interval-ms: 60000
    timeout-ms: 5000
    scene-ids: limit-check,risk-check
```

| 配置 | 默认值 | 说明 |
|---|---|---|
| `reconcile.config-refresh.enabled` | `false` | 开启后创建单线程定时刷新器 |
| `reconcile.config-refresh.base-url` | 无 | 平台 HTTP 基础地址，必填 |
| `reconcile.config-refresh.token` | 无 | 应用身份令牌，必填，由部署环境注入 |
| `reconcile.config-refresh.interval-ms` | `60000` | 距上次刷新结束的间隔，范围 60000～86400000 |
| `reconcile.config-refresh.timeout-ms` | `5000` | 单次 HTTP 拉取超时 |
| `reconcile.app-id` | 首个 binding 的 `appId` | 拉取哪个应用的配置 |
| `reconcile.producer` | `appId` | 多生产者应用必须填写实际生产者 |
| `reconcile.config-refresh.scene-ids` | 空 | 逗号分隔场景；为空表示拉取全部已发布场景，每次最多 50 个 |

`EvidenceTransport` 仍按原有通道接入。配置拉取和证据上报是两个通道；配置拉取失败不会关闭证据上报。

## 三、普通 Spring 接入

普通 Spring 导入 `CollectionConfiguration` 后会创建 `CollectionRuntime`。业务应用再显式声明刷新器：

```java
@Bean(initMethod = "start", destroyMethod = "stop")
public CollectionConfigRefresher collectionConfigRefresher(
        CollectionRuntime runtime,
        @Value("${reconcile.platform.url}") String baseUrl,
        @Value("${reconcile.app.token}") String token) {
    return new CollectionConfigRefresher(
            new HttpConfigPullTransport(new HttpJsonClient(baseUrl, token, 5000)),
            runtime,
            "order-app",
            "order-app",
            java.util.Arrays.asList("limit-check", "risk-check"),
            60000L);
}
```

刷新器只依赖 `ConfigPullTransport` 抽象。当前默认实现为 HTTP；后续增加 RPC 或注册发现配置通道时，业务侧替换该 Bean 即可，不需要改采集组件。

## 四、哪些配置可以热更新

| 分类 | 字段 | 热更新行为 |
|---|---|---|
| 采集点 | `bindings` | 允许。可新增、删除采集点，调整采样率、采集路径、关联模式和字段映射 |
| 方法映射 | `methods` | 允许。配置式 AOP 的新旧方法映射原子替换 |
| 公共作用域 | `scopes` | 允许。与 `methods` 作为同一份快照替换 |
| 投递运行参数 | `deliveryMode`、`workerThreads`、`queueCapacity`、重试和超时等 | 不允许。线程池、队列和发送器在启动时创建，需重启后生效 |
| 文件缓冲 | 文件目录、大小、封口时间、上传参数等 | 不允许。需重启后生效 |
| 快照边界 | 深度、字节上限等 | 不允许。需重启后生效 |
| 上下文通道 | `propagation` | 不允许。需重启后生效 |

`CollectionRuntime.apply` 会先完整校验新配置，再比较运行期不可变字段摘要。只有校验全部通过，才会同时替换 `Collector` 的绑定和 `CaptureAdvisor` 的方法/作用域映射；任何一步失败都保持旧配置，避免出现部分场景已更新、部分场景仍旧值的中间状态。

## 五、失败与降级行为

| 情况 | SDK 行为 |
|---|---|
| 平台不可达、认证失败或 HTTP 超时 | 保持旧配置，状态置为 `ERROR`，累计失败次数 |
| 返回 JSON 无法解析或结构校验失败 | 保持旧配置，状态置为 `ERROR` |
| 平台摘要与 SDK 本地重新计算摘要不一致 | 拒绝应用，保持旧配置，状态置为 `ERROR` |
| 新配置变更运行期不可变字段 | 保持旧配置，状态置为 `RESTART_REQUIRED` |
| 配置摘要与当前生效摘要相同 | 状态置为 `READY`，不重复替换运行对象 |

刷新器使用守护线程，不会因为单次异常终止后续调度；`stop` 只停止拉取，采集与上报组件继续使用当前配置。

## 六、权限与数据边界

- `/sdk/config` 只返回已发布产物，不返回草稿、脱敏样例和规则计划正文。
- APPLICATION 身份只能读取自己的应用配置，并且不能指定其他 `producer`。
- 平台管理员、租户管理员和运营角色可按应用数据读取权限拉取；只读 VIEWER 不允许调用该接口。
- 每次最多合并 50 个场景。为空时若应用已发布场景超过 50 个，接口要求显式指定 `sceneIds`。
- PAUSED、OFFLINE 场景按平台下载规则输出零采样采集点；热更新后可停止新增采集，但不能远程关闭发送线程池或回滚已在处理的事件。

## 七、状态查看与验收

刷新器提供 `refreshNow()` 供启动检查、运维接口或测试手动触发一次。`status()` 返回不可变快照：

| 字段 | 说明 |
|---|---|
| `state` | `READY`、`REFRESHING`、`ERROR`、`RESTART_REQUIRED`、`STOPPED` 之一 |
| `lastAttemptAt` / `lastSuccessAt` | 上次尝试 / 上次成功时间 |
| `currentDigest` | 当前本地生效配置摘要 |
| `serverRevision` | 最近成功响应中的最大场景发布序号 |
| `consecutiveFailures` | 连续失败次数 |
| `updateCount` | 成功发生配置替换的次数 |
| `lastError` | 最近错误分类，不包含令牌和完整网络地址 |

验收顺序：

1. 启动应用，确认初始 `reconcile.json` 可加载，`refreshNow()` 返回成功。
2. 在平台发布仅调整采样率或方法映射的新配置。
3. 等待一个周期或手动调用 `refreshNow()`，确认 `currentDigest` 与平台下载文件摘要一致、`updateCount` 增加。
4. 触发代理方法，在平台确认新配置下的采集事件和结果。
5. 再发布变更线程池的新配置，确认 SDK 保持旧配置并进入 `RESTART_REQUIRED`；按业务发布流程重启应用后生效。

## 八、当前边界

- 本能力覆盖 Java 普通 Spring、Spring MVC 和 Spring Boot SDK；Python、Go SDK 暂未接入。
- 定时拉取最小间隔为 60 秒，不提供服务端主动推送。
- SDK 状态当前由业务应用自查；平台端还没有 SDK 生效状态回执。
- 平台返回完整合并配置。请求中的 `currentDigest` 用于对齐本地状态，当前不作为服务端增量下载条件。

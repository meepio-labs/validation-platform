# 身份认证、角色权限与审批边界

## 现在已经具备什么

平台 HTTP 入口已经内置认证和两级授权：

- **认证**：支持静态令牌、SSO 网关可信头、部署方自定义 `AuthenticationProvider`。
- **路径级 RBAC**：`HttpAccessPolicy` 将每个入口归入上报、配置读取、配置写入、运营、导出、诊断等能力，未登记路径默认拒绝。
- **服务层授权**：`RoleAuthorization` 在业务服务内继续校验角色和 `principal == appId`，避免路径映射遗漏导致数据越权。
- **外部授权适配**：`AuthorizationProvider` 可在内置授权通过后调用公司权限服务，按员工、应用、场景和操作做细粒度决策；异常时失败关闭。
- **请求角色上下文**：`AuthenticatedRoleContext` 只在过滤器写入并清理，服务层不能信任请求参数、请求头或请求体里的角色。

角色与租户的关系如下：`ADMIN` 是平台部署级管理员；`TENANT_ADMIN`、`OPERATOR`、`VIEWER` 是租户内人员角色；`APPLICATION` 是业务应用身份。多租户模式下，租户由独立数据源、Topic 或协议入口隔离，角色只决定当前租户内能做什么，不跨租户放大权限。

## 角色权限矩阵

| 角色 | 可执行动作 | 禁止动作 |
|---|---|---|
| `ADMIN` | 配置管理、通知管理、结果导出、诊断、运营和补投 | 不绕过租户物理隔离 |
| `TENANT_ADMIN` | 所属租户内配置管理、通知管理、结果导出、诊断、运营和补投 | 跨租户访问数据 |
| `OPERATOR` | 查询结果和队列、处理差异、人工补投 | 保存/发布配置、导出全量结果 |
| `VIEWER` | 查询目录、结果和观测页面 | 配置变更、处理差异、补投 |
| `APPLICATION` | 上报证据、读取和处理自己 `appId` 的数据 | 进入配置、诊断、平台运营入口 |

路径级矩阵是入口兜底，数据级仍以服务层为准。例如 `VIEWER` 能进入观测接口，但只能查看授权租户或应用范围内的数据；`APPLICATION` 能查询案例，但服务层会校验来源和执行者，不能读取其他应用的数据。

## 认证模式

### 静态令牌模式

`validation.server.authentication.mode=STATIC_TOKEN` 适合独立部署和本机联调。令牌通过 `Authorization: Bearer <token>` 传入，长度至少 16 位，同一部署内必须唯一，比较使用常量时间算法。

```yaml
validation:
  server:
    authentication:
      mode: STATIC_TOKEN
      admin-tokens:
        platform-admin: replace-with-long-admin-token
      tenant-admin-tokens:
        tenant-admin: replace-with-long-tenant-token
      operator-tokens:
        operator: replace-with-long-operator-token
      viewer-tokens:
        viewer: replace-with-long-viewer-token
      application-tokens:
        trade-source: replace-with-long-application-token
```

不要把同一个令牌或同一个主体配置成多种角色。服务启动时会直接失败，避免静默获得冲突权限。

### SSO 网关可信头模式

`validation.server.authentication.mode=TRUSTED_HEADER` 适合 SSO 网关在边界完成登录后调用平台。网关必须删除外部请求携带的身份头，再注入以下四个头：

- 用户：`X-Reconcile-Auth-User`
- 角色：`X-Reconcile-Auth-Role`
- 时间戳：`X-Reconcile-Auth-Timestamp`
- 签名：`X-Reconcile-Auth-Signature`

签名为 `Base64(HMAC-SHA256(timestamp + "\n" + user + "\n" + role))`，密钥与平台共享且至少 32 字节。时间戳允许 Unix 秒或毫秒，默认允许 5 分钟时钟偏差，可在 1 秒到 10 分钟内配置。

```yaml
validation:
  server:
    authentication:
      mode: TRUSTED_HEADER
      trusted-header:
        user-header: X-Reconcile-Auth-User
        role-header: X-Reconcile-Auth-Role
        timestamp-header: X-Reconcile-Auth-Timestamp
        signature-header: X-Reconcile-Auth-Signature
        secret: ${VALIDATION_TRUSTED_HEADER_SECRET}
        max-skew-ms: 300000
```

该模式当前限制时间戳 freshness，不保存 nonce，因此不能单独用于公网直连；只能部署在会剥离身份头并添加签名的可信网关之后。

### 自定义认证提供者

`validation.server.authentication.mode=CUSTOM` 用于对接 OIDC、内部 SSO 或其他身份体系。部署方注册且只能注册一个 `AuthenticationProvider` Bean：

```java
@Bean
public AuthenticationProvider companyAuthenticationProvider() {
  return request -> {
    String authorization = request.getHeader("Authorization");
    if (authorization == null) {
      return null; // 没有凭据，过滤器返回401
    }
    CompanyIdentity identity = verifyWithCompanyIdentityService(authorization);
    return new AuthenticationResult(
        identity.getUser(),
        mapToPlatformRole(identity),
        "COMPANY_SSO");
  };
}
```

实现约定：

- 返回 `null` 表示当前请求没有可识别凭据。
- 返回 `AuthenticationResult` 表示认证成功。
- 抛出 `IllegalArgumentException` 表示凭据存在但校验失败，过滤器统一返回 401。
- `principal` 和 `role` 必须由服务端或可信网关得出，不能读取请求正文中的用户名或角色。
- 运行时需要查库或调用外部身份服务时，应把校验结果按凭据缓存，并设置短过期时间，避免每个请求都访问外部系统。

### 公司授权适配

平台认证解决“这个请求是谁”，平台 RBAC 解决“这个角色能不能进入这类入口”。公司权限体系需要继续判断“这个员工能不能操作这个应用或场景”时，启用外部授权模式：

```yaml
validation:
  server:
    authorization:
      mode: EXTERNAL
```

部署方注册且只能注册一个 `AuthorizationProvider` Bean：

```java
@Bean
public AuthorizationProvider companyAuthorizationProvider() {
  return request -> {
    // request.principal()、role()、authenticationType() 来自平台可信认证结果。
    // request.action() 是CONFIG_WRITE、OPERATE、INGEST等平台操作分类。
    // request.path()、queryString()和bodyText()可用于提取应用、场景等资源字段。
    CompanyDecision decision = companyPermissionService.check(
        request.principal(), request.action().name(), request.bodyText());
    return decision.isAllowed()
        ? AuthorizationDecision.allow()
        : AuthorizationDecision.deny(decision.getReason());
  };
}
```

实现约定：

- 平台先认证、校验POST、完成路径级RBAC和请求体大小限制，再调用外部授权。
- `principal` 和 `role` 只来自平台认证结果；请求体中的用户、角色、租户字段不能参与身份判断。
- 外部实现可以从请求体解析 `appId`、`sceneId` 等业务资源，但必须容忍资源字段为空的请求并按最小权限拒绝。
- 返回拒绝决策时平台统一返回403，不向客户端暴露拒绝原因。
- 返回null或抛出运行时异常时平台返回503并拒绝进入业务层，不能降级为放行。
- 外部授权模式下未登记到平台能力分类的路径会被拒绝，避免公司权限系统无法识别操作类型。
- `validation.server.authorization.mode=BUILTIN` 时不注册该Bean；注册后未切换为`EXTERNAL`会在启动时失败，避免误以为公司权限已生效。
- 列表类接口的公司资源过滤仍需在业务查询中继续收敛；本扩展点先保证变更、运营和查询入口的外部授权拦截。

## 请求处理顺序

```mermaid
flowchart TD
  A[HTTP请求] --> B[AuthenticationProvider认证]
  B -->|无凭据或校验失败| R1[401]
  B -->|成功| C[HttpAccessPolicy路径级RBAC]
  C -->|角色无权| R2[403]
  C -->|有权| D{是否POST}
  D -->|否| R3[405]
  D -->|是| E[2MB请求体缓存]
  E --> P{authorization.mode}
  P -->|BUILTIN| F[写入principal/role/认证方式]
  P -->|EXTERNAL| Q[AuthorizationProvider公司授权]
  Q -->|拒绝| R4[403]
  Q -->|异常或空决策| R5[503失败关闭]
  Q -->|允许| F
  F --> G[AuthenticatedRoleContext写入角色]
  G --> H[业务控制器]
  H --> I[RoleAuthorization服务层授权]
  I --> J[业务数据读取或变更]
  H --> K[finally清理角色上下文]
  J --> K
```

静态 GET 资源由服务端显式白名单放行；新增接口必须在 `HttpAccessPolicy.defaultPolicy()` 登记能力，默认拒绝策略会阻止其被旧角色意外访问。

## 与应用上报身份的关系

SDK、RPC 或消息通道上报仍使用应用凭据，并在平台内映射为 `APPLICATION` 角色。多租户模式下的身份映射流程是：

1. 请求或消息进入协议入口。
2. 协议入口校验应用凭据，得到可信 `principal`。
3. `TenantAuthenticationFilter` 按租户和应用绑定关系确认数据归属。
4. 服务层执行 `TenantContext` 与 `principal/appId` 校验。
5. 只有 `ADMIN`、`TENANT_ADMIN`、`OPERATOR`、`VIEWER` 可读取当前租户全部数据；`APPLICATION` 只能读取自己归属的数据。

## 发布审批

平台现在内置发布审批流，可独立完成申请、审批、撤销、拒绝和发布审计；也可切换为外部审批服务模式，用于对接公司统一审批流。

### 审批模式

```yaml
validation:
  server:
    approval:
      mode: BUILTIN
```

| 模式 | 行为 | 适用场景 |
|---|---|---|
| `AUTO` | 兼容旧配置：`required=false` 直接发布；`required=true` 要求提供 `PublishApprovalService` | 存量部署平滑迁移 |
| `DIRECT` | 管理员认证后直接发布，不产生审批单 | 本机联调或单人部署 |
| `BUILTIN` | 平台存储审批单，申请冻结快照，审批人批准后原子发布 | 独立部署、团队内部管控 |
| `EXTERNAL` | 强制使用部署方提供的 `PublishApprovalService` | 对接公司统一审批流 |

`BUILTIN` 模式下不能同时注册自定义 `PublishApprovalService`。启动守卫 `PublishApprovalModeGuard` 会在所有单例装配完成后检查容器；发现混用时应用启动失败，避免页面走内置审批、发布时却执行另一套外部规则。

### 内置审批流程

```mermaid
sequenceDiagram
    autonumber
    participant U as 申请人
    participant W as Vue工作台
    participant S as ManagedDesignService
    participant DB as 管理库
    participant A as 审批人

    U->>W: 保存草稿并完成试算
    W->>S: approvals/submit 携带expectedRevision
    S->>DB: 锁定场景，校验revision、试算和待审批单
    S->>DB: 冻结design_key、preview_json、content_digest
    S-->>W: 返回PENDING审批单
    A->>W: 查询审批单
    W->>S: approvals/decision
    alt APPROVE
        S->>DB: 校验申请人≠审批人、草稿快照一致、序号未变
        S->>DB: 同一事务更新APPROVED并发布冻结快照
        S->>DB: 写入scene_plan、发布指针、操作历史和published_at
    else REJECT
        S->>DB: 更新REJECTED，不发布
    else CANCEL
        S->>DB: 仅申请人可更新CANCELLED，不发布
    end
```

提交申请时保存的是不可变快照和完整试算结果，不是审批时的当前草稿。审批通过后只能发布该快照；申请后场景再次保存、复制、恢复或修改保留策略都会推进 `revision`，旧审批单无法发布新内容。

### 防绕过规则

- 提交、查询和决策均要求 `ADMIN` 或 `TENANT_ADMIN`，角色来自认证过滤器，不读取请求体。
- 申请人不能批准或拒绝自己的发布申请。
- 只有申请人可以撤销申请。
- 同一场景同一时间只允许一个 `PENDING` 审批单。
- 当前草稿与已发布内容完全一致时不能重复申请。
- `BUILTIN` 模式下 `publish` 直接发布接口返回 409，必须先提交审批。
- `BUILTIN` 模式下直接 `/scenes` 注册没有审批单键，会被发布校验器拒绝。
- 批准与发布在同一个数据库事务内执行；发布失败时审批状态一起回滚。

### HTTP接口

以下接口均为 POST，路径以 `/designer/scenes/` 开头：

| 路径 | 关键请求字段 | 结果 |
|---|---|---|
| `approvals/submit` | `appId`、`sceneId`、`expectedRevision`、`note` | `PENDING` 审批单 |
| `approvals/list` | 可选 `appId`、`sceneId`、`status`、`after`、`limit` | 审批单分页 |
| `approvals/decision` | `approvalKey`、`action`、`note` | 批准时返回发布后的场景视图 |

`action` 只允许 `APPROVE`、`REJECT`、`CANCEL`。审批状态为 `PENDING`、`APPROVED`、`REJECTED`、`CANCELLED`、`EXPIRED`。

### 存储

审批单存储在 `publish_approval` 表中，保存场景定位、申请时并发序号、冻结设计键、试算报告、内容摘要、申请人、审批人、说明和发布时间。已有库执行：

```text
validation-store/src/main/resources/migrations/publish-approval-mysql.sql
```

字段语义见 [数据库字段字典](数据库字段字典.md)。

### 对接公司审批流

公司统一审批流确定后使用 `EXTERNAL` 模式，由部署方实现 `PublishApprovalService`，在 `requireApproved` 中校验审批结论、审批单号、申请人、审批人和内容摘要。`publish_approval.external_ticket_id` 已预留外部审批单号，当前内置审批流不写入。SSO、授权服务和审批回调协议仍需按公司体系适配。

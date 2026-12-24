# 身份认证、角色权限与审批边界

## 现在已经具备什么

平台 HTTP 入口已经内置认证和两级授权：

- **认证**：支持静态令牌、SSO 网关可信头、部署方自定义 `AuthenticationProvider`。
- **路径级 RBAC**：`HttpAccessPolicy` 将每个入口归入上报、配置读取、配置写入、运营、导出、诊断等能力，未登记路径默认拒绝。
- **服务层授权**：`RoleAuthorization` 在业务服务内继续校验角色和 `principal == appId`，避免路径映射遗漏导致数据越权。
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
  E --> F[写入principal/role/认证方式]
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

## 审批仍是边界内能力

身份和入口 RBAC 已落地，发布审批仍未内置业务审批流。`ValidationServerProperties.Approval.required=true` 时，部署必须提供 `PublishApprovalService` 实现；未接入公司审批体系时不要开启该开关。审批通过后发布固定快照、记录操作者和审批单号的存储设计仍待外部审批接口明确后实现。

## 后续接入位置

- `ValidationServerConfiguration.platformAuthentication`：替换或扩展认证提供者。
- `HttpAccessPolicy.defaultPolicy()`：新增 HTTP 入口时登记路径能力。
- `RoleAuthorization`：新增业务服务时补齐服务层授权。
- `TenantAuthenticationFilter` 和租户注册表：扩展协议入口或租户身份映射。
- `PublishApprovalService`：对接外部审批结论和审批快照。

当前管理员令牌是本地联调凭据，识别为统一admin身份，不代表已具备用户登录、权限或审批能力。服务默认绑定127.0.0.1，实际以部署配置为准；对其他用户开放前需要完成上述接入。

## 已落地的入口角色隔离

平台HTTP入口已经把管理员令牌与业务应用令牌分开：`validation.server.authentication.admin-tokens` 只能进入配置发布、通知管理、运维操作等管理路径；`validation.server.authentication.application-tokens` 只能进入数据上报和授权查询路径。旧`validation.server.tokens`继续兼容，其中`admin`主体按管理员处理，其余主体按业务应用处理。

这是入口层兜底隔离，不能替代后续SSO与授权服务：当前人员身份仍是本地令牌，发布也没有真实审批结论。生产对外开放前必须完成OIDC登录、外部授权和审批服务接入。

## 接入位置

- `ValidationServerConfiguration.platformAuthentication`：接OIDC 身份提供方，并区分工作台人员会话和SDK/消息/RPC应用身份。两套工作台共享接入方式，人员页面移除令牌输入。
- `ManagedDesignService.admin`及其他管理、结果查询入口：改用授权服务判定；列表、详情、编辑、复制、下载和发布都校验操作及数据范围，身份来自可信服务端认证。
- `ManagedDesignService.publishInTransaction`：消费审批服务结论，发布申请对应的固定设计快照；保存审批流程单号、内容摘要及审计信息。具体存储方式待审批接口确定后设计。
- `ValidationService.registerSceneInTransaction`：直接`/scenes`、旧`/designer/publish`和管理`/designer/scenes/publish`最终均受同一审批授权约束。
- 审批服务回调或查询适配：后续明确可信校验、重复通知幂等、驳回/撤回、审批后配置变更及发布失败重试；当前不新增模拟回调接口。

## 后续发布流程

用户通过OIDC 身份提供方登录 → 授权服务检查 → 编辑草稿并试算 → 提交审批服务 → 审批通过 → 平台核对批准快照及生效基线 → 发布固定内容并记录真实操作者。

审批状态独立于场景运行状态；提交新配置不停止旧方案。修改已提交内容需重新审批，不能用旧审批结果发布新内容。业务侧采集配置仍需下载并加载，审批通过不代表SDK已更新。

## 实现边界

当前文档说明待接入的位置，不能作为已经具备人员登录和审批能力的证明。对接协议明确后再实施接入和联调。

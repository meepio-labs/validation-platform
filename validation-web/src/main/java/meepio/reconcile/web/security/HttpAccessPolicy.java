package meepio.reconcile.web.security;

import java.util.*;

/** 平台 HTTP 路径级 RBAC 策略；未知路径默认拒绝，避免新增接口无意扩大旧角色权限。 */
public final class HttpAccessPolicy {
  /** 平台路径的能力分类；分类只决定角色集合，不包含业务数据级授权。 */
  public enum Action {
    /** 业务数据上报与任务回报，具体数据侧仍由服务层校验。 */
    INGEST(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN, BearerAuthenticationFilter.Role.TENANT_ADMIN,
        BearerAuthenticationFilter.Role.OPERATOR, BearerAuthenticationFilter.Role.APPLICATION)),
    /** 应用可读取自己授权范围内的单条结果。 */
    BUSINESS_READ(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN, BearerAuthenticationFilter.Role.TENANT_ADMIN,
        BearerAuthenticationFilter.Role.OPERATOR, BearerAuthenticationFilter.Role.VIEWER,
        BearerAuthenticationFilter.Role.APPLICATION)),
    /** 配置读取和目录查询。 */
    CONFIG_READ(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN, BearerAuthenticationFilter.Role.TENANT_ADMIN,
        BearerAuthenticationFilter.Role.OPERATOR, BearerAuthenticationFilter.Role.VIEWER)),
    /** SDK运行期配置拉取；应用身份继续由服务层限制在自己的应用和生产者。 */
    SDK_CONFIG_READ(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN, BearerAuthenticationFilter.Role.TENANT_ADMIN,
        BearerAuthenticationFilter.Role.OPERATOR, BearerAuthenticationFilter.Role.APPLICATION)),
    /** 配置保存、发布和恢复等管理变更。 */
    CONFIG_WRITE(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN,
        BearerAuthenticationFilter.Role.TENANT_ADMIN)),
    /** 差异处理和人工补投等运营动作。 */
    OPERATE(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN, BearerAuthenticationFilter.Role.TENANT_ADMIN,
        BearerAuthenticationFilter.Role.OPERATOR)),
    /** 全量结果导出。 */
    RESULT_EXPORT(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN,
        BearerAuthenticationFilter.Role.TENANT_ADMIN)),
    /** 平台诊断信息。 */
    DIAGNOSTIC(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN,
        BearerAuthenticationFilter.Role.TENANT_ADMIN)),
    /** 租户内部工作队列查看。 */
    WORK_READ(EnumSet.of(BearerAuthenticationFilter.Role.ADMIN, BearerAuthenticationFilter.Role.TENANT_ADMIN,
        BearerAuthenticationFilter.Role.OPERATOR)),
    /** 观测查询；服务层继续按 appId 和 principal 做数据过滤。 */
    OBSERVABILITY(EnumSet.allOf(BearerAuthenticationFilter.Role.class));

    /** 允许访问该动作的角色。 */
    private final Set<BearerAuthenticationFilter.Role> roles;

    Action(Set<BearerAuthenticationFilter.Role> roles) {
      this.roles = Collections.unmodifiableSet(EnumSet.copyOf(roles));
    }

    /** 判断角色是否具备该路径能力；外部授权前仍必须先通过本内置判定。 */
    public boolean allows(BearerAuthenticationFilter.Role role) {
      return roles.contains(role);
    }
  }

  /** 精确路径到动作的映射，优先级高于前缀。 */
  private final Map<String, Action> exact = new LinkedHashMap<>();
  /** 路径前缀到动作的映射。 */
  private final List<Map.Entry<String, Action>> prefixes = new ArrayList<>();
  /** 是否允许未登记路径；仅兼容旧过滤器构造，新平台装配使用默认拒绝。 */
  private final boolean allowUnknownPaths;

  /** 内部构建策略；通过静态工厂暴露默认策略。 */
  private HttpAccessPolicy(boolean allowUnknownPaths) {
    this.allowUnknownPaths = allowUnknownPaths;
  }

  /** 创建平台默认最小权限策略。 */
  public static HttpAccessPolicy defaultPolicy() {
    HttpAccessPolicy policy = new HttpAccessPolicy(false);
    policy.exact("/cases/open", Action.INGEST);
    policy.exact("/evidence", Action.INGEST);
    policy.exact("/evidence/batch", Action.INGEST);
    policy.exact("/reports", Action.INGEST);
    policy.exact("/cases", Action.BUSINESS_READ);
    policy.exact("/findings", Action.BUSINESS_READ);
    policy.exact("/findings/handle", Action.OPERATE);
    policy.exact("/scenes", Action.CONFIG_WRITE);
    policy.exact("/designer/catalog", Action.CONFIG_READ);
    policy.exact("/sdk/config", Action.SDK_CONFIG_READ);
    policy.exact("/designer/preview", Action.CONFIG_READ);
    policy.exact("/designer/publish", Action.CONFIG_WRITE);
    for (String path : Arrays.asList(
        "/designer/scenes/list", "/designer/scenes/get", "/designer/scenes/history",
        "/designer/scenes/historical", "/designer/scenes/download", "/designer/scenes/plan",
        "/designer/scenes/lifecycle/get", "/designer/scenes/approvals/list"))
      policy.exact(path, Action.CONFIG_READ);
    for (String path : Arrays.asList(
        "/designer/scenes/save", "/designer/scenes/copy", "/designer/scenes/state",
        "/designer/scenes/restore", "/designer/scenes/publish",
        "/designer/scenes/lifecycle/save", "/designer/scenes/approvals/submit",
        "/designer/scenes/approvals/decision"))
      policy.exact(path, Action.CONFIG_WRITE);
    for (String path : Arrays.asList(
        "/notifications/catalog", "/notifications/subscriptions", "/notifications/list",
        "/notifications/detail"))
      policy.exact(path, Action.CONFIG_READ);
    policy.exact("/notifications/save", Action.CONFIG_WRITE);
    policy.exact("/operators", Action.CONFIG_READ);
    policy.exact("/outcomes", Action.RESULT_EXPORT);
    policy.exact("/metrics", Action.DIAGNOSTIC);
    policy.exact("/operations/work/list", Action.WORK_READ);
    policy.exact("/operations/work/detail", Action.WORK_READ);
    policy.exact("/operations/work/history", Action.WORK_READ);
    policy.exact("/operations/work/retry", Action.OPERATE);
    policy.prefix("/observability/", Action.OBSERVABILITY);
    return policy;
  }

  /** 兼容旧 adminOnlyPaths 构造：指定路径仅管理员，其余路径保持旧授权行为。 */
  public static HttpAccessPolicy legacy(Collection<String> adminOnlyPaths) {
    HttpAccessPolicy policy = new HttpAccessPolicy(true);
    policy.exact("/cases/open", Action.INGEST);
    policy.exact("/evidence", Action.INGEST);
    policy.exact("/evidence/batch", Action.INGEST);
    policy.exact("/reports", Action.INGEST);
    policy.exact("/cases", Action.BUSINESS_READ);
    policy.exact("/findings", Action.BUSINESS_READ);
    for (String path : adminOnlyPaths) {
      if (path == null || path.isEmpty() || !path.startsWith("/"))
        throw new IllegalArgumentException("Admin-only paths must be non-empty absolute paths");
      if (path.endsWith("/")) policy.prefix(path, Action.DIAGNOSTIC);
      else policy.exact(path, Action.DIAGNOSTIC);
    }
    return policy;
  }

  /** 查询路径对应的平台能力分类；未登记路径返回null，由调用方按默认拒绝处理。 */
  public Action action(String path) {
    if (path == null || !path.startsWith("/")) return null;
    Action action = exact.get(path);
    if (action == null) {
      for (Map.Entry<String, Action> entry : prefixes) {
        if (path.startsWith(entry.getKey())) {
          action = entry.getValue();
          break;
        }
      }
    }
    return action;
  }

  /** 判断角色是否可访问路径；本方法只处理路径能力，不做数据级过滤。 */
  public boolean allows(BearerAuthenticationFilter.Role role, String path) {
    Action action = action(path);
    return action != null ? action.allows(role) : allowUnknownPaths;
  }

  /** 登记精确路径。 */
  private void exact(String path, Action action) {
    exact.put(path, action);
  }

  /** 登记路径前缀。 */
  private void prefix(String path, Action action) {
    prefixes.add(new AbstractMap.SimpleImmutableEntry<>(path, action));
  }
}

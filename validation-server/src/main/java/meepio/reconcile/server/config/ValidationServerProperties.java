package meepio.reconcile.server.config;

import meepio.reconcile.server.schedule.SchedulingMode;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 平台部署参数。配置数据源、身份令牌和可选远程执行器凭据。 */
@ConfigurationProperties(prefix = "validation.server")
public class ValidationServerProperties {
  /** 平台队列领取、并行度和成功工作保留策略；不影响采集 SDK。 */
  private meepio.reconcile.server.schedule.WorkSchedulingOptions workScheduling =
      new meepio.reconcile.server.schedule.WorkSchedulingOptions();
  /** Spring 绑定前缀 validation.server.work-scheduling。 */
  public meepio.reconcile.server.schedule.WorkSchedulingOptions getWorkScheduling() {
    return workScheduling;
  }
  /** 替换部署配置，实际值在 Worker 装配时复制校验。 */
  public void setWorkScheduling(meepio.reconcile.server.schedule.WorkSchedulingOptions value) {
    workScheduling = java.util.Objects.requireNonNull(value);
  }

  /** 平台队列统一重试预算；不影响业务 SDK 或 Broker 的消费者重试参数。 */
  private WorkRetry workRetry = new WorkRetry();
  /** Spring 属性绑定入口，前缀 validation.server.work-retry。 */
  public WorkRetry getWorkRetry() {
    return workRetry;
  }
  /** 替换重试部署配置。 */
  public void setWorkRetry(WorkRetry value) {
    this.workRetry = java.util.Objects.requireNonNull(value);
  }

  /** 异常处理闭环策略；默认关闭后台催办线程，只保留接口能力。 */
  private FindingWorkflow findingWorkflow = new FindingWorkflow();

  /** Spring 属性绑定入口，前缀 validation.server.finding-workflow。 */
  public FindingWorkflow getFindingWorkflow() {
    return findingWorkflow;
  }

  /** 替换异常处理闭环策略。 */
  public void setFindingWorkflow(FindingWorkflow value) {
    this.findingWorkflow = java.util.Objects.requireNonNull(value);
  }

  /** 可绑定的异常催办策略；数值在启动时校验，运行期不热切换。 */
  public static class FindingWorkflow {
    /** 是否启动异常催办后台线程；关闭时到期任务仍在持久队列中等待。 */
    private boolean enabled = false;
    /** 后台轮询间隔，单位毫秒。 */
    private long pollMs = 1000L;
    /** 单轮最多领取的催办任务数，避免单租户长期占用线程。 */
    private int batchSize = 100;
    /** 催办任务租约时长，单位毫秒；超时后由其他实例重新领取。 */
    private long leaseMs = 60000L;
    /** 两次自动催办的最小间隔，单位毫秒。 */
    private long reminderIntervalMs = 3600000L;
    /** 单个异常最多自动催办次数；手动催办不受该值限制。 */
    private int maxReminders = 3;

    /** 读取催办线程开关。 */
    public boolean getEnabled() {
      return enabled;
    }

    /** 配置催办线程开关。 */
    public void setEnabled(boolean value) {
      this.enabled = value;
    }

    /** 读取轮询间隔。 */
    public long getPollMs() {
      return pollMs;
    }

    /** 配置轮询间隔，必须为正数。 */
    public void setPollMs(long value) {
      this.pollMs = value;
    }

    /** 读取单轮任务数。 */
    public int getBatchSize() {
      return batchSize;
    }

    /** 配置单轮任务数。 */
    public void setBatchSize(int value) {
      this.batchSize = value;
    }

    /** 读取任务租约时长。 */
    public long getLeaseMs() {
      return leaseMs;
    }

    /** 配置任务租约时长。 */
    public void setLeaseMs(long value) {
      this.leaseMs = value;
    }

    /** 读取自动催办间隔。 */
    public long getReminderIntervalMs() {
      return reminderIntervalMs;
    }

    /** 配置自动催办间隔。 */
    public void setReminderIntervalMs(long value) {
      this.reminderIntervalMs = value;
    }

    /** 读取最大自动催办次数。 */
    public int getMaxReminders() {
      return maxReminders;
    }

    /** 配置最大自动催办次数。 */
    public void setMaxReminders(int value) {
      this.maxReminders = value;
    }

    /** 启动时校验并冻结策略，非法配置直接失败。 */
    public FindingWorkflow validated() {
      if (pollMs < 100 || batchSize < 1 || batchSize > 1000 || leaseMs < 1000
          || reminderIntervalMs < 60000 || maxReminders < 1 || maxReminders > 100) {
        throw new IllegalArgumentException("Invalid finding workflow configuration");
      }
      return this;
    }
  }

  /** 可绑定部署参数，实际 Worker 只持有校验后的不可变策略。 */
  public static class WorkRetry {
    /** 一轮自动执行次数，含首次。 */
    private int maxAttempts = 20;
    /** 首次退避毫秒。 */
    private long initialDelayMs = 500;
    /** 最大退避毫秒。 */
    private long maxDelayMs = 10000;
    /** 读取一轮次数上限。 */
    public int getMaxAttempts() {
      return maxAttempts;
    }
    /** 设置一轮次数上限。 */
    public void setMaxAttempts(int value) {
      maxAttempts = value;
    }
    /** 读取首次退避时间。 */
    public long getInitialDelayMs() {
      return initialDelayMs;
    }
    /** 设置首次退避时间。 */
    public void setInitialDelayMs(long value) {
      initialDelayMs = value;
    }
    /** 读取退避上限。 */
    public long getMaxDelayMs() {
      return maxDelayMs;
    }
    /** 设置退避上限。 */
    public void setMaxDelayMs(long value) {
      maxDelayMs = value;
    }
    /** 启动时验证并冻结，覆盖 MYSQL 与 ROCKETMQ 的平台待发队列。 */
    public meepio.reconcile.server.schedule.WorkRetryPolicy toPolicy() {
      return new meepio.reconcile.server.schedule.WorkRetryPolicy(
          maxAttempts, initialDelayMs, maxDelayMs);
    }
  }

  /** 平台内部调度模式，默认 MYSQL；ROCKETMQ 需显式注册发送适配器及消费监听器。 */
  private SchedulingMode schedulingMode = SchedulingMode.MYSQL;

  /** 获取任务登记和执行共同使用的调度模式。 */
  public SchedulingMode getSchedulingMode() {
    return schedulingMode;
  }

  /** 设置调度模式；空值在服务构造时拒绝。 */
  public void setSchedulingMode(SchedulingMode value) {
    this.schedulingMode = value;
  }

  /** 数据源 JDBC 连接串；H2 默认值仅用于本地演示，生产配置 MySQL。 */
  private String jdbcUrl = "jdbc:h2:./data/platform";

  /** 获取数据源 JDBC 连接串；H2 默认值仅用于本地演示，生产配置 MySQL。 */
  public String getJdbcUrl() {
    return jdbcUrl;
  }

  /** 配置数据源 JDBC 连接串；H2 默认值仅用于本地演示，生产配置 MySQL。 */
  public void setJdbcUrl(String value) {
    this.jdbcUrl = value;
  }

  /** 数据库连接用户名，按部署配置注入。 */
  private String dbUser = "sa";

  /** 获取数据库连接用户名，按部署配置注入。 */
  public String getDbUser() {
    return dbUser;
  }

  /** 配置数据库连接用户名，按部署配置注入。 */
  public void setDbUser(String value) {
    this.dbUser = value;
  }

  /** 数据库连接密码，不记录日志，生产由密钥配置注入。 */
  private String dbPassword = "";

  /** 获取数据库连接密码，不记录日志，生产由密钥配置注入。 */
  public String getDbPassword() {
    return dbPassword;
  }

  /** 配置数据库连接密码，不记录日志，生产由密钥配置注入。 */
  public void setDbPassword(String value) {
    this.dbPassword = value;
  }

  /** 本地初始化 DDL 资源路径；生产通过独立迁移执行建表。 */
  private String schema = "/schema.sql";

  /** 获取本地初始化 DDL 资源路径；生产通过独立迁移执行建表。 */
  public String getSchema() {
    return schema;
  }

  /** 配置本地初始化 DDL 资源路径；生产通过独立迁移执行建表。 */
  public void setSchema(String value) {
    this.schema = value;
  }

  /** 是否自动执行初始化 DDL；生产默认应显式关闭并走迁移流程。 */
  private boolean initializeSchema = true;

  /** 获取是否自动执行初始化 DDL；生产默认应显式关闭并走迁移流程。 */
  public boolean getInitializeSchema() {
    return initializeSchema;
  }

  /** 配置是否自动执行初始化 DDL；生产默认应显式关闭并走迁移流程。 */
  public void setInitializeSchema(boolean value) {
    this.initializeSchema = value;
  }

  /** 认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  private Map<String, String> tokens = new LinkedHashMap<>();

  /** 获取认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  public Map<String, String> getTokens() {
    return tokens;
  }

  /** 配置认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  public void setTokens(Map<String, String> value) {
    this.tokens = value;
  }

  /** 外部执行器引用到调用令牌映射；平台内置规则不需要此项。 */
  private Map<String, String> executorTokens = new LinkedHashMap<>();

  /** 获取外部执行器引用到调用令牌映射；平台内置规则不需要此项。 */
  public Map<String, String> getExecutorTokens() {
    return executorTokens;
  }

  /** 配置外部执行器引用到调用令牌映射；平台内置规则不需要此项。 */
  public void setExecutorTokens(Map<String, String> value) {
    this.executorTokens = value;
  }
  /** 发布审批配置；默认仅本地联调直接发布，生产可强制要求外部审批服务。 */
  private final Approval approval = new Approval();

  /** 获取发布审批配置，用于装配发布入口的审批扩展点。 */
  public Approval getApproval() {
    return approval;
  }

  /** 平台发布审批配置。required=true时必须提供PublishApprovalService实现。 */
  public static class Approval {
    /** 审批模式；AUTO保留旧required语义，BUILTIN启用平台内置审批流。 */
    private ApprovalMode mode = ApprovalMode.AUTO;

    /** 是否强制发布审批；true且未接审批服务时发布返回503。 */
    private boolean required = false;

    /** 获取审批模式。 */
    public ApprovalMode getMode() {
      return mode;
    }

    /** 配置审批模式；AUTO按required兼容旧行为。 */
    public void setMode(ApprovalMode value) {
      this.mode = value == null ? ApprovalMode.AUTO : value;
    }

    /** 获取是否强制发布审批。 */
    public boolean isRequired() {
      return required;
    }

    /** 配置是否强制发布审批。 */
    public void setRequired(boolean value) {
      this.required = value;
    }
  }

  /** 发布审批模式；内置审批用于独立部署，外部模式由公司审批流实现。 */
  public enum ApprovalMode {
    /** AUTO按required兼容：未强制时直接发布，强制时要求外部实现。 */
    AUTO,
    /** DIRECT管理员认证后直接发布，仅限本地或单管理员联调。 */
    DIRECT,
    /** BUILTIN平台存储审批单，申请人不能自审，通过后发布冻结快照。 */
    BUILTIN,
    /** EXTERNAL强制使用外部审批服务实现，未提供Bean时发布失败。 */
    EXTERNAL
  }

  /** 认证与角色隔离配置；管理端令牌和业务应用令牌必须分开配置。 */
  private final Authentication authentication = new Authentication();

  /** 获取认证与角色隔离配置，用于构建平台HTTP过滤器的可信主体与角色。 */
  public Authentication getAuthentication() {
    return authentication;
  }

  /** 外部授权决策配置；默认使用内置路径RBAC，对外开放时可切换为公司权限适配。 */
  private final Authorization authorization = new Authorization();

  /** 读取外部授权决策配置。 */
  public Authorization getAuthorization() {
    return authorization;
  }

  /** 平台授权决策模式配置。认证仍由authentication配置决定，两者独立演进。 */
  public static class Authorization {
    /** 授权模式；BUILTIN只使用平台RBAC，EXTERNAL必须提供AuthorizationProvider Bean。 */
    private Mode mode = Mode.BUILTIN;

    /** 读取授权模式。 */
    public Mode getMode() {
      return mode;
    }

    /** 配置授权模式；空值回落为BUILTIN，避免误配置导致未接入外部服务。 */
    public void setMode(Mode value) {
      this.mode = value == null ? Mode.BUILTIN : value;
    }

    /** 授权模式枚举。 */
    public enum Mode {
      /** 平台内置路径RBAC和服务层数据级授权。 */
      BUILTIN,
      /** 在内置授权通过后，继续调用部署方提供的公司授权服务。 */
      EXTERNAL
    }
  }

  /** 平台HTTP认证配置。旧tokens配置继续兼容，新部署优先使用admin-tokens/application-tokens。 */
  public static class Authentication {
    /** 认证来源；默认保持静态令牌，对外开放时切换为可信SSO网关头或自定义提供者。 */
    private Mode mode = Mode.STATIC_TOKEN;

    /** 读取认证来源。 */
    public Mode getMode() {
      return mode;
    }

    /** 配置认证来源。 */
    public void setMode(Mode value) {
      this.mode = value;
    }

    /** 认证来源枚举。 */
    public enum Mode {
      /** 内置静态令牌，用于独立部署和本机联调。 */
      STATIC_TOKEN,
      /** SSO网关在边界完成登录后注入带HMAC签名的身份头。 */
      TRUSTED_HEADER,
      /** 部署方提供 AuthenticationProvider Bean，对接公司SSO/OIDC等专用协议。 */
      CUSTOM
    }

    /** 管理员主体到令牌映射；这些主体可访问配置发布、通知管理和运维操作。 */
    private Map<String, String> adminTokens = new LinkedHashMap<>();

    /** 获取管理员主体到令牌映射；平台装配时会与业务令牌做唯一性校验。 */
    public Map<String, String> getAdminTokens() {
      return adminTokens;
    }

    /** 配置管理员主体到令牌映射；平台装配时会与业务令牌做唯一性校验。 */
    public void setAdminTokens(Map<String, String> value) {
      this.adminTokens = value;
    }

    /** 业务应用主体到令牌映射；这些主体默认只能访问数据上报和授权查询。 */
    private Map<String, String> applicationTokens = new LinkedHashMap<>();

    /** 获取业务应用主体到令牌映射；服务层仍会按场景和数据侧做细粒度授权。 */
    public Map<String, String> getApplicationTokens() {
      return applicationTokens;
    }

    /** 配置业务应用主体到令牌映射；服务层仍会按场景和数据侧做细粒度授权。 */
    public void setApplicationTokens(Map<String, String> value) {
      this.applicationTokens = value;
    }

    /** 租户管理员主体到令牌映射；可在所属租户内管理配置和通知。 */
    private Map<String, String> tenantAdminTokens = new LinkedHashMap<>();

    /** 读取租户管理员主体到令牌映射。 */
    public Map<String, String> getTenantAdminTokens() {
      return tenantAdminTokens;
    }

    /** 配置租户管理员主体到令牌映射。 */
    public void setTenantAdminTokens(Map<String, String> value) {
      this.tenantAdminTokens = value;
    }

    /** 运营人员主体到令牌映射；可处理差异和补投，不能修改配置。 */
    private Map<String, String> operatorTokens = new LinkedHashMap<>();

    /** 读取运营人员主体到令牌映射。 */
    public Map<String, String> getOperatorTokens() {
      return operatorTokens;
    }

    /** 配置运营人员主体到令牌映射。 */
    public void setOperatorTokens(Map<String, String> value) {
      this.operatorTokens = value;
    }

    /** 只读用户主体到令牌映射；只能查看目录、结果和观测页面。 */
    private Map<String, String> viewerTokens = new LinkedHashMap<>();

    /** 读取只读用户主体到令牌映射。 */
    public Map<String, String> getViewerTokens() {
      return viewerTokens;
    }

    /** 配置只读用户主体到令牌映射。 */
    public void setViewerTokens(Map<String, String> value) {
      this.viewerTokens = value;
    }

    /** 可信网关身份头配置；仅在 mode=TRUSTED_HEADER 时生效。 */
    private TrustedHeader trustedHeader = new TrustedHeader();

    /** 读取可信网关身份头配置。 */
    public TrustedHeader getTrustedHeader() {
      return trustedHeader;
    }

    /** 配置可信网关身份头。 */
    public void setTrustedHeader(TrustedHeader value) {
      this.trustedHeader = value;
    }

    /** SSO网关身份头配置；密钥只从私有配置或环境变量注入。 */
    public static class TrustedHeader {
      /** 用户头名称。 */
      private String userHeader = "X-Reconcile-Auth-User";

      /** 读取用户头名称。 */
      public String getUserHeader() {
        return userHeader;
      }

      /** 配置用户头名称。 */
      public void setUserHeader(String value) {
        this.userHeader = value;
      }

      /** 角色头名称。 */
      private String roleHeader = "X-Reconcile-Auth-Role";

      /** 读取角色头名称。 */
      public String getRoleHeader() {
        return roleHeader;
      }

      /** 配置角色头名称。 */
      public void setRoleHeader(String value) {
        this.roleHeader = value;
      }

      /** 时间戳头名称。 */
      private String timestampHeader = "X-Reconcile-Auth-Timestamp";

      /** 读取时间戳头名称。 */
      public String getTimestampHeader() {
        return timestampHeader;
      }

      /** 配置时间戳头名称。 */
      public void setTimestampHeader(String value) {
        this.timestampHeader = value;
      }

      /** 签名头名称。 */
      private String signatureHeader = "X-Reconcile-Auth-Signature";

      /** 读取签名头名称。 */
      public String getSignatureHeader() {
        return signatureHeader;
      }

      /** 配置签名头名称。 */
      public void setSignatureHeader(String value) {
        this.signatureHeader = value;
      }

      /** 与SSO网关共享的HMAC密钥；至少32字节。 */
      private String secret;

      /** 读取共享HMAC密钥。 */
      public String getSecret() {
        return secret;
      }

      /** 配置共享HMAC密钥。 */
      public void setSecret(String value) {
        this.secret = value;
      }

      /** 允许的时钟偏差，单位毫秒；默认5分钟。 */
      private long maxSkewMs = 300000L;

      /** 读取允许的时钟偏差。 */
      public long getMaxSkewMs() {
        return maxSkewMs;
      }

      /** 配置允许的时钟偏差。 */
      public void setMaxSkewMs(long value) {
        this.maxSkewMs = value;
      }
    }

    /** 仅管理员可访问的路径或以/结尾的路径前缀；应用令牌在这些入口直接拒绝。 */
    private Set<String> adminOnlyPaths =
        new LinkedHashSet<>(
            Arrays.asList(
                "/scenes",
                "/designer/",
                "/notifications/",
                "/operations/",
                "/operators",
                "/outcomes",
                "/metrics"));

    /** 获取管理端路径白名单；部署可按实际暴露面收敛，但不能放开业务数据路径。 */
    public Set<String> getAdminOnlyPaths() {
      return adminOnlyPaths;
    }

    /** 配置管理端路径白名单；部署可按实际暴露面收敛，但不能放开业务数据路径。 */
    public void setAdminOnlyPaths(Set<String> value) {
      this.adminOnlyPaths = value;
    }
  }
}

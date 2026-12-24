package meepio.reconcile.server.tenant;
/** 一个租户的物理存储、身份与运行资源配置；配置修改需要重启，避免任务迁移中途串库。 */
public final class TenantDefinition {
  /** 此租户独立 JDBC 库地址，禁止与另一租户复用同一物理库。 */
  private String jdbcUrl = null;
  /** 读取此租户独立 JDBC 库地址，禁止与另一租户复用同一物理库。 */
  public String getJdbcUrl() {
    return jdbcUrl;
  }
  /** 配置此租户独立 JDBC 库地址，禁止与另一租户复用同一物理库。 */
  public void setJdbcUrl(String value) {
    jdbcUrl = value;
  }
  /** 数据库账号。 */
  private String dbUser = "";
  /** 读取数据库账号。 */
  public String getDbUser() {
    return dbUser;
  }
  /** 配置数据库账号。 */
  public void setDbUser(String value) {
    dbUser = value;
  }
  /** 数据库密码，仅从私有配置注入。 */
  private String dbPassword = "";
  /** 读取数据库密码，仅从私有配置注入。 */
  public String getDbPassword() {
    return dbPassword;
  }
  /** 配置数据库密码，仅从私有配置注入。 */
  public void setDbPassword(String value) {
    dbPassword = value;
  }
  /** 显式初始化空库；默认关闭，不改动已有数据。 */
  private boolean initializeSchema = false;
  /** 读取显式初始化空库；默认关闭，不改动已有数据。 */
  public boolean getInitializeSchema() {
    return initializeSchema;
  }
  /** 配置显式初始化空库；默认关闭，不改动已有数据。 */
  public void setInitializeSchema(boolean value) {
    initializeSchema = value;
  }
  /** 显式初始化时使用的 DDL 资源。 */
  private String schema = "/schema-mysql.sql";
  /** 读取显式初始化时使用的 DDL 资源。 */
  public String getSchema() {
    return schema;
  }
  /** 配置显式初始化时使用的 DDL 资源。 */
  public void setSchema(String value) {
    schema = value;
  }
  /** 租户最大数据库连接数。 */
  private int poolSize = 8;
  /** 读取租户最大数据库连接数。 */
  public int getPoolSize() {
    return poolSize;
  }
  /** 配置租户最大数据库连接数。 */
  public void setPoolSize(int value) {
    poolSize = value;
  }
  /** 租户独立规则执行线程数。 */
  private int workerThreads = 2;
  /** 读取租户独立规则执行线程数。 */
  public int getWorkerThreads() {
    return workerThreads;
  }
  /** 配置租户独立规则执行线程数。 */
  public void setWorkerThreads(int value) {
    workerThreads = value;
  }
  /** 本节点租户接收速率上限，集群总限额需外部网关协调。 */
  private int ingestQps = 1000;
  /** 读取本节点租户接收速率上限，集群总限额需外部网关协调。 */
  public int getIngestQps() {
    return ingestQps;
  }
  /** 配置本节点租户接收速率上限，集群总限额需外部网关协调。 */
  public void setIngestQps(int value) {
    ingestQps = value;
  }
  /** 本节点租户读请求速率上限；0 表示沿用 ingest-qps，便于既有部署平滑升级。 */
  private int readQps = 0;
  /** 读取本节点租户读请求速率上限；0 表示沿用 ingest-qps。 */
  public int getReadQps() {
    return readQps;
  }
  /** 配置本节点租户读请求速率上限；0 表示沿用 ingest-qps，集群总限额需外部网关协调。 */
  public void setReadQps(int value) {
    readQps = value;
  }

  /** 全部服务实例共享的租户写速率上限；0 表示不启用数据库全局令牌桶。 */
  private int globalIngestQps = 0;

  /** 读取全部服务实例共享的租户写速率上限；0 表示不启用数据库全局令牌桶。 */
  public int getGlobalIngestQps() {
    return globalIngestQps;
  }

  /** 配置全部服务实例共享的租户写速率上限；0 表示仅使用本节点限额。 */
  public void setGlobalIngestQps(int value) {
    globalIngestQps = value;
  }

  /** 全部服务实例共享的租户读速率上限；0 表示在启用全局写限额时沿用全局写限额。 */
  private int globalReadQps = 0;

  /** 读取全部服务实例共享的租户读速率上限；0 表示沿用 global-ingest-qps。 */
  public int getGlobalReadQps() {
    return globalReadQps;
  }

  /** 配置全部服务实例共享的租户读速率上限；0 表示在启用全局写限额时沿用全局写限额。 */
  public void setGlobalReadQps(int value) {
    globalReadQps = value;
  }

  /** 全局令牌桶可积攒的秒数，用于容忍短促突发；范围1至60秒。 */
  private int globalBurstSeconds = 1;

  /** 读取全局令牌桶可积攒的秒数。 */
  public int getGlobalBurstSeconds() {
    return globalBurstSeconds;
  }

  /** 配置全局令牌桶可积攒的秒数；过大会放大节点崩溃后的容量损失。 */
  public void setGlobalBurstSeconds(int value) {
    globalBurstSeconds = value;
  }

  /** 单次从全局令牌桶取回的本节点令牌数；0 表示按全局速率自动计算。 */
  private int globalLeaseTokens = 0;

  /** 读取单次从全局令牌桶取回的本节点令牌数。 */
  public int getGlobalLeaseTokens() {
    return globalLeaseTokens;
  }

  /** 配置单次从全局令牌桶取回的本节点令牌数；值越大数据库压力越小，但公平性越弱。 */
  public void setGlobalLeaseTokens(int value) {
    globalLeaseTokens = value;
  }

  /** 全部服务实例共享的租户写并发上限；0 表示不启用全局写并发配额。 */
  private int globalMaxConcurrent = 0;

  /** 读取全部服务实例共享的租户写并发上限。 */
  public int getGlobalMaxConcurrent() {
    return globalMaxConcurrent;
  }

  /** 配置全部服务实例共享的租户写并发上限；用于限制同一租户在多个实例上的合计在途请求。 */
  public void setGlobalMaxConcurrent(int value) {
    globalMaxConcurrent = value;
  }

  /** 全部服务实例共享的租户读并发上限；0 表示不启用全局读并发配额。 */
  private int globalMaxReadConcurrent = 0;

  /** 读取全部服务实例共享的租户读并发上限。 */
  public int getGlobalMaxReadConcurrent() {
    return globalMaxReadConcurrent;
  }

  /** 配置全部服务实例共享的租户读并发上限；读写可分别约束，也可只约束写方向。 */
  public void setGlobalMaxReadConcurrent(int value) {
    globalMaxReadConcurrent = value;
  }

  /** 全局并发实例租约有效期，毫秒；过期后其他实例可回收该实例未续租的容量。 */
  private int globalConcurrencyLeaseMs = 5000;

  /** 读取全局并发实例租约有效期。 */
  public int getGlobalConcurrencyLeaseMs() {
    return globalConcurrencyLeaseMs;
  }

  /** 配置全局并发实例租约有效期；过短会增加数据库压力，过长会延长实例故障后的容量损失。 */
  public void setGlobalConcurrencyLeaseMs(int value) {
    globalConcurrencyLeaseMs = value;
  }

  /** 全局并发容量按本节点读写配额做权重分配；权重越大可获得的公平份额越高。 */
  private int globalConcurrencyWeight = 0;

  /** 读取全局并发容量权重；0 表示按本节点对应方向的并发配置自动推导。 */
  public int getGlobalConcurrencyWeight() {
    return globalConcurrencyWeight;
  }

  /** 配置全局并发容量权重；0 表示写方向使用 max-concurrent，读方向使用 max-read-concurrent。 */
  public void setGlobalConcurrencyWeight(int value) {
    globalConcurrencyWeight = value;
  }

  /** 本节点租户同时执行的入口请求上限。 */
  private int maxConcurrent = 16;
  /** 读取本节点租户同时执行的入口请求上限。 */
  public int getMaxConcurrent() {
    return maxConcurrent;
  }
  /** 配置本节点租户同时执行的入口请求上限。 */
  public void setMaxConcurrent(int value) {
    maxConcurrent = value;
  }
  /** 本节点租户同时执行读请求的上限；0 表示沿用 max-concurrent。 */
  private int maxReadConcurrent = 0;
  /** 读取本节点租户同时执行读请求的上限；0 表示沿用 max-concurrent。 */
  public int getMaxReadConcurrent() {
    return maxReadConcurrent;
  }
  /** 配置本节点租户同时执行读请求的上限；0 表示沿用 max-concurrent。 */
  public void setMaxReadConcurrent(int value) {
    maxReadConcurrent = value;
  }
  /** 认证主体到租户内部身份映射，管理员显式映射为 admin。 */
  private java.util.Map<String, String> principals = new java.util.LinkedHashMap<>();
  /** 读取认证主体到租户内部身份映射，管理员显式映射为 admin。 */
  public java.util.Map<String, String> getPrincipals() {
    return principals;
  }
  /** 配置认证主体到租户内部身份映射，管理员显式映射为 admin。 */
  public void setPrincipals(java.util.Map<String, String> value) {
    principals = value;
  }
  /** 允许的场景归属应用；为空时不额外收窄租户内应用。 */
  private java.util.Set<String> appIds = new java.util.LinkedHashSet<>();
  /** 读取允许的场景归属应用；为空时不额外收窄租户内应用。 */
  public java.util.Set<String> getAppIds() {
    return appIds;
  }
  /** 配置允许的场景归属应用；为空时不额外收窄租户内应用。 */
  public void setAppIds(java.util.Set<String> value) {
    appIds = value;
  }

  /** 需要独立限流的场景配额；外层 key 是 appId，内层 key 是 sceneId。 */
  private java.util.Map<String, java.util.Map<String, SceneQuotaDefinition>> sceneQuotas =
      new java.util.LinkedHashMap<>();

  /** 读取需要独立限流的场景配额；外层 key 是 appId，内层 key 是 sceneId。 */
  public java.util.Map<String, java.util.Map<String, SceneQuotaDefinition>> getSceneQuotas() {
    return sceneQuotas;
  }

  /** 配置需要独立限流的场景配置；只允许启动期绑定，不从请求动态创建。 */
  public void setSceneQuotas(
      java.util.Map<String, java.util.Map<String, SceneQuotaDefinition>> value) {
    sceneQuotas = value;
  }
}

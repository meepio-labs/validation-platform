-- 全局租户速率配额迁移：每个租户物理库执行一次；应用启动时只做运行检查，不自动执行DDL。
-- 先停用该租户的global-ingest-qps配置或停止实例，再由具备DDL权限的部署账号执行。
CREATE TABLE IF NOT EXISTS tenant_global_quota (
  quota_key VARCHAR(16) NOT NULL COMMENT '全局配额方向：WRITE写路径，READ读路径；按租户物理库存放',
  tokens DOUBLE NOT NULL COMMENT '当前全局可用令牌数；多实例通过行锁和短事务串行更新',
  last_refill_ms BIGINT NOT NULL COMMENT '上次令牌补充时间，Unix毫秒；用于按配置QPS增量补充',
  updated_at BIGINT NOT NULL DEFAULT 0 COMMENT '最近一次全局桶更新时间，Unix毫秒；用于运维观察',
  PRIMARY KEY (quota_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='租户全局速率令牌桶；每个租户库按配置最多WRITE/READ两行，未单独配置读限额时读复用WRITE行，限制所有服务实例的合计速率。';

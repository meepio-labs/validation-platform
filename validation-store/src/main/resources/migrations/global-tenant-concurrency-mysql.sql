-- 先停用该租户的global-max-concurrent/global-max-read-concurrent配置或停止实例，
-- 再由具备DDL权限的部署账号执行。
CREATE TABLE IF NOT EXISTS tenant_global_concurrency (
  instance_id VARCHAR(128) NOT NULL COMMENT '服务实例唯一标识；异常退出后由租约到期回收容量',
  direction_key VARCHAR(16) NOT NULL COMMENT '全局并发方向：WRITE写路径，READ读路径；按租户物理库存放',
  weight INT NOT NULL COMMENT '实例容量权重；用于全局并发槽的公平分配',
  reserved_slots INT NOT NULL COMMENT '该实例当前占用的全局并发槽数',
  lease_expires_at BIGINT NOT NULL COMMENT '实例租约到期时间，Unix毫秒；过期后其他实例可回收其容量',
  updated_at BIGINT NOT NULL DEFAULT 0 COMMENT '最近一次租约更新时间，Unix毫秒；用于运维观察',
  PRIMARY KEY (instance_id, direction_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='租户全局并发槽表；按实例和方向记录全局并发占用，限制所有服务实例的合计在途请求，并按权重做公平分配。';

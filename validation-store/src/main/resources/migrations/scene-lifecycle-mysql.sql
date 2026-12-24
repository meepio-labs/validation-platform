-- 场景级生命周期策略迁移：先备份，再在维护窗口逐租户执行。
-- 三个字段均为可空；NULL继续继承部署配置，0表示该场景对应类别不归档。
ALTER TABLE managed_scene
  ADD COLUMN success_retention_ms BIGINT NULL
    COMMENT '成功类在线保留毫秒；NULL继承部署配置，0表示本场景不归档' AFTER updated_at,
  ADD COLUMN resolved_retention_ms BIGINT NULL
    COMMENT '已关闭异常类在线保留毫秒；NULL继承部署配置，0表示本场景不归档' AFTER success_retention_ms,
  ADD COLUMN missing_retention_ms BIGINT NULL
    COMMENT '已关闭缺边类在线保留毫秒；NULL继承部署配置，0表示本场景不归档' AFTER resolved_retention_ms;

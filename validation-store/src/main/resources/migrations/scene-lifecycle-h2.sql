-- H2已有库升级脚本；空库直接使用schema.sql。
ALTER TABLE managed_scene
  ADD COLUMN success_retention_ms BIGINT NULL,
  ADD COLUMN resolved_retention_ms BIGINT NULL,
  ADD COLUMN missing_retention_ms BIGINT NULL;

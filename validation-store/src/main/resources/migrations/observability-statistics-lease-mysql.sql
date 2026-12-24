-- Multi-instance statistics lease.
-- Execute manually once after observability-statistics-mysql.sql; the server never applies this file automatically.

ALTER TABLE stat_job_state
  ADD COLUMN lease_owner VARCHAR(128) NULL COMMENT '当前持有统计任务租约的服务实例标识，空闲时为NULL' AFTER updated_at,
  ADD COLUMN lease_expires_at BIGINT NOT NULL DEFAULT 0 COMMENT '统计任务租约到期时间，Unix毫秒；0表示没有实例持有' AFTER lease_owner;

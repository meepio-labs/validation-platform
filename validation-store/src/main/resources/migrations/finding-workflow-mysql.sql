-- 异常处理闭环字段迁移：先补充表字段，再补充处理期限索引。
-- reminder_count 对存量数据取0，created_at 优先使用原 updated_at，避免已有问题丢失创建时间。
ALTER TABLE validation_finding
  ADD COLUMN created_at BIGINT NOT NULL DEFAULT 0 COMMENT '问题首次创建时间，Unix毫秒；用于处理时长和SLA统计',
  ADD COLUMN assignee VARCHAR(128) NULL COMMENT '当前待跟进责任人；与最近操作者owner分开保存，取消指派或关闭后可清理',
  ADD COLUMN claimed_at BIGINT NULL COMMENT '责任人认领时间，Unix毫秒；管理员指派但对方未认领时为空',
  ADD COLUMN due_at BIGINT NULL COMMENT '当前处理期限，Unix毫秒；到达后由持久队列触发催办，为空表示不自动催办',
  ADD COLUMN last_reminder_at BIGINT NULL COMMENT '最近一次催办时间，Unix毫秒；用于展示响应效率和避免重复通知',
  ADD COLUMN reminder_count INT NOT NULL DEFAULT 0 COMMENT '已发送催办次数；超过部署配置上限后停止自动催办',
  ADD COLUMN resolved_at BIGINT NULL COMMENT '人工关闭时间，Unix毫秒；OPEN状态或自动重开时为空';

UPDATE validation_finding SET created_at = updated_at WHERE created_at = 0;

ALTER TABLE validation_finding
  ADD INDEX idx_finding_due (resolution, due_at);

-- 数据生命周期治理迁移：先备份，在维护窗口逐租户执行；本脚本不归档、不删除存量数据。
-- 需先完成data-lifecycle-mysql.sql；执行者使用DDL账户，应用账户无需DDL权限。
CREATE TABLE IF NOT EXISTS evidence_tombstone (
  event_key VARCHAR(64) NOT NULL COMMENT '去重主键；与原evidence_inbox.event_key一致，归档后仍用于识别重投',
  digest VARCHAR(64) NOT NULL COMMENT '原上报事件内容摘要；同event_key不同摘要仍按冲突拒绝',
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；用于排查和按实例治理，不保存完整业务数据',
  archived_at BIGINT NOT NULL COMMENT '收件箱行压缩为墓碑的时间，Unix毫秒；也是墓碑到期清理索引',
  PRIMARY KEY (event_key),
  KEY idx_tombstone_case (case_id),
  KEY idx_tombstone_expiry (archived_at,event_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='上报去重墓碑表；归档实例收件箱的轻量替代，只保留幂等身份与摘要，到期后分批清理。';

CREATE INDEX idx_case_governance ON validation_case (archived_at,case_id);
CREATE INDEX idx_outcome_case_created ON validation_outcome (case_id,created_at);

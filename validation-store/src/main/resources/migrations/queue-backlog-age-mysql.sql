-- 存量库补充队列状态聚合索引。新库执行 schema-mysql.sql 时已包含，无需重复执行。
-- 大表执行前请在低峰期评估锁表时间；如使用在线 DDL，请保留相同列顺序。
CREATE INDEX idx_work_state_bucket ON durable_work(state,work_bucket,next_claim_at);

CREATE TABLE IF NOT EXISTS scene_plan (
  plan_key VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  validation_type VARCHAR(32) NOT NULL,
  evidence_timeout_ms BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (plan_key)
);

CREATE INDEX IF NOT EXISTS idx_plan_scene ON scene_plan (app_id, scene_id);

CREATE TABLE IF NOT EXISTS scene_plan_source (
  plan_key VARCHAR(64) NOT NULL,
  side VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  PRIMARY KEY (plan_key, side)
);

CREATE TABLE IF NOT EXISTS validation_rule (
  rule_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  rule_mode VARCHAR(128),
  validator_id VARCHAR(128) NOT NULL,
  rule_type VARCHAR(128),
  expression_json TEXT,
  script_content TEXT,
  PRIMARY KEY (rule_id)
);

CREATE INDEX IF NOT EXISTS idx_rule_scene ON validation_rule (app_id, scene_id);

CREATE TABLE IF NOT EXISTS validation_executor (
  plan_key VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  endpoint VARCHAR(2048),
  executor_type VARCHAR(32) NOT NULL,
  timeout_ms BIGINT NOT NULL,
  PRIMARY KEY (plan_key, executor_ref)
);

CREATE TABLE IF NOT EXISTS scene_plan_rule (
  plan_key VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  required_flag BOOLEAN NOT NULL,
  execution_order INT NOT NULL,
  PRIMARY KEY (plan_key, check_id)
);

CREATE TABLE IF NOT EXISTS validation_case (
  case_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_key VARCHAR(64) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  run_id VARCHAR(128) NOT NULL,
  stage VARCHAR(128) NOT NULL,
  match_key VARCHAR(512) NOT NULL,
  validation_type VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  deadline_at BIGINT NOT NULL,
  event_seq BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  archive_key VARCHAR(160),
  archive_offset BIGINT NOT NULL DEFAULT 0,
  archive_length INT NOT NULL DEFAULT 0,
  archive_digest VARCHAR(64),
  archived_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (case_id)
);

CREATE INDEX IF NOT EXISTS idx_case_scene_created ON validation_case (app_id, scene_id, created_at, case_id);

CREATE INDEX IF NOT EXISTS idx_case_scene_status ON validation_case (app_id, scene_id, status, created_at);

CREATE TABLE IF NOT EXISTS validation_evidence (
  case_id VARCHAR(64) NOT NULL,
  event_id VARCHAR(128) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  run_id VARCHAR(128) NOT NULL,
  stage VARCHAR(128) NOT NULL,
  match_key VARCHAR(512) NOT NULL,
  side VARCHAR(128) NOT NULL,
  input_json TEXT,
  result_json TEXT,
  context_json TEXT,
  execution_error TEXT,
  observed_at BIGINT NOT NULL,
  principal VARCHAR(128) NOT NULL,
  received_at BIGINT NOT NULL,
  PRIMARY KEY (case_id, side)
);

CREATE INDEX IF NOT EXISTS idx_evidence_scene_time ON validation_evidence (app_id, scene_id, observed_at);

CREATE TABLE IF NOT EXISTS evidence_inbox (
  event_key VARCHAR(64) NOT NULL,
  digest VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  event_id VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  side VARCHAR(128),
  event_type VARCHAR(16) NOT NULL,
  received_at BIGINT NOT NULL,
  PRIMARY KEY (event_key)
);

CREATE INDEX IF NOT EXISTS idx_inbox_case ON evidence_inbox (case_id);

CREATE TABLE IF NOT EXISTS evidence_tombstone (
  event_key VARCHAR(64) NOT NULL,
  digest VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  archived_at BIGINT NOT NULL,
  PRIMARY KEY (event_key)
);

CREATE INDEX IF NOT EXISTS idx_tombstone_case ON evidence_tombstone (case_id);

CREATE INDEX IF NOT EXISTS idx_tombstone_expiry ON evidence_tombstone (archived_at, event_key);

CREATE TABLE IF NOT EXISTS validation_task (
  task_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  plan_digest VARCHAR(64) NOT NULL,
  evidence_digest VARCHAR(64) NOT NULL,
  deadline_at BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  report_digest VARCHAR(64),
  cost_ms BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (task_id)
);

CREATE INDEX IF NOT EXISTS idx_task_case ON validation_task (case_id);

CREATE TABLE IF NOT EXISTS validation_check_result (
  task_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL,
  reason_code VARCHAR(256),
  message TEXT,
  expected_json TEXT,
  actual_json TEXT,
  evidence_json TEXT,
  result_order INT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (task_id, check_id)
);

CREATE INDEX IF NOT EXISTS idx_check_case_status ON validation_check_result (case_id, status);

CREATE TABLE IF NOT EXISTS validation_finding (
  case_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  owner VARCHAR(128),
  note TEXT,
  verified_case_id VARCHAR(64),
  created_at BIGINT NOT NULL,
  assignee VARCHAR(128),
  claimed_at BIGINT,
  due_at BIGINT,
  last_reminder_at BIGINT,
  reminder_count INT NOT NULL,
  resolved_at BIGINT,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (case_id)
);

CREATE INDEX IF NOT EXISTS idx_finding_resolution ON validation_finding (app_id, scene_id, resolution, updated_at);
CREATE INDEX IF NOT EXISTS idx_finding_due ON validation_finding (resolution, due_at);

CREATE TABLE IF NOT EXISTS validation_finding_history (
  case_id VARCHAR(64) NOT NULL,
  history_order INT NOT NULL,
  action VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  operator VARCHAR(128),
  note TEXT,
  verified_case_id VARCHAR(64),
  description TEXT,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (case_id, history_order)
);

CREATE TABLE IF NOT EXISTS validation_outcome (
  sequence_id BIGINT GENERATED BY DEFAULT AS IDENTITY UNIQUE NOT NULL,
  outcome_id VARCHAR(96) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_key VARCHAR(64) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  run_id VARCHAR(128) NOT NULL,
  stage VARCHAR(128) NOT NULL,
  match_key VARCHAR(512) NOT NULL,
  validation_type VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  deadline_at BIGINT NOT NULL,
  event_seq BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (outcome_id)
);

CREATE INDEX IF NOT EXISTS idx_outcome_case ON validation_outcome (case_id, event_seq);

CREATE INDEX IF NOT EXISTS idx_outcome_scene_status ON validation_outcome (app_id, scene_id, status, created_at);

CREATE TABLE IF NOT EXISTS tenant_global_quota (
  quota_key VARCHAR(16) NOT NULL,
  tokens DOUBLE NOT NULL,
  last_refill_ms BIGINT NOT NULL,
  updated_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (quota_key)
);

CREATE TABLE IF NOT EXISTS tenant_global_concurrency (
  instance_id VARCHAR(128) NOT NULL,
  direction_key VARCHAR(16) NOT NULL,
  weight INT NOT NULL,
  reserved_slots INT NOT NULL,
  lease_expires_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (instance_id, direction_key)
);

CREATE TABLE IF NOT EXISTS validation_outcome_evidence (
  outcome_id VARCHAR(96) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  side VARCHAR(128) NOT NULL,
  PRIMARY KEY (outcome_id, side)
);

CREATE TABLE IF NOT EXISTS validation_outcome_task (
  outcome_id VARCHAR(96) NOT NULL,
  task_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  plan_digest VARCHAR(64) NOT NULL,
  evidence_digest VARCHAR(64) NOT NULL,
  deadline_at BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  report_digest VARCHAR(64),
  cost_ms BIGINT NOT NULL,
  PRIMARY KEY (outcome_id, task_id)
);

CREATE TABLE IF NOT EXISTS durable_work (
  work_id VARCHAR(128) NOT NULL,
  work_bucket INT NOT NULL DEFAULT 0,
  next_claim_at BIGINT NOT NULL DEFAULT 0,
  completed_at BIGINT NOT NULL DEFAULT 0,
  queue_name VARCHAR(32) NOT NULL,
  case_id VARCHAR(64),
  task_id VARCHAR(64),
  payload_json TEXT,
  available_at BIGINT NOT NULL,
  lease_until BIGINT NOT NULL,
  lease_token VARCHAR(64),
  attempts INT NOT NULL,
  state VARCHAR(16) NOT NULL,
  last_error VARCHAR(256),
  PRIMARY KEY (work_id)
);

CREATE INDEX IF NOT EXISTS idx_work_claim ON durable_work(queue_name,state,next_claim_at,work_id);
CREATE INDEX IF NOT EXISTS idx_work_bucket ON durable_work(queue_name,state,work_bucket,next_claim_at,work_id);
CREATE INDEX IF NOT EXISTS idx_work_cleanup ON durable_work(queue_name,state,completed_at,work_id);
CREATE INDEX IF NOT EXISTS idx_work_due ON durable_work (queue_name, state, available_at, lease_until);
CREATE INDEX IF NOT EXISTS idx_work_browse ON durable_work(queue_name,state,available_at,work_id);
CREATE INDEX IF NOT EXISTS idx_work_state_bucket ON durable_work(state,work_bucket,next_claim_at);

CREATE TABLE IF NOT EXISTS sdk_execution (
  task_id VARCHAR(64) NOT NULL,
  digest VARCHAR(64) NOT NULL,
  case_id VARCHAR(128),
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  executor_ref VARCHAR(128),
  principal VARCHAR(128),
  plan_digest VARCHAR(128),
  evidence_digest VARCHAR(128),
  validation_type VARCHAR(128),
  deadline_at BIGINT NOT NULL,
  executor_type VARCHAR(128),
  executor_principal VARCHAR(128),
  executor_name VARCHAR(128),
  endpoint VARCHAR(2048),
  timeout_ms BIGINT NOT NULL,
  has_executor BOOLEAN NOT NULL,
  state VARCHAR(16) NOT NULL,
  cost_ms BIGINT NOT NULL,
  lease_until BIGINT NOT NULL,
  lease_token VARCHAR(64),
  PRIMARY KEY (task_id)
);

CREATE TABLE IF NOT EXISTS sdk_execution_rule (
  task_id VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  required_flag BOOLEAN NOT NULL,
  execution_order INT NOT NULL,
  PRIMARY KEY (task_id, check_id)
);

CREATE TABLE IF NOT EXISTS sdk_execution_evidence (
  task_id VARCHAR(64) NOT NULL,
  source_key VARCHAR(128) NOT NULL,
  event_id VARCHAR(128),
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  plan_id VARCHAR(128),
  run_id VARCHAR(128),
  stage VARCHAR(128),
  match_key VARCHAR(512),
  side VARCHAR(128),
  input_json TEXT,
  result_json TEXT,
  context_json TEXT,
  execution_error TEXT,
  observed_at BIGINT,
  PRIMARY KEY (task_id, source_key)
);

CREATE TABLE IF NOT EXISTS sdk_check_result (
  task_id VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL,
  reason_code VARCHAR(256),
  message TEXT,
  expected_json TEXT,
  actual_json TEXT,
  evidence_json TEXT,
  result_order INT NOT NULL,
  PRIMARY KEY (task_id, check_id)
);

CREATE TABLE IF NOT EXISTS managed_scene (
  scene_key VARCHAR(64) NOT NULL,
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  title VARCHAR(256),
  owner VARCHAR(128),
  description VARCHAR(2048),
  status VARCHAR(16),
  revision BIGINT NOT NULL,
  draft_key VARCHAR(64),
  published_key VARCHAR(64),
  published_plan_id VARCHAR(128),
  validation_type VARCHAR(32),
  point_count INT NOT NULL,
  sample_rate DOUBLE NOT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  success_retention_ms BIGINT,
  resolved_retention_ms BIGINT,
  missing_retention_ms BIGINT,
  PRIMARY KEY (scene_key),
  UNIQUE (app_id, scene_id)
);

CREATE INDEX IF NOT EXISTS idx_managed_app ON managed_scene(app_id,status,scene_key);

CREATE TABLE IF NOT EXISTS managed_design (
  design_key VARCHAR(64) NOT NULL,
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  plan_id VARCHAR(128),
  validation_type VARCHAR(32),
  evidence_timeout_ms BIGINT NOT NULL,
  sources_json TEXT,
  run_id VARCHAR(128),
  stage VARCHAR(128),
  sample_rate DOUBLE NOT NULL,
  correlation_mode VARCHAR(32),
  scope_method VARCHAR(2048),
  shared_context_provided BOOLEAN NOT NULL,
  propagation_json CLOB,
  delivery_mode VARCHAR(32),
  overflow_policy VARCHAR(32),
  worker_threads INT NOT NULL,
  queue_capacity INT NOT NULL,
  send_attempts INT NOT NULL,
  send_timeout_ms BIGINT NOT NULL,
  max_snapshot_bytes INT NOT NULL,
  max_snapshot_depth INT NOT NULL,
  shutdown_timeout_ms BIGINT NOT NULL,
  fixtures_json TEXT,
  reconcile_json TEXT,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (design_key)
);

CREATE TABLE IF NOT EXISTS managed_capture (
  design_key VARCHAR(64) NOT NULL,
  ordinal INT NOT NULL,
  binding_id VARCHAR(128),
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  plan_id VARCHAR(128),
  side VARCHAR(128),
  run_id VARCHAR(128),
  stage VARCHAR(128),
  correlation_mode VARCHAR(32),
  key_paths_json TEXT,
  key_transforms_json TEXT,
  result_path VARCHAR(2048),
  context_path VARCHAR(2048),
  observed_at_path VARCHAR(2048),
  sample_rate DOUBLE NOT NULL,
  principal VARCHAR(128),
  method_signature VARCHAR(2048),
  timing VARCHAR(32),
  sample_json TEXT,
  PRIMARY KEY (design_key, ordinal)
);

CREATE TABLE IF NOT EXISTS managed_rule (
  design_key VARCHAR(64) NOT NULL,
  ordinal INT NOT NULL,
  check_id VARCHAR(128),
  rule_mode VARCHAR(128),
  validator_id VARCHAR(128),
  rule_type VARCHAR(128),
  executor_ref VARCHAR(128),
  required_flag BOOLEAN NOT NULL,
  expression_json TEXT,
  script_content TEXT,
  PRIMARY KEY (design_key, ordinal)
);

CREATE TABLE IF NOT EXISTS managed_executor (
  design_key VARCHAR(64) NOT NULL,
  map_key VARCHAR(128) NOT NULL,
  executor_ref VARCHAR(128),
  principal VARCHAR(128),
  endpoint VARCHAR(2048),
  executor_type VARCHAR(32),
  timeout_ms BIGINT NOT NULL,
  PRIMARY KEY (design_key, map_key)
);

CREATE TABLE IF NOT EXISTS managed_history (
  scene_key VARCHAR(64) NOT NULL,
  revision BIGINT NOT NULL,
  operation VARCHAR(32),
  status VARCHAR(16),
  design_key VARCHAR(64),
  actor VARCHAR(128),
  note VARCHAR(1024),
  created_at BIGINT NOT NULL,
  PRIMARY KEY (scene_key, revision)
);

CREATE TABLE IF NOT EXISTS work_operation (
  request_id VARCHAR(64) NOT NULL,
  work_id VARCHAR(128) NOT NULL,
  operator VARCHAR(128) NOT NULL,
  reason VARCHAR(500) NOT NULL,
  command_digest VARCHAR(64) NOT NULL,
  before_state VARCHAR(16) NOT NULL,
  before_attempts INT NOT NULL,
  last_error VARCHAR(256),
  created_at BIGINT NOT NULL,
  PRIMARY KEY (request_id)
);
CREATE INDEX IF NOT EXISTS idx_work_operation_history ON work_operation(work_id,created_at,request_id);

CREATE TABLE IF NOT EXISTS publish_approval (
  approval_key VARCHAR(64) NOT NULL,
  scene_key VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  expected_revision BIGINT NOT NULL,
  content_digest VARCHAR(64) NOT NULL,
  design_key VARCHAR(64) NOT NULL,
  preview_json CLOB NOT NULL,
  status VARCHAR(16) NOT NULL,
  applicant VARCHAR(128) NOT NULL,
  approver VARCHAR(128),
  application_note VARCHAR(1024),
  decision_note VARCHAR(1024),
  external_ticket_id VARCHAR(128),
  created_at BIGINT NOT NULL,
  decided_at BIGINT NOT NULL DEFAULT 0,
  published_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (approval_key)
);

CREATE INDEX IF NOT EXISTS idx_approval_scene ON publish_approval(scene_key,status,created_at);
CREATE INDEX IF NOT EXISTS idx_approval_filter ON publish_approval(app_id,scene_id,status,approval_key);

CREATE TABLE IF NOT EXISTS notification_subscription (
  subscription_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  title VARCHAR(128) NOT NULL,
  channel_ref VARCHAR(64) NOT NULL,
  target_digest VARCHAR(64) NOT NULL,
  event_types VARCHAR(256) NOT NULL,
  window_ms BIGINT NOT NULL,
  enabled BOOLEAN NOT NULL,
  revision BIGINT NOT NULL,
  updated_by VARCHAR(128) NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (subscription_id));
COMMENT ON TABLE notification_subscription IS '业务通知订阅；按应用场景选择固定部署渠道及事件类型';
COMMENT ON COLUMN notification_subscription.subscription_id IS '订阅标识，保存后应用场景不可改变';
COMMENT ON COLUMN notification_subscription.app_id IS '所属应用，控制订阅与投递查询权限';
COMMENT ON COLUMN notification_subscription.scene_id IS '所属对账场景';
COMMENT ON COLUMN notification_subscription.title IS '订阅展示名称';
COMMENT ON COLUMN notification_subscription.channel_ref IS '部署渠道引用，不存URL或凭据';
COMMENT ON COLUMN notification_subscription.target_digest IS '渠道目标指纹，阻止修改部署地址后旧通知转发给新目标';
COMMENT ON COLUMN notification_subscription.event_types IS '逗号分隔事件类型：DIFF、ERROR、UNCOMPARABLE、MISSING、RECOVERED、HANDLED';
COMMENT ON COLUMN notification_subscription.window_ms IS '合并时间窗毫秒，1000至3600000';
COMMENT ON COLUMN notification_subscription.enabled IS '是否为新事件登记通知；关闭不取消已登记投递';
COMMENT ON COLUMN notification_subscription.revision IS '乐观锁及冻结分组配置序号';
COMMENT ON COLUMN notification_subscription.updated_by IS '最后修改的认证主体';
COMMENT ON COLUMN notification_subscription.updated_at IS '最后修改时间，Unix毫秒';
CREATE INDEX IF NOT EXISTS idx_notify_subscription_scene ON notification_subscription (app_id,scene_id,enabled,subscription_id);
CREATE TABLE IF NOT EXISTS notification_delivery (
  delivery_id VARCHAR(64) NOT NULL,
  subscription_id VARCHAR(64) NOT NULL,
  subscription_revision BIGINT NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  channel_ref VARCHAR(64) NOT NULL,
  target_digest VARCHAR(64) NOT NULL,
  event_type VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  window_end BIGINT NOT NULL,
  event_count BIGINT NOT NULL,
  first_at BIGINT NOT NULL,
  last_at BIGINT NOT NULL,
  sealed BOOLEAN NOT NULL,
  delivered_at BIGINT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (delivery_id));
COMMENT ON TABLE notification_delivery IS '一批合并业务通知；首次发送前封存，之后重试使用相同事件摘要';
COMMENT ON COLUMN notification_delivery.delivery_id IS '由订阅序号、事件类型和窗口生成，网络重试保持不变';
COMMENT ON COLUMN notification_delivery.subscription_id IS '来源订阅';
COMMENT ON COLUMN notification_delivery.subscription_revision IS '批次创建时订阅序号';
COMMENT ON COLUMN notification_delivery.app_id IS '归属应用';
COMMENT ON COLUMN notification_delivery.scene_id IS '场景';
COMMENT ON COLUMN notification_delivery.channel_ref IS '冻结渠道引用';
COMMENT ON COLUMN notification_delivery.target_digest IS '冻结目标指纹，凭据轮换不影响此值';
COMMENT ON COLUMN notification_delivery.event_type IS '异常、恢复或人工处理事件类型';
COMMENT ON COLUMN notification_delivery.resolution IS '人工处理事件的结论；其它事件为NONE';
COMMENT ON COLUMN notification_delivery.window_end IS '合并窗口结束时间，不早于此时发送';
COMMENT ON COLUMN notification_delivery.event_count IS '本批次事件数，非去重后的业务实例数';
COMMENT ON COLUMN notification_delivery.first_at IS '批次首条事件发生时间';
COMMENT ON COLUMN notification_delivery.last_at IS '批次最后事件发生时间';
COMMENT ON COLUMN notification_delivery.sealed IS '首次发送前封存，防止重试期间内容变化';
COMMENT ON COLUMN notification_delivery.delivered_at IS '渠道2xx确认并完成本地登记的时间；不代表已阅读或已修复';
COMMENT ON COLUMN notification_delivery.created_at IS '批次创建时间';
CREATE INDEX IF NOT EXISTS idx_notify_delivery_list ON notification_delivery (app_id,scene_id,created_at,delivery_id);
CREATE TABLE IF NOT EXISTS notification_event (
  event_id VARCHAR(64) NOT NULL,
  delivery_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  event_seq BIGINT NOT NULL,
  source_key VARCHAR(96) NOT NULL,
  status VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  occurred_at BIGINT NOT NULL,
  PRIMARY KEY (event_id));
COMMENT ON TABLE notification_event IS '通知批次包含的最小事件索引；不复制业务原始输入与结果';
COMMENT ON COLUMN notification_event.event_id IS '订阅序号加实例及源事件标识的摘要，重复事务幂等';
COMMENT ON COLUMN notification_event.delivery_id IS '关联批次';
COMMENT ON COLUMN notification_event.case_id IS '关联对账实例，用于详情定位';
COMMENT ON COLUMN notification_event.event_seq IS '当时的对账结果序号；人工处理另用source_key区分';
COMMENT ON COLUMN notification_event.source_key IS 'outcome加结果序号或handling加历史序号';
COMMENT ON COLUMN notification_event.status IS '事件发生时计算状态';
COMMENT ON COLUMN notification_event.resolution IS '事件发生时人工处理结论，不能据此判定当前已修复';
COMMENT ON COLUMN notification_event.occurred_at IS '事件发生时刻，Unix毫秒';
CREATE INDEX IF NOT EXISTS idx_notify_event_delivery ON notification_event (delivery_id,event_id);
CREATE INDEX IF NOT EXISTS idx_notify_event_case ON notification_event (case_id,occurred_at,event_id);

CREATE INDEX IF NOT EXISTS idx_case_archive ON validation_case (archived_at,status,updated_at,case_id);

CREATE INDEX IF NOT EXISTS idx_case_overdue ON validation_case (status,deadline_at,case_id);

CREATE INDEX IF NOT EXISTS idx_task_overdue ON validation_task (status,deadline_at,task_id);

CREATE INDEX IF NOT EXISTS idx_work_case ON durable_work (case_id,state,work_id);

CREATE TABLE IF NOT EXISTS stat_job_state (
  job_id VARCHAR(64) NOT NULL,
  last_scanned_updated_at BIGINT NOT NULL,
  last_scanned_case_id VARCHAR(64) NOT NULL,
  completed_through BIGINT NOT NULL,
  last_run_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  lease_owner VARCHAR(128),
  lease_expires_at BIGINT NOT NULL,
  PRIMARY KEY (job_id)
);
COMMENT ON TABLE stat_job_state IS '统计聚合任务水位；记录增量扫描游标和已完成数据时间上界';
COMMENT ON COLUMN stat_job_state.job_id IS '统计任务标识，当前每个物理库固定为platform';
COMMENT ON COLUMN stat_job_state.last_scanned_updated_at IS '上一条已扫描实例的更新时间，Unix毫秒';
COMMENT ON COLUMN stat_job_state.last_scanned_case_id IS '同更新时间时的上一条实例标识，组成稳定二元游标';
COMMENT ON COLUMN stat_job_state.completed_through IS '已完成聚合的数据时间上界，Unix毫秒，包含该值';
COMMENT ON COLUMN stat_job_state.last_run_at IS '最近一次成功运行时间';
COMMENT ON COLUMN stat_job_state.updated_at IS '水位最近更新时间';
COMMENT ON COLUMN stat_job_state.lease_owner IS '当前持有统计任务租约的服务实例标识，空闲时为NULL';
COMMENT ON COLUMN stat_job_state.lease_expires_at IS '统计任务租约到期时间，Unix毫秒；0表示没有实例持有';

CREATE TABLE IF NOT EXISTS stat_case_hour (
  bucket_at BIGINT NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_key VARCHAR(64) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  stage VARCHAR(128) NOT NULL,
  validation_type VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  case_count BIGINT NOT NULL,
  PRIMARY KEY (bucket_at,app_id,scene_id,plan_key,stage,validation_type,status,resolution)
);
COMMENT ON TABLE stat_case_hour IS '对账实例小时聚合；按创建时间分桶，统计当前状态和处理状态';
COMMENT ON COLUMN stat_case_hour.bucket_at IS '小时桶下界，Unix毫秒，包含';
COMMENT ON COLUMN stat_case_hour.app_id IS '应用标识';
COMMENT ON COLUMN stat_case_hour.scene_id IS '场景标识';
COMMENT ON COLUMN stat_case_hour.plan_key IS '不可变规则计划键';
COMMENT ON COLUMN stat_case_hour.plan_id IS '对外展示的规则计划标识';
COMMENT ON COLUMN stat_case_hour.stage IS '数据采集阶段';
COMMENT ON COLUMN stat_case_hour.validation_type IS '校验类型';
COMMENT ON COLUMN stat_case_hour.status IS '实例当前状态';
COMMENT ON COLUMN stat_case_hour.resolution IS '人工处理状态，没有异常记录时为空字符串';
COMMENT ON COLUMN stat_case_hour.case_count IS '当前维度组合的实例数';
CREATE INDEX IF NOT EXISTS idx_stat_case_scene ON stat_case_hour (app_id,scene_id,bucket_at);

CREATE TABLE IF NOT EXISTS stat_check_hour (
  bucket_at BIGINT NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_key VARCHAR(64) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  reason_code VARCHAR(256) NOT NULL,
  status VARCHAR(32) NOT NULL,
  required_flag BOOLEAN NOT NULL,
  check_count BIGINT NOT NULL,
  case_count BIGINT NOT NULL,
  PRIMARY KEY (bucket_at,app_id,scene_id,plan_key,check_id,reason_code,status,required_flag)
);
COMMENT ON TABLE stat_check_hour IS '异常规则小时聚合；只统计FAIL、ERROR、UNCOMPARABLE和SKIP';
COMMENT ON COLUMN stat_check_hour.bucket_at IS '实例创建时间所在小时桶下界';
COMMENT ON COLUMN stat_check_hour.app_id IS '应用标识';
COMMENT ON COLUMN stat_check_hour.scene_id IS '场景标识';
COMMENT ON COLUMN stat_check_hour.plan_key IS '不可变规则计划键';
COMMENT ON COLUMN stat_check_hour.plan_id IS '对外展示的规则计划标识';
COMMENT ON COLUMN stat_check_hour.check_id IS '检查项标识';
COMMENT ON COLUMN stat_check_hour.reason_code IS '异常原因码，缺失时为空字符串';
COMMENT ON COLUMN stat_check_hour.status IS '异常规则状态';
COMMENT ON COLUMN stat_check_hour.required_flag IS '规则是否必选';
COMMENT ON COLUMN stat_check_hour.check_count IS '当前维度组合的规则结果数';
COMMENT ON COLUMN stat_check_hour.case_count IS '当前维度组合影响的去重实例数';
CREATE INDEX IF NOT EXISTS idx_stat_check_scene ON stat_check_hour (app_id,scene_id,bucket_at);

CREATE TABLE IF NOT EXISTS stat_coverage_hour (
  bucket_at BIGINT NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_key VARCHAR(64) NOT NULL,
  coverage_level VARCHAR(8) NOT NULL,
  side VARCHAR(128) NOT NULL,
  declared_cases BIGINT NOT NULL,
  reported_cases BIGINT NOT NULL,
  declared_without_result BIGINT NOT NULL,
  undeclared_with_result BIGINT NOT NULL,
  expected_side_samples BIGINT NOT NULL,
  reported_side_samples BIGINT NOT NULL,
  PRIMARY KEY (bucket_at,app_id,scene_id,plan_key,coverage_level,side)
);
COMMENT ON TABLE stat_coverage_hour IS '采集覆盖率小时聚合；基于OPEN声明和RESULT到达事实计算';
COMMENT ON COLUMN stat_coverage_hour.bucket_at IS '实例创建时间所在小时桶下界';
COMMENT ON COLUMN stat_coverage_hour.app_id IS '应用标识';
COMMENT ON COLUMN stat_coverage_hour.scene_id IS '场景标识';
COMMENT ON COLUMN stat_coverage_hour.plan_key IS '不可变规则计划键';
COMMENT ON COLUMN stat_coverage_hour.coverage_level IS '统计级别：CASE实例级，SIDE数据侧级';
COMMENT ON COLUMN stat_coverage_hour.side IS '数据侧角色，实例级行为空字符串';
COMMENT ON COLUMN stat_coverage_hour.declared_cases IS '存在OPEN声明的实例数';
COMMENT ON COLUMN stat_coverage_hour.reported_cases IS '收到至少一侧RESULT的实例数';
COMMENT ON COLUMN stat_coverage_hour.declared_without_result IS '有声明但没有任何RESULT的实例数';
COMMENT ON COLUMN stat_coverage_hour.undeclared_with_result IS '未声明但直接上报RESULT的实例数';
COMMENT ON COLUMN stat_coverage_hour.expected_side_samples IS '声明实例按计划应报的数据侧样本数';
COMMENT ON COLUMN stat_coverage_hour.reported_side_samples IS '声明实例实际到达且属于应报侧的样本数';
CREATE INDEX IF NOT EXISTS idx_stat_coverage_scene ON stat_coverage_hour (app_id,scene_id,bucket_at);

CREATE INDEX IF NOT EXISTS idx_case_updated_cursor ON validation_case (updated_at,case_id);

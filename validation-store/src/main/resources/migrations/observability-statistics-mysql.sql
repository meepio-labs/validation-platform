-- Observability statistics aggregation.
-- Execute manually during a release window; the server never applies this file automatically.

CREATE TABLE IF NOT EXISTS stat_job_state (
  job_id VARCHAR(64) NOT NULL COMMENT '统计任务标识，当前每个物理库固定为platform',
  last_scanned_updated_at BIGINT NOT NULL COMMENT '上一条已扫描实例的更新时间，Unix毫秒',
  last_scanned_case_id VARCHAR(64) NOT NULL COMMENT '同更新时间时的上一条实例标识，组成稳定二元游标',
  completed_through BIGINT NOT NULL COMMENT '已完成聚合的数据时间上界，Unix毫秒，包含该值',
  last_run_at BIGINT NOT NULL COMMENT '最近一次成功运行时间',
  updated_at BIGINT NOT NULL COMMENT '水位最近更新时间',
  PRIMARY KEY (job_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='统计聚合任务水位；记录增量扫描游标和已完成数据时间上界';

CREATE TABLE IF NOT EXISTS stat_case_hour (
  bucket_at BIGINT NOT NULL COMMENT '小时桶下界，Unix毫秒，包含',
  app_id VARCHAR(128) NOT NULL COMMENT '应用标识',
  scene_id VARCHAR(128) NOT NULL COMMENT '场景标识',
  plan_key VARCHAR(64) NOT NULL COMMENT '不可变规则计划键',
  plan_id VARCHAR(128) NOT NULL COMMENT '对外展示的规则计划标识',
  stage VARCHAR(128) NOT NULL COMMENT '数据采集阶段',
  validation_type VARCHAR(32) NOT NULL COMMENT '校验类型',
  status VARCHAR(32) NOT NULL COMMENT '实例当前状态',
  resolution VARCHAR(16) NOT NULL COMMENT '人工处理状态，没有异常记录时为空字符串',
  case_count BIGINT NOT NULL COMMENT '当前维度组合的实例数',
  PRIMARY KEY (bucket_at,app_id,scene_id,plan_key,stage,validation_type,status,resolution),
  KEY idx_stat_case_scene (app_id,scene_id,bucket_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='对账实例小时聚合；按创建时间分桶，统计当前状态和处理状态';

CREATE TABLE IF NOT EXISTS stat_check_hour (
  bucket_at BIGINT NOT NULL COMMENT '实例创建时间所在小时桶下界',
  app_id VARCHAR(128) NOT NULL COMMENT '应用标识',
  scene_id VARCHAR(128) NOT NULL COMMENT '场景标识',
  plan_key VARCHAR(64) NOT NULL COMMENT '不可变规则计划键',
  plan_id VARCHAR(128) NOT NULL COMMENT '对外展示的规则计划标识',
  check_id VARCHAR(128) NOT NULL COMMENT '检查项标识',
  reason_code VARCHAR(256) NOT NULL COMMENT '异常原因码，缺失时为空字符串',
  status VARCHAR(32) NOT NULL COMMENT '异常规则状态',
  required_flag BOOLEAN NOT NULL COMMENT '规则是否必选',
  check_count BIGINT NOT NULL COMMENT '当前维度组合的规则结果数',
  case_count BIGINT NOT NULL COMMENT '当前维度组合影响的去重实例数',
  PRIMARY KEY (bucket_at,app_id,scene_id,plan_key,check_id,reason_code,status,required_flag),
  KEY idx_stat_check_scene (app_id,scene_id,bucket_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='异常规则小时聚合；只统计FAIL、ERROR、UNCOMPARABLE和SKIP';

CREATE TABLE IF NOT EXISTS stat_coverage_hour (
  bucket_at BIGINT NOT NULL COMMENT '实例创建时间所在小时桶下界',
  app_id VARCHAR(128) NOT NULL COMMENT '应用标识',
  scene_id VARCHAR(128) NOT NULL COMMENT '场景标识',
  plan_key VARCHAR(64) NOT NULL COMMENT '不可变规则计划键',
  coverage_level VARCHAR(8) NOT NULL COMMENT '统计级别：CASE实例级，SIDE数据侧级',
  side VARCHAR(128) NOT NULL COMMENT '数据侧角色，实例级行为空字符串',
  declared_cases BIGINT NOT NULL COMMENT '存在OPEN声明的实例数',
  reported_cases BIGINT NOT NULL COMMENT '收到至少一侧RESULT的实例数',
  declared_without_result BIGINT NOT NULL COMMENT '有声明但没有任何RESULT的实例数',
  undeclared_with_result BIGINT NOT NULL COMMENT '未声明但直接上报RESULT的实例数',
  expected_side_samples BIGINT NOT NULL COMMENT '声明实例按计划应报的数据侧样本数',
  reported_side_samples BIGINT NOT NULL COMMENT '声明实例实际到达且属于应报侧的样本数',
  PRIMARY KEY (bucket_at,app_id,scene_id,plan_key,coverage_level,side),
  KEY idx_stat_coverage_scene (app_id,scene_id,bucket_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='采集覆盖率小时聚合；基于OPEN声明和RESULT到达事实计算';

CREATE INDEX idx_case_updated_cursor ON validation_case (updated_at,case_id);

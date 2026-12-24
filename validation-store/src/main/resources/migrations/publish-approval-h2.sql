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

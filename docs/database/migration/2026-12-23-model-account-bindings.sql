-- ============================================================================
-- 2026-12-23 · 模型多账户绑定（号池）
--
-- 变更：
--   1) 新建 kb_model_accounts（模型可用账户绑定：权重 / 优先级 / 启停）；
--   2) kb_models 新增 account_selection_strategy（默认 WEIGHTED）；
--   3) 旧列 kb_models.provider_account_code 数据回填到 kb_model_accounts；
--   4) 删除旧索引 idx_models_provider_account 与旧列 provider_account_code。
--
-- 幂等：每步先查 information_schema 再动态执行，可重复执行。
-- 执行后读回 information_schema 核对表 / 列 / 索引。
-- 回滚：见 2026-12-23-model-account-bindings-rollback.sql
-- ============================================================================

CREATE TABLE IF NOT EXISTS kb_model_accounts (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  model_code VARCHAR(128) NOT NULL COMMENT '供应商模型业务码（kb_models.model_code）',
  provider_account_code VARCHAR(48) NOT NULL COMMENT '供应商账户业务码（kb_provider_accounts.code）',
  weight INT NOT NULL DEFAULT 100 COMMENT '权重（WEIGHTED 策略）',
  priority INT NOT NULL DEFAULT 100 COMMENT '优先级（PRIORITY 策略，越大越先）',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '启用状态（EnabledStatusEnum）：1-启用 0-停用',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_model_accounts (model_code, provider_account_code),
  KEY idx_model_accounts_model (model_code, status, priority),
  KEY idx_model_accounts_account (provider_account_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='供应商模型可用账户绑定';

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE kb_models ADD COLUMN account_selection_strategy VARCHAR(32) NOT NULL DEFAULT ''WEIGHTED'' COMMENT ''账户选择策略（ModelPoolSelectionStrategyEnum）：WEIGHTED/PRIORITY/RANDOM；一期不含 LEAST_LOAD'' AFTER billing_rule_code',
  'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_models' AND COLUMN_NAME = 'account_selection_strategy');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql = (SELECT IF(COUNT(*) > 0,
  'INSERT IGNORE INTO kb_model_accounts (model_code, provider_account_code, weight, priority, status) SELECT model_code, provider_account_code, 100, 100, 1 FROM kb_models WHERE provider_account_code IS NOT NULL AND provider_account_code <> ''''',
  'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_models' AND COLUMN_NAME = 'provider_account_code');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql = (SELECT IF(COUNT(*) > 0,
  'ALTER TABLE kb_models DROP INDEX idx_models_provider_account',
  'SELECT 1')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_models' AND INDEX_NAME = 'idx_models_provider_account');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql = (SELECT IF(COUNT(*) > 0,
  'ALTER TABLE kb_models DROP COLUMN provider_account_code',
  'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_models' AND COLUMN_NAME = 'provider_account_code');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

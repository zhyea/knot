-- ============================================================================
-- 2026-12-23 · 模型多账户绑定（号池）回滚
--
-- 变更：
--   1) kb_models 重建 provider_account_code 列与 idx_models_provider_account；
--   2) 按 kb_model_accounts 绑定首行（priority desc, id asc）回填主展示账户；
--   3) 删除 kb_model_accounts 与 account_selection_strategy。
--
-- 幂等：每步先查 information_schema 再动态执行，可重复执行。
-- ============================================================================

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE kb_models ADD COLUMN provider_account_code VARCHAR(48) NOT NULL DEFAULT '''' COMMENT ''所属供应商账户 code（kb_provider_accounts.code）'' AFTER id',
  'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_models' AND COLUMN_NAME = 'provider_account_code');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

UPDATE kb_models m
JOIN (
  SELECT model_code, provider_account_code
  FROM (
    SELECT model_code, provider_account_code,
           ROW_NUMBER() OVER (PARTITION BY model_code ORDER BY priority DESC, id ASC) AS rn
    FROM kb_model_accounts
  ) ranked
  WHERE ranked.rn = 1
) primary_account ON primary_account.model_code = m.model_code
SET m.provider_account_code = primary_account.provider_account_code
WHERE m.provider_account_code = '';

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE kb_models ADD INDEX idx_models_provider_account (provider_account_code)',
  'SELECT 1')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_models' AND INDEX_NAME = 'idx_models_provider_account');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

DROP TABLE IF EXISTS kb_model_accounts;

SET @sql = (SELECT IF(COUNT(*) > 0,
  'ALTER TABLE kb_models DROP COLUMN account_selection_strategy',
  'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_models' AND COLUMN_NAME = 'account_selection_strategy');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

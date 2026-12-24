-- ============================================================================
-- 2026-12-24 · 回滚：恢复 kb_provider_model_mappings.provider_account_code 与索引
--
-- 变更：
--   1) 新增 provider_account_code VARCHAR(48) NOT NULL DEFAULT ''；
--   2) 按模型主展示账户（kb_model_accounts priority desc, id asc 首行）回填；
--   3) 恢复索引 idx_provider_account_model 与 idx_logical_provider_model。
--
-- 幂等：每步先查 information_schema 再动态执行，可重复执行。
-- ============================================================================

SET @db := DATABASE();

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_model_mappings'
            AND COLUMN_NAME = 'provider_account_code') = 0,
        'ALTER TABLE kb_provider_model_mappings ADD COLUMN provider_account_code VARCHAR(48) NOT NULL DEFAULT '''' COMMENT ''供应商账户 code（kb_provider_accounts.code）'' AFTER logical_model_code',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

UPDATE kb_provider_model_mappings pm
JOIN (
    SELECT model_code, provider_account_code
    FROM (
        SELECT model_code, provider_account_code,
               ROW_NUMBER() OVER (PARTITION BY model_code ORDER BY priority DESC, id ASC) AS rn
        FROM kb_model_accounts
    ) ranked
    WHERE ranked.rn = 1
) primary_account ON primary_account.model_code = pm.model_code
SET pm.provider_account_code = primary_account.provider_account_code
WHERE pm.provider_account_code = '';

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_model_mappings'
            AND INDEX_NAME = 'idx_logical_provider_model') = 0,
        'ALTER TABLE kb_provider_model_mappings ADD INDEX idx_logical_provider_model (logical_model_code, provider_account_code, model_code)',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_model_mappings'
            AND INDEX_NAME = 'idx_provider_account_model') = 0,
        'ALTER TABLE kb_provider_model_mappings ADD INDEX idx_provider_account_model (provider_account_code, model_code, status)',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

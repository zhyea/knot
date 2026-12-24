-- ============================================================================
-- 2026-12-24 · 移除 kb_provider_model_mappings.provider_account_code
--
-- 背景：模型改为多账户绑定后，账户归属由 kb_model_accounts 表达，
--   映射表上的 provider_account_code 不再有写入来源（旧值仅等于模型旧单账户），
--   供应商展示改为经模型主展示账户派生。
--
-- 变更：
--   1) 删除索引 idx_provider_account_model；
--   2) 删除索引 idx_logical_provider_model；
--   3) 删除列 provider_account_code。
--
-- 幂等：每步先查 information_schema 再动态执行，可重复执行。
-- 执行后读回 information_schema 核对列 / 索引。
-- 回滚：见 2026-12-24-drop-provider-model-mapping-account-rollback.sql
-- ============================================================================

SET @db := DATABASE();

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_model_mappings'
            AND INDEX_NAME = 'idx_provider_account_model') > 0,
        'ALTER TABLE kb_provider_model_mappings DROP INDEX idx_provider_account_model',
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
            AND INDEX_NAME = 'idx_logical_provider_model') > 0,
        'ALTER TABLE kb_provider_model_mappings DROP INDEX idx_logical_provider_model',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_model_mappings'
            AND COLUMN_NAME = 'provider_account_code') > 0,
        'ALTER TABLE kb_provider_model_mappings DROP COLUMN provider_account_code',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

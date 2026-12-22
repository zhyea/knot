-- ============================================================================
-- 2026-12-20 · 回滚：移除 kb_provider_accounts.account_type 及索引
--
-- 幂等：列 / 索引不存在时执行 DO 0。回滚只丢失类型标签，不影响账户其余配置与引用关系。
-- ============================================================================

SET @db := DATABASE();

SET @idx := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_accounts'
            AND INDEX_NAME = 'idx_provider_accounts_type') > 0,
        'ALTER TABLE kb_provider_accounts DROP INDEX idx_provider_accounts_type',
        'DO 0')
);
PREPARE stmt FROM @idx;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_accounts'
            AND COLUMN_NAME = 'account_type') > 0,
        'ALTER TABLE kb_provider_accounts DROP COLUMN account_type',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

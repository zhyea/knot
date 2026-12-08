-- ============================================================================
-- 2026-12-08 · 回滚：移除 kb_routing_rules.is_deleted
--
-- 幂等：列不存在时执行 DO 0。回滚后已逻辑删除的行重新变成正常行（status 仍是 0，即停用），
-- 不会自动恢复成启用态；若要保留删除痕迹，回滚前先导出 is_deleted = 1 的 id 清单。
-- ============================================================================

SET @db := DATABASE();

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_routing_rules'
            AND COLUMN_NAME = 'is_deleted') > 0,
        'ALTER TABLE kb_routing_rules DROP COLUMN is_deleted',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

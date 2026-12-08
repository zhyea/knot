-- ============================================================================
-- 2026-12-08 · 路由规则逻辑删除
--
-- 变更：新增  kb_routing_rules.is_deleted TINYINT(1) NOT NULL DEFAULT 0
--   0-否（默认；存量行自动取 0，无需回填）  1-是（删除时同时置 status = 0）
--
-- 语义：
--   删除不做物理删除。行仍留在列表里，后端 order by is_deleted asc, id desc 沉到末尾，
--   前端按 row-deleted 浅红底标识，操作列只剩「日志 / 恢复」。
--   rule_code 唯一键不区分 is_deleted（uk_routing_rules_code），删除后同编码无法新建，只能恢复
--   —— 与 kb_billing_rules 同口径。
--   运行时解析 getEnabledByConsumerCodeAndRuleCode 追加 is_deleted = 0：删除即刻停止参与解析。
--   恢复只清 is_deleted，status 保持 0，需显式启用才生效。
--
-- 幂等：先查 information_schema 再决定是否 ALTER，可重复执行。
--   ⚠ 只覆盖 schema.sql 的 CREATE TABLE IF NOT EXISTS 补不上的存量库场景。
--
-- 上线顺序：先跑本脚本再发版。旧代码的 SELECT 不引用 is_deleted，加列不影响它；
--   反过来先发版则新代码的 SELECT 找不到 is_deleted，直接 Unknown column。脚本必须先行。
--
-- 回滚：见 2026-12-08-routing-rule-logical-delete-rollback.sql
--   （DROP COLUMN，已删除的行会重新变成正常行；已删除态的丢失不影响业务正确性）
-- ============================================================================

SET @db := DATABASE();

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_routing_rules'
            AND COLUMN_NAME = 'is_deleted') = 0,
        'ALTER TABLE kb_routing_rules ADD COLUMN is_deleted TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''逻辑删除：0-否 1-是；删除时同时置 status=0，恢复后保持停用'' AFTER status',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

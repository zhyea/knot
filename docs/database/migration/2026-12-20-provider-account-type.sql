-- ============================================================================
-- 2026-12-20 · 供应商账户类型字段
--
-- 变更：
--   1) kb_provider_accounts 新增 account_type VARCHAR(32) NOT NULL DEFAULT 'OTHER'
--      （ProviderAccountTypeEnum：OFFICIAL / OFFICIAL_TRANSFER / POOL / REVERSE /
--        RELAY / SELF_HOSTED / TRIAL / OTHER）
--   2) 新增索引 idx_provider_accounts_type（列表按类型筛选）
--   3) 存量种子账户按 code 回填：openrouter-jev → RELAY，其余 → OFFICIAL
--
-- 语义：account_type 是账户接入形态/账号来源的分类标签，仅供管理端展示与筛选；
--   网关配置快照会镜像该字段，但路由、鉴权、计费、频控均不消费。
--
-- 幂等：加列 / 加索引均先查 information_schema；回填限定 account_type = 'OTHER'
--   与固定 code 清单，可重复执行。
--
-- 上线顺序：先跑本脚本再发版。旧代码不引用 account_type，加列不影响它；
--   ⚠ 反过来先发版则新代码的 SELECT 找不到列，直接 Unknown column。
--
-- 回滚：见 2026-12-20-provider-account-type-rollback.sql
-- ============================================================================

SET @db := DATABASE();

SET @ddl := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_accounts'
            AND COLUMN_NAME = 'account_type') = 0,
        'ALTER TABLE kb_provider_accounts ADD COLUMN account_type VARCHAR(32) NOT NULL DEFAULT ''OTHER'' COMMENT ''账户类型（ProviderAccountTypeEnum）：OFFICIAL/OFFICIAL_TRANSFER/POOL/REVERSE/RELAY/SELF_HOSTED/TRIAL/OTHER'' AFTER code',
        'DO 0')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @idx := (
    SELECT IF(
        (SELECT COUNT(*) FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = @db
            AND TABLE_NAME = 'kb_provider_accounts'
            AND INDEX_NAME = 'idx_provider_accounts_type') = 0,
        'ALTER TABLE kb_provider_accounts ADD KEY idx_provider_accounts_type (account_type)',
        'DO 0')
);
PREPARE stmt FROM @idx;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

UPDATE kb_provider_accounts
SET account_type = CASE code WHEN 'openrouter-jev' THEN 'RELAY' ELSE 'OFFICIAL' END
WHERE account_type = 'OTHER'
  AND code IN ('openai-default', 'anthropic-default', 'deepseek-default', 'qwen-default',
               'aws-bedrock-runtime', 'aws-bedrock-mantle', 'openrouter-jev');

-- ============================================================================
-- 2026-12-23 · 统一模型兼容（替代）关系表
--
-- 变更：新增 kb_logical_model_compatibilities（来源统一模型 -> 可替代统一模型，有向、可启停）。
-- 语义：请求体 model = 来源统一模型 code 时，网关候选过滤同时接受承接统一模型名下的供应商模型；
--   仅影响请求 model 候选匹配，不改变路由规则目标、优先级与计费口径。
--
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。执行后读回 information_schema.tables 核对。
-- 回滚：见 2026-12-23-logical-model-compatibility-rollback.sql
-- ============================================================================

CREATE TABLE IF NOT EXISTS kb_logical_model_compatibilities (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  logical_model_code VARCHAR(128) NOT NULL COMMENT '请求方统一模型 code（kb_logical_models.model_code），被兼容/被替换方',
  compatible_logical_model_code VARCHAR(128) NOT NULL COMMENT '可替代的统一模型 code（kb_logical_models.model_code），承接方',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '启用状态（EnabledStatusEnum）：1-启用 0-停用；停用后请求前者不再接受后者候选',
  remark VARCHAR(255) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_lm_compat_pair (logical_model_code, compatible_logical_model_code),
  KEY idx_lm_compat_source (logical_model_code, status),
  KEY idx_lm_compat_target (compatible_logical_model_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='统一模型兼容（替代）关系';

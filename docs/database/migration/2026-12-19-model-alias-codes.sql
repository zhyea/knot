-- ============================================================================
-- 2026-12-19 · 供应商模型别名
--
-- 变更：新增 kb_model_aliases（id / model_code / alias_code / 时间列）
--   model_code  = kb_models.model_code（业务码，非主键 id）
--   alias_code  = 别名码；筛选模型时与 model_code 等效
--
-- 约束：
--   uk_model_alias (model_code, alias_code) 保证单模型内去重；
--   没有 alias_code 单列唯一键——不同模型允许设置相同别名。
--
-- 语义：
--   别名是管理侧元数据，不参与网关调用与路由解析（网关按 API Key + 规则编码路由，
--   请求体 model 参数只透传给上游）。列表 keyword 搜索会命中 alias_code。
--   模型改码时别名随新码迁移；逻辑删除不删别名，恢复后仍在。
--
-- 幂等：CREATE TABLE IF NOT EXISTS 可重复执行，不需要 information_schema 判断。
--
-- 上线顺序：先跑本脚本再发版，否则新代码的别名查询会找不到表。
--
-- 回滚：见 2026-12-19-model-alias-codes-rollback.sql
-- ============================================================================

CREATE TABLE IF NOT EXISTS kb_model_aliases (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  model_code VARCHAR(128) NOT NULL COMMENT '所属供应商模型业务码（kb_models.model_code），非主键 id',
  alias_code VARCHAR(128) NOT NULL COMMENT '别名码：筛选模型时与 model_code 等效；单模型内去重，跨模型可重复',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_model_alias (model_code, alias_code),
  KEY idx_model_alias_code (alias_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='供应商模型别名';

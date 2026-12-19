-- ============================================================================
-- 2026-12-19 · 路由调试预设：去掉请求体中的 model 占位符
--
-- 变更：内置预设（code LIKE 'builtin-%'）请求体里的 "model":"model-name", 去掉。
--
-- 语义：请求体 model 字段改为可选的供应商模型过滤条件（model_code）；占位符 model-name 会被网关
--   当成 model_code 过滤候选，必然无匹配（502 NO_ROUTING_TARGET）。
--   发往上游的模型标识仍由网关按路由目标（kb_models.upstream_model）覆盖。
--
-- 幂等：只匹配仍带占位符的行，可重复执行。
-- 回滚：无。占位符无业务意义，不恢复。
-- ============================================================================

UPDATE kb_test_request_presets
SET request_body = REPLACE(request_body, '"model":"model-name",', '')
WHERE code LIKE 'builtin-%'
  AND request_body LIKE '%"model":"model-name",%';

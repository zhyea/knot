# 路由规则 · 多维验证（批量用例 + 失败参数归因）方案

> 日期：2026-12-06 · 状态：已实现（本批）
> 关联：`docs/design/routing-test-drawer-jev-billing-verdict-design.md`（JEV 通道与降级纪律）、`docs/standards/rules/60-business-rules.md`

## 1. 要解决什么

现有「测试」抽屉是**深看一条**：响应体、流式区块、异步任务、计费裁判，全都围绕一次调用。
它回答不了另一个问题：**这条规则挂着的十几个预设用例，现在有几个通不过？卡在哪个参数上？**

「多维验证」只做三件事：

| # | 需求 | 实现 |
|---|---|---|
| 1 | 勾选多个预设用例并发执行 | 抽屉内多选表格 + 固定并发池（2/3/5，默认 3） |
| 2 | 只关注请求是否成功 | 只判 HTTP 2xx；响应体只在展开行作为证据展示 |
| 3 | 失败要结合请求体指出哪些参数导致错误 | 规则化归因（确定性）+ JEV 语义复核，输出「疑似参数 + 依据 + 来源」 |

与单条调试的分工：单条调试负责「这条为什么这么回」，多维验证负责「这一批哪儿断了」。

## 2. 链路

```
① 抽屉打开 → GET /api/routing-rules/{id}/debug-context
   拿逐目标协议 + 已按模型族/协议筛好的预设（与单条调试同源，前端不二次筛）
        │
② 勾选 N 条 → 并发池（默认 3 路）逐条：
   按预设 id 取详情 → stripModelField → POST 网关协议路径（Authorization + Rule）
        │  只判 2xx：成功 / 失败（含超时、网络失败）
        ▼
③ 只把失败用例（带请求体 + 响应原文）→ POST /api/routing-rules/{id}/test/diagnose
        ├─ 规则化归因：RoutingTestDiagnosisSupport（纯函数，确定性）
        └─ 语义复核：JevDiagnosisRunner → 网关 POST /v1/decisions（JEV）
        ▼
④ 抽屉渲染：分类标签 + 疑似参数表 + 协议校验未通过项 + 复核结论 + 实际请求体
```

**为什么执行放在浏览器**：批量验证要看网关真实行为，多一层管理端包装就多一层「谁改的请求体」的疑问；
且逐条实时状态、可中止、长耗时用例（视频）不会把整批拖进一个 HTTP 请求里。

**为什么归因放在后端**：协议必填/取值这类事实属于后端（与 `RoutingRuleDebugSupport` 的协议知识同源），
且规则化归因必须可单测；复核走 JEV 也要用服务端持有的裁判消费者凭据，密钥不下前端。

## 3. 归因口径

### 3.1 分类三态（`RoutingDiagnosisCauseEnum`，随 `/api/enum-options` 下发）

| code | 含义 | 判据 |
|---|---|---|
| `PARAMETER` | 参数问题 | 错误文本点名字段 / 协议校验不满足 / HTTP 413 |
| `NON_PARAMETER` | 非参数问题 | 401/403/404/405/408/429/5xx、网络失败、错误文本命中凭据/额度/路由类短语 |
| `UNDETERMINED` | 无法判定 | 400/422 但错误文本未点名任何字段，必填项也齐全 |

⭐ 只有 `PARAMETER` 才在界面上给出「疑似参数」；另两态显式展示「不是参数问题 / 无证据」。
把 401 说成「某个参数错了」比不给结论更有害——用户会照着改请求体，越改越远。

### 3.2 有效状态码

网关把上游 4xx 包成 502，响应体 `error.upstreamStatus` 带原状态码。归因先解包再判，
否则所有上游参数错误都会被误判成「网关异常」。与 `JevBillingJudge#resolveEffectiveStatus` 同一口径。

### 3.3 规则化证据（两类，都有出处）

1. **错误文本点名字段**：把错误信息里出现的参数名与请求体实际字段做**整词**匹配
   （`model` 不命中 `modelFamily`，`size` 不命中 `resize`），命中即列疑似参数，来源 `ERROR_TEXT`；
2. **协议校验**：按协议核对必填与取值，不满足即列疑似参数，来源 `PROTOCOL_RULE`。

协议校验表（`RoutingTestDiagnosisSupport#protocolChecks`）：

| 协议 | 校验项 |
|---|---|
| CHAT_COMPLETIONS | `messages` 非空数组且每项含 role/content；`temperature` 0~2；`top_p` 0~1；`max_tokens`/`max_completion_tokens` 正整数；`n` 1~128 |
| MESSAGES | `messages` 同上；`max_tokens` 必填正整数 |
| RESPONSES | `input` 必填；`max_output_tokens` 正整数 |
| COMPLETIONS / EMBEDDINGS / MODERATIONS | `prompt` / `input` / `input` 必填 |
| IMAGE_GENERATIONS | `prompt` 必填非空；`n` 1~10；`size` 为 `WxH` |
| IMAGE_EDITS | `prompt`、`image` 必填；`n` 1~10 |
| IMAGE_VARIATIONS | `image` 必填；`n` 1~10 |
| AUDIO_TRANSCRIPTIONS / TRANSLATIONS | `file` 必填 |
| AUDIO_SPEECH | `input`、`voice` 必填非空 |
| VIDEO_GENERATIONS | `prompt` 必填非空 |
| RERANK | `query` 必填、`documents` 非空数组；`top_n` 正整数 |
| DECISIONS | `state`、`questions` 必填 |

三态纪律：字段未提供且非必填 → `SKIP`（不充 PASS）；失败项才进疑似参数。

### 3.4 语义复核（JEV）

`state.cases[]` 每条带：`protocol` / `httpStatus` / `error`（截断 1200 字符）/ `requestBody`（截断副本）/
`ruleCause` / `ruleSuspects`。请求体副本裁剪：字符串 120 字符、数组 6 项、嵌套 3 层——图片 base64 不进题面。

每题两个 `choice`：

| 题 | 选项 |
|---|---|
| `case_n_field` | **候选字段路径**（来自请求体叶子字段，最多 12 条）+ `NONE` |
| `case_n_cause` | `PARAMETER` / `NON_PARAMETER` / `UNDETERMINED` |

⭐ 复核只能从候选里挑：模型无法编造请求体里不存在的字段名，界面上出现的每个路径都能在请求体里指到。
超过 6 条用例分批调用；任一批失败只降级该批。

降级纪律（同计费裁判）：未配置 `knot.jev.judge-rule-code`、规则/消费者缺失、401/402/413/429/5xx
一律 `available=false + reason`，**规则归因照常返回**。

## 4. 接口契约

### 4.1 `POST /api/routing-rules/{id}/test/diagnose`（权限沿用 `routing:rule:test`）

请求：

```json
{
  "cases": [
    {
      "presetId": 12,
      "presetName": "qwen-图像生成",
      "protocol": "IMAGE_GENERATIONS",
      "httpStatus": 400,
      "requestBody": {"prompt": "…", "n": 1},
      "responseBody": "{\"error\":{\"message\":\"…\"}}",
      "errorMessage": "…"
    }
  ]
}
```

响应（与入参同序）：

```json
[
  {
    "presetId": 12,
    "cause": "PARAMETER",
    "summary": "疑似请求体参数导致失败：prompt",
    "suspects": [{"path": "prompt", "value": null, "reason": "协议要求「必填且非空」，当前不满足：请求体缺少该字段", "source": "PROTOCOL_RULE"}],
    "checks": [{"path": "prompt", "rule": "必填且非空", "status": "FAIL", "detail": "请求体缺少该字段"}],
    "review": {"available": false, "reason": "复核未配置：knot.jev.judge-rule-code 缺失", "summary": null, "answers": []}
  }
]
```

上限：单次 20 条（超出 400，要求分批）；2xx 用例不进复核通道。

## 5. 前端

| 位置 | 内容 |
|---|---|
| 列表行操作 | 新增「多维验证」图标（`DataAnalysis`），独立抽屉 `RoutingRuleBatchTestDrawer` |
| 抽屉 | 目标下拉（全部目标 + 各目标）→ 用例多选表 → 并发数 → 开始/停止 → 汇总条 → 行内展开归因 |
| 单条超时 | 120s（`postGatewayJson` 新增可选 `timeoutMs`；不设上限时一条不返回的用例会长期占用并发位） |
| 中止 | 停止按钮 abort 在途 XHR，未派发用例计「已停止」，不再补发 |
| 关闭 | 必须 abort：否则并发池会继续打网关并往已关闭界面写状态 |

并发池抽成 `utils/concurrency.ts`（纯逻辑，6 例单测）：固定并发、worker 抛错不吞后续、中止后不再派发。

## 6. 门禁与未验证项

| 项 | 结果 |
|---|---|
| `mvn -f knot-server/pom.xml test` | 见当日日志（含新增 `RoutingTestDiagnosisSupportTest` 13 例、`JevDiagnosisRunnerTest` 7 例） |
| `npx vue-tsc --noEmit --noUnusedLocals` | 通过 |
| `npx vite build --emptyOutDir false` | 通过 |
| `npx vitest run` | 671/672；`AsyncTaskProfileFormDrawer.test.ts` 一例失败，**与本次改动无关**（未触碰该组件，单独复跑同样失败，属存量） |

未验证（需真实 Key / 真实环境）：

- JEV 复核的真实模型输出质量（只验证了题面构造、答案解析、四种降级路径）；
- 并发池在真实网关下的限流表现（并发 5 时是否触发上游 429 未实测）。

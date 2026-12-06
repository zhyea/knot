<template>
  <el-drawer
    :model-value="modelValue"
    :title="drawerTitle"
    size="1180px"
    class="drawer-with-scrollbar routing-batch-test-drawer"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
    @closed="onClosed"
  >
    <el-scrollbar max-height="calc(100vh - 140px)">
      <div class="batch-test">
        <section class="batch-panel">
          <div class="batch-panel__head">
            <div>
              <h3>用例选择</h3>
              <p>勾选多条预设用例并发执行，只判定请求是否成功；失败用例自动做参数归因。</p>
            </div>
            <el-tag size="small" type="info" effect="plain">单条超时 {{ CASE_TIMEOUT_LABEL }}</el-tag>
          </div>

          <div class="batch-toolbar">
            <el-select v-model="targetKey" class="batch-toolbar__target" @change="onTargetChange">
              <el-option label="全部目标" :value="ALL_TARGETS_KEY"/>
              <el-option
                v-for="target in targetOptions"
                :key="target.key"
                :label="target.label"
                :value="target.key"
              />
            </el-select>
            <el-select v-model="concurrency" class="batch-toolbar__concurrency" :disabled="running">
              <el-option v-for="size in CONCURRENCY_OPTIONS" :key="size" :label="`并发 ${size}`" :value="size"/>
            </el-select>
            <el-button size="small" :disabled="running || !cases.length" @click="selectAll">全选</el-button>
            <el-button size="small" :disabled="running || !selectedIds.size" @click="clearSelection">清空</el-button>
            <div class="batch-toolbar__spacer"/>
            <el-tooltip :content="startDisabledReason" :disabled="!startDisabledReason" placement="top">
              <span>
                <el-button
                  type="primary"
                  :icon="VideoPlay"
                  :disabled="!!startDisabledReason"
                  :loading="running"
                  @click="start"
                >开始验证</el-button>
              </span>
            </el-tooltip>
            <el-button v-if="running" type="danger" :icon="CircleClose" @click="stop">停止</el-button>
          </div>

          <div v-if="!secretKeyReady" class="batch-tip batch-tip--warning">
            <el-icon><WarningFilled/></el-icon>
            <span>{{ MISSING_SECRET_MESSAGE }}</span>
          </div>

          <div v-if="summary.ran" class="batch-summary">
            <span class="batch-summary__item">已执行 <strong>{{ summary.executed }}</strong> / {{ summary.total }}</span>
            <span class="batch-summary__item batch-summary__item--success">成功 {{ summary.success }}</span>
            <span class="batch-summary__item batch-summary__item--failed">失败 {{ summary.failed }}</span>
            <span v-if="summary.stopped" class="batch-summary__item">已停止 {{ summary.stopped }}</span>
            <span class="batch-summary__item">总耗时 {{ summary.elapsedLabel }}</span>
          </div>

          <el-table
            ref="caseTable"
            v-loading="contextLoading"
            :data="cases"
            row-key="presetId"
            border
            size="small"
            class="batch-table"
            empty-text="当前作用域没有可用预设用例"
            @selection-change="onSelectionChange"
          >
            <el-table-column type="selection" width="46" :selectable="() => !running"/>
            <el-table-column type="expand" width="40">
              <template #default="{row}">
                <div class="batch-detail">
                  <div v-if="row.status === 'pending'" class="batch-detail__empty">尚未执行</div>
                  <template v-else>
                    <div class="batch-detail__head">
                      <span class="batch-detail__title">失败归因</span>
                      <el-tag v-if="row.diagnosis" size="small" :type="causeTagType(row.diagnosis.cause)">
                        {{ causeLabel(row.diagnosis.cause) }}
                      </el-tag>
                      <span v-else-if="row.status === 'failed'" class="batch-detail__pending">
                        {{ diagnosing ? "归因中…" : diagnosisError || "未取得归因结果" }}
                      </span>
                      <span v-else class="batch-detail__pending">
                        {{ row.status === "stopped" ? "已中止，未判定" : "请求成功，无需归因" }}
                      </span>
                    </div>

                    <template v-if="row.diagnosis">
                      <p class="batch-detail__summary">{{ row.diagnosis.summary }}</p>

                      <div v-if="row.diagnosis.suspects.length" class="batch-detail__block">
                        <span class="batch-detail__label">疑似参数</span>
                        <el-table :data="row.diagnosis.suspects" size="small" border class="batch-detail__table">
                          <el-table-column label="参数" min-width="200">
                            <template #default="{row: suspect}">
                              <code class="batch-detail__path">{{ suspect.path }}</code>
                            </template>
                          </el-table-column>
                          <el-table-column label="当前值" min-width="150" show-overflow-tooltip>
                            <template #default="{row: suspect}">{{ suspect.value || "—" }}</template>
                          </el-table-column>
                          <el-table-column label="依据" min-width="260" show-overflow-tooltip>
                            <template #default="{row: suspect}">{{ suspect.reason }}</template>
                          </el-table-column>
                          <el-table-column label="来源" width="110" align="center">
                            <template #default="{row: suspect}">
                              <el-tag size="small" effect="plain">{{ sourceLabel(suspect.source) }}</el-tag>
                            </template>
                          </el-table-column>
                        </el-table>
                      </div>

                      <div v-if="failedChecks(row.diagnosis).length" class="batch-detail__block">
                        <span class="batch-detail__label">协议校验未通过</span>
                        <ul class="batch-detail__checks">
                          <li v-for="check in failedChecks(row.diagnosis)" :key="check.path + check.rule">
                            <code class="batch-detail__path">{{ check.path }}</code>
                            <span class="batch-detail__check-rule">{{ check.rule }}</span>
                            <span class="batch-detail__check-detail">{{ check.detail }}</span>
                          </li>
                        </ul>
                      </div>

                      <div class="batch-detail__block">
                        <span class="batch-detail__label">语义复核</span>
                        <p v-if="row.diagnosis.review.available" class="batch-detail__review">
                          {{ row.diagnosis.review.summary || "复核已完成" }}
                        </p>
                        <p v-else class="batch-detail__review batch-detail__review--muted">
                          复核不可用：{{ row.diagnosis.review.reason || "未配置复核通道" }}（规则归因不受影响）
                        </p>
                      </div>
                    </template>

                    <div class="batch-detail__block">
                      <span class="batch-detail__label">错误信息</span>
                      <pre class="batch-detail__code">{{ row.errorMessage || "（无错误摘要）" }}</pre>
                    </div>
                    <div v-if="row.requestBody" class="batch-detail__block">
                      <span class="batch-detail__label">实际请求体</span>
                      <pre class="batch-detail__code">{{ prettyBody(row.requestBody) }}</pre>
                    </div>
                  </template>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="用例" min-width="220" show-overflow-tooltip>
              <template #default="{row}">{{ row.name }}</template>
            </el-table-column>
            <el-table-column label="协议" width="160" show-overflow-tooltip>
              <template #default="{row}">{{ protocolLabel(row.protocol) }}</template>
            </el-table-column>
            <el-table-column label="模型族" width="130" show-overflow-tooltip>
              <template #default="{row}">{{ row.modelFamily || "通用" }}</template>
            </el-table-column>
            <el-table-column label="状态" width="110" align="center">
              <template #default="{row}">
                <el-tag size="small" :type="statusTagType(row.status)">{{ statusLabel(row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="HTTP" width="80" align="center">
              <template #default="{row}">{{ row.httpStatus ?? "—" }}</template>
            </el-table-column>
            <el-table-column label="耗时" width="90" align="center">
              <template #default="{row}">{{ row.elapsedMs == null ? "—" : `${(row.elapsedMs / 1000).toFixed(1)}s` }}</template>
            </el-table-column>
          </el-table>
        </section>
      </div>
    </el-scrollbar>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">关闭</el-button>
    </template>
  </el-drawer>
</template>

<script setup lang="ts">
import {computed, reactive, ref, watch, type PropType} from "vue";
import {CircleClose, VideoPlay, WarningFilled} from "@element-plus/icons-vue";
import {ElMessage} from "element-plus";
import {
  diagnoseRoutingRuleTest,
  getRoutingRuleDebugContext,
  getTestRequestPreset,
  testRoutingRule,
  type RoutingDiagnosisCasePayload,
  type RoutingDiagnosisCheck,
  type RoutingDiagnosisResult
} from "@/api/routing";
import {gatewayBaseUrl} from "@/composables/useTestRequestComposition";
import {useDebugCapabilities} from "@/composables/useDebugCapabilities";
import {useEnumOptions} from "@/composables/useEnumOptions";
import {runWithConcurrency} from "@/utils/concurrency";
import {isAbortError, safeParseTemplate, stripModelField} from "@/utils/routingTestPayload";
import {serializeBody} from "@/utils/routingTestError";
import {displayText} from "@/utils/format";
import type {Dict} from "@/types";

/**
 * 路由规则「多维验证」抽屉：勾选多条预设用例并发执行，只判成功/失败，
 * 失败用例自动做「规则化归因 + JEV 语义复核」。
 *
 * <p>与单条调试抽屉（{@code RoutingRuleTestDrawer}）的分工：</p>
 * <ul>
 *   <li>调试抽屉 = 深看一条：响应体、流式区块、计费裁判、异步任务；</li>
 *   <li>本抽屉 = 扫一批：只看请求通不通，不通就指出「哪个参数害的」。</li>
 * </ul>
 *
 * <p>执行位置沿用调试链路——浏览器直连网关（带消费者密钥 + Rule 头），不经过管理端包装接口：
 * 批量验证要看的是网关真实行为，多一层代理就多一层「是谁改的请求体」的疑问。</p>
 */

/** 「全部目标」哨兵：协议/预设取所有目标的并集（与调试抽屉同一约定） */
const ALL_TARGETS_KEY = "__ALL__";

const CONCURRENCY_OPTIONS = [2, 3, 5];

/** 单条用例超时：视频类提交也要能等到回执，但必须给上限，否则不返回的用例会一直占着并发位 */
const CASE_TIMEOUT_MS = 120_000;
const CASE_TIMEOUT_LABEL = "120s";

const MISSING_SECRET_MESSAGE =
  "该规则未绑定消费者，或取不到消费者密钥，无法发起验证。请到「消费者」页确认后重新打开本抽屉。";

const props = defineProps({
  modelValue: {type: Boolean, default: false},
  ruleId: {type: Number as PropType<number | null>, default: null},
  ruleName: {type: String, default: ""},
  ruleCode: {type: String, default: ""},
  secretKey: {type: String, default: ""}
});

const emit = defineEmits(["update:modelValue"]);

const {labelOf: enumLabelOf} = useEnumOptions();
const {loadOptions: loadDebugCapabilities, canonicalOf, gatewayPathOf} = useDebugCapabilities();

type CaseStatus = "pending" | "running" | "success" | "failed" | "stopped";

interface BatchCase {
  presetId: number;
  name: string;
  protocol: string;
  modelFamily: string | null;
  status: CaseStatus;
  httpStatus: number | null;
  elapsedMs: number | null;
  errorMessage: string;
  responseBody: string;
  requestBody: Dict | null;
  diagnosis: RoutingDiagnosisResult | null;
}

interface TargetOption {
  key: string;
  label: string;
}

const drawerTitle = computed(() => {
  const name = props.ruleName?.trim();
  return name ? `多维验证 — ${name}` : "多维验证";
});

const secretKeyReady = computed(() => !!props.secretKey?.trim());

const contextLoading = ref(false);
const running = ref(false);
const diagnosing = ref(false);
const diagnosisError = ref("");

const targetKey = ref(ALL_TARGETS_KEY);
const concurrency = ref(3);

/** 目标 key → 该目标作用域内后端已筛好的预设（与调试抽屉同源：不在前端二次筛选） */
const presetsByTarget = ref<Record<string, BatchCase[]>>({});
const allPresets = ref<BatchCase[]>([]);
const targetOptions = ref<TargetOption[]>([]);

/** 当前作用域下的用例（同一个数组实例长期复用：选中态与行状态都挂在行对象上） */
const cases = ref<BatchCase[]>([]);
const selectedIds = ref<Set<number>>(new Set());
interface CaseTableExposed {
  clearSelection?: () => void;
  toggleRowSelection?: (row: BatchCase, selected?: boolean) => void;
}

const caseTable = ref<CaseTableExposed | null>(null);

let abortController: AbortController | null = null;

const summary = reactive({
  ran: false,
  total: 0,
  executed: 0,
  success: 0,
  failed: 0,
  stopped: 0,
  elapsedLabel: "0.0s"
});

const startDisabledReason = computed(() => {
  if (!props.ruleId) return "未指定规则";
  if (!secretKeyReady.value) return "缺少消费者密钥";
  if (!selectedIds.value.size) return "请先勾选至少一条用例";
  if (running.value) return "正在执行";
  return "";
});

// ===================== 载入 =====================

watch(
  () => [props.modelValue, props.ruleId, props.secretKey],
  async ([visible]) => {
    if (!visible) {
      return;
    }
    resetAll();
    await Promise.all([loadDebugCapabilities(), loadContext()]);
  }
);

function resetAll() {
  abortController?.abort();
  abortController = null;
  running.value = false;
  diagnosing.value = false;
  diagnosisError.value = "";
  targetKey.value = ALL_TARGETS_KEY;
  concurrency.value = 3;
  presetsByTarget.value = {};
  allPresets.value = [];
  targetOptions.value = [];
  cases.value = [];
  selectedIds.value = new Set();
  summary.ran = false;
  summary.total = 0;
  summary.executed = 0;
  summary.success = 0;
  summary.failed = 0;
  summary.stopped = 0;
  summary.elapsedLabel = "0.0s";
}

async function loadContext() {
  contextLoading.value = true;
  try {
    if (props.ruleId == null) {
      return;
    }
    const context = await getRoutingRuleDebugContext(props.ruleId);
    if (!context) {
      throw new Error("调试上下文为空");
    }
    const options: TargetOption[] = [];
    const byTarget: Record<string, BatchCase[]> = {};
    for (const item of context.targets || []) {
      if (item?.targetId == null) {
        continue;
      }
      const key = `${String(item.targetType || "MODEL").trim().toUpperCase()}:${item.targetId}`;
      options.push({key, label: targetLabel(item)});
      byTarget[key] = (item.presets || []).map(toCase);
    }
    targetOptions.value = options;
    presetsByTarget.value = byTarget;
    allPresets.value = (context.presets || []).map(toCase);
    applyScope();
  } catch {
    ElMessage.error("多维验证上下文加载失败");
    emit("update:modelValue", false);
  } finally {
    contextLoading.value = false;
  }
}

function toCase(item: {id: number; name: string; protocolCode: string; modelFamily: string | null}): BatchCase {
  return {
    presetId: Number(item.id),
    name: item.name || `#${item.id}`,
    protocol: item.protocolCode || "",
    modelFamily: item.modelFamily ?? null,
    status: "pending",
    httpStatus: null,
    elapsedMs: null,
    errorMessage: "",
    responseBody: "",
    requestBody: null,
    diagnosis: null
  };
}

function targetLabel(item: {targetName?: string | null; targetCode?: string | null; targetId: number; primary?: boolean}) {
  const name = item.targetName || item.targetCode || `#${item.targetId}`;
  return item.primary ? `${name}（主）` : name;
}

/** 切换目标：换一批用例（选中态清空，避免跨作用域的 id 残留） */
function onTargetChange() {
  applyScope();
}

function applyScope() {
  const next = targetKey.value === ALL_TARGETS_KEY
    ? allPresets.value
    : presetsByTarget.value[targetKey.value] || [];
  // 换作用域 = 换一批待验用例：上一轮的状态与归因不能跟过来（否则汇总数与行状态对不上）
  next.forEach(resetCaseState);
  cases.value = next;
  selectedIds.value = new Set();
  resetSummary();
  caseTable.value?.clearSelection?.();
}

function resetSummary() {
  summary.ran = false;
  summary.total = 0;
  summary.executed = 0;
  summary.success = 0;
  summary.failed = 0;
  summary.stopped = 0;
  summary.elapsedLabel = "0.0s";
}

// ===================== 选择 =====================

function onSelectionChange(rows: BatchCase[]) {
  selectedIds.value = new Set(rows.map((row) => row.presetId));
}

function selectAll() {
  selectedIds.value = new Set(cases.value.map((item) => item.presetId));
  // el-table 的选中态归组件所有：必须逐行调用才能与我们的 id 集合一致
  cases.value.forEach((item) => caseTable.value?.toggleRowSelection?.(item, true));
}

function clearSelection() {
  selectedIds.value = new Set();
  caseTable.value?.clearSelection?.();
}

// ===================== 执行 =====================

async function start() {
  if (startDisabledReason.value || props.ruleId == null) {
    return;
  }
  const picked = cases.value.filter((item) => selectedIds.value.has(item.presetId));
  if (!picked.length) {
    return;
  }
  picked.forEach(resetCaseState);
  resetSummary();
  summary.ran = true;
  summary.total = picked.length;

  abortController = new AbortController();
  running.value = true;
  diagnosing.value = false;
  diagnosisError.value = "";
  const startedAt = Date.now();
  let settled = 0;
  // 进度条按「已落地条数」推进：并发池不保证顺序，逐条完成才能反映真实进度
  const onSettled = () => {
    settled += 1;
    summary.executed = settled;
    summary.success = picked.filter((item) => item.status === "success").length;
    summary.failed = picked.filter((item) => item.status === "failed").length;
    summary.stopped = picked.filter((item) => item.status === "stopped").length;
  };

  try {
    await runWithConcurrency(
      picked,
      (item) => runCase(item, abortController!.signal),
      {limit: concurrency.value, signal: abortController.signal, onSettled}
    );
  } finally {
    running.value = false;
    summary.elapsedLabel = `${((Date.now() - startedAt) / 1000).toFixed(1)}s`;
    abortController = null;
  }

  await diagnoseFailures(picked);
}

function resetCaseState(item: BatchCase) {
  item.status = "pending";
  item.httpStatus = null;
  item.elapsedMs = null;
  item.errorMessage = "";
  item.responseBody = "";
  item.requestBody = null;
  item.diagnosis = null;
}

/** 单条用例：载预设详情 → 发网关 → 只判 2xx 为成功 */
async function runCase(item: BatchCase, signal: AbortSignal): Promise<void> {
  if (signal.aborted) {
    item.status = "stopped";
    return;
  }
  item.status = "running";
  const startedAt = Date.now();
  try {
    const detail = await getTestRequestPreset(item.presetId);
    const parsed = safeParseTemplate(detail?.requestBody || "{}");
    if (parsed.error) {
      item.status = "failed";
      item.errorMessage = "预设请求体不是合法 JSON，未发出请求";
      return;
    }
    const body = stripModelField((parsed.value || {}) as Dict);
    item.requestBody = body;
    const response = await testRoutingRule(
      requestUrlOf(item.protocol),
      body,
      requestHeaders(),
      signal,
      CASE_TIMEOUT_MS
    );
    item.httpStatus = response.status;
    item.status = "success";
  } catch (error) {
    if (isAbortError(error)) {
      item.status = "stopped";
      return;
    }
    const err = (error ?? {}) as Dict;
    item.httpStatus = typeof err?.response?.status === "number" ? err.response.status : null;
    item.status = "failed";
    item.errorMessage = String(err?.message || "请求失败");
    item.responseBody = serializeBody(err?.response?.data ?? "");
  } finally {
    item.elapsedMs = Date.now() - startedAt;
  }
}

function requestUrlOf(protocol: string): string {
  return `${gatewayBaseUrl()}${gatewayPathOf(canonicalOf(protocol))}`;
}

/** 批量验证固定用同一套头：密钥与规则来自抽屉入参，不开放表格编辑（那是单条调试的职责） */
function requestHeaders(): Record<string, string> {
  return {
    Authorization: `Bearer ${props.secretKey.trim()}`,
    Rule: props.ruleCode.trim(),
    "Content-Type": "application/json",
    Accept: "application/json"
  };
}

function stop() {
  abortController?.abort();
}

// ===================== 归因 =====================

/** 只把失败且拿到请求体的用例送归因：没有请求体就无从「结合请求体分析」 */
async function diagnoseFailures(picked: BatchCase[]): Promise<void> {
  const failed = picked.filter((item) => item.status === "failed" && item.requestBody);
  if (!failed.length || props.ruleId == null) {
    return;
  }
  diagnosing.value = true;
  diagnosisError.value = "";
  try {
    const payload: RoutingDiagnosisCasePayload[] = failed.map((item) => ({
      presetId: item.presetId,
      presetName: item.name,
      protocol: canonicalOf(item.protocol),
      httpStatus: item.httpStatus,
      requestBody: item.requestBody || {},
      responseBody: item.responseBody,
      errorMessage: item.errorMessage
    }));
    const results = await diagnoseRoutingRuleTest(props.ruleId, payload);
    const byPreset = new Map<number, RoutingDiagnosisResult>();
    (results || []).forEach((item) => {
      if (item?.presetId != null) {
        byPreset.set(Number(item.presetId), item);
      }
    });
    failed.forEach((item) => {
      item.diagnosis = byPreset.get(item.presetId) || null;
    });
  } catch (error) {
    diagnosisError.value = String((error as Dict)?.message || "失败归因请求失败");
  } finally {
    diagnosing.value = false;
  }
}

// ===================== 展示 =====================

function protocolLabel(protocol: string): string {
  const code = canonicalOf(protocol);
  if (!code) return "—";
  return enumLabelOf("ModelApiProtocolEnum", code, code);
}

function causeLabel(cause: string): string {
  return enumLabelOf("RoutingDiagnosisCauseEnum", cause, cause || "未判定");
}

function causeTagType(cause: string): "danger" | "warning" | "info" {
  if (cause === "PARAMETER") return "danger";
  if (cause === "NON_PARAMETER") return "warning";
  return "info";
}

function sourceLabel(source: string): string {
  if (source === "ERROR_TEXT") return "错误文本";
  if (source === "PROTOCOL_RULE") return "协议校验";
  if (source === "LLM") return "复核";
  return displayText(source);
}

function failedChecks(result: RoutingDiagnosisResult): RoutingDiagnosisCheck[] {
  return (result.checks || []).filter((check) => check.status === "FAIL");
}

function statusLabel(status: CaseStatus): string {
  switch (status) {
    case "running":
      return "执行中";
    case "success":
      return "成功";
    case "failed":
      return "失败";
    case "stopped":
      return "已停止";
    default:
      return "待执行";
  }
}

function statusTagType(status: CaseStatus): "info" | "warning" | "success" | "danger" {
  switch (status) {
    case "running":
      return "warning";
    case "success":
      return "success";
    case "failed":
      return "danger";
    default:
      return "info";
  }
}

function prettyBody(body: Dict): string {
  try {
    return JSON.stringify(body, null, 2);
  } catch {
    return String(body);
  }
}

// ===================== 生命周期 =====================

/** 关闭抽屉必须中止在途请求：否则并发池还会继续打网关，并把结果写进已关闭的界面 */
function onClosed() {
  abortController?.abort();
  abortController = null;
  running.value = false;
  diagnosing.value = false;
  diagnosisError.value = "";
  cases.value = [];
  selectedIds.value = new Set();
  resetSummary();
}
</script>

<style scoped>
.batch-test {
  display: grid;
  gap: 12px;
}

.batch-panel {
  padding: 12px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
  background: var(--el-fill-color-blank);
}

.batch-panel__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.batch-panel__head h3 {
  margin: 0 0 4px;
  color: var(--el-text-color-primary);
  font-size: var(--el-font-size-base, 13px);
  font-weight: 600;
}

.batch-panel__head p {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.batch-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.batch-toolbar__target {
  width: 240px;
}

.batch-toolbar__concurrency {
  width: 110px;
}

.batch-toolbar__spacer {
  flex: 1 1 auto;
}

.batch-tip {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-bottom: 10px;
  padding: 8px 10px;
  border-radius: 4px;
  font-size: 12px;
  line-height: 1.5;
}

.batch-tip--warning {
  border: 1px solid var(--el-color-warning-light-5);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
}

.batch-tip .el-icon {
  margin-top: 2px;
  flex: 0 0 auto;
}

.batch-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  margin-bottom: 10px;
  padding: 8px 12px;
  border-radius: 6px;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-regular);
  font-size: 12px;
}

.batch-summary__item--success {
  color: var(--el-color-success);
}

.batch-summary__item--failed {
  color: var(--el-color-danger);
}

.batch-table {
  width: 100%;
}

/* 展开区：归因是结论 + 证据，行内可读即可，不做成弹窗 */
.batch-detail {
  display: grid;
  gap: 8px;
  padding: 10px 14px 12px;
  background: var(--el-fill-color-lighter);
}

.batch-detail__head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.batch-detail__title {
  color: var(--el-text-color-primary);
  font-size: 12px;
  font-weight: 600;
}

.batch-detail__pending {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.batch-detail__empty {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.batch-detail__summary {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 12px;
  line-height: 1.6;
}

.batch-detail__block {
  display: grid;
  gap: 4px;
}

.batch-detail__label {
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.batch-detail__path {
  color: var(--el-color-danger);
  font-family: Consolas, "Courier New", monospace;
  font-size: 12px;
}

.batch-detail__table {
  width: 100%;
}

.batch-detail__checks {
  display: grid;
  gap: 4px;
  margin: 0;
  padding-left: 16px;
  color: var(--el-text-color-regular);
  font-size: 12px;
  line-height: 1.5;
}

.batch-detail__check-rule {
  margin: 0 6px;
  color: var(--el-text-color-secondary);
}

.batch-detail__check-detail {
  color: var(--el-color-danger);
}

.batch-detail__review {
  margin: 0;
  color: var(--el-text-color-regular);
  font-size: 12px;
  line-height: 1.6;
}

.batch-detail__review--muted {
  color: var(--el-text-color-secondary);
}

.batch-detail__code {
  margin: 0;
  padding: 8px 10px;
  max-height: 240px;
  overflow: auto;
  border-radius: 4px;
  background: var(--el-fill-color-blank);
  color: var(--el-text-color-regular);
  font-family: Consolas, "Courier New", monospace;
  font-size: 12px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>

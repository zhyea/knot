<template>
  <el-drawer
    :model-value="modelValue"
    :title="isEdit ? '编辑供应商模型' : '新建供应商模型'"
    size="62%"
    class="drawer-with-scrollbar"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
    @closed="onClosed"
  >
    <el-scrollbar max-height="calc(100vh - 140px)">
      <el-form v-loading="detailLoading" :model="form" label-width="110px" class="model-form">
        <div class="slot-body model-section">
          <div class="section-head">
            <div>
              <h3>基础信息</h3>
              <p>维护供应商模型编码、统一模型、上游模型、版本以及上游基础地址；名称与类型由绑定的统一模型派生。</p>
            </div>
            <el-form-item label="启用" class="inline-switch">
              <el-switch v-model="form.enabled" :before-change="beforeEnableChange"/>
            </el-form-item>
          </div>

          <el-row :gutter="16" class="form-grid">
            <el-col :span="13">
              <el-form-item label="模型编码" required :error="modelCodeError">
                <el-input
                  v-model="form.modelCode"
                  placeholder="请输入供应商模型编码"
                  maxlength="128"
                  show-word-limit
                  :disabled="modelCodeChecking"
                  :readonly="codeLocked"
                  @blur="onModelCodeBlur"
                />
                <div v-if="codeLocked" class="form-tip">{{ codeLockHint }}</div>
              </el-form-item>
            </el-col>
            <el-col :span="11">
              <el-form-item label="版本">
                <el-input v-model="form.version" placeholder="如 v2026092910 或 1.0.0" @focus="fillVersionOnFocus">
                  <template #append>
                    <el-button :icon="RefreshRight" aria-label="生成最新版本" title="生成最新版本"
                               @click="refreshVersion"/>
                  </template>
                </el-input>
              </el-form-item>
            </el-col>
          </el-row>

          <el-row :gutter="16" class="form-grid">
            <el-col :span="13">
              <el-form-item label="统一模型" required>
                <RemoteEntitySelect
                  v-model="form.logicalModelCode"
                  :load-function="loadLogicalModelOptions"
                  placeholder="请选择统一模型"
                  style="width: 100%"
                />
              </el-form-item>
            </el-col>
          </el-row>

          <el-row :gutter="16" class="form-grid">
            <el-col :span="24">
              <el-form-item label="Base Path">
                <el-input v-model="form.basePath" placeholder="/endpoint-id（可选，留空表示无前缀）"/>
                <div v-if="accountBaseUrl" class="form-tip">
                  上游地址：{{ accountBaseUrl }}（由供应商账户维护，此处只填模型专属路径前缀）
                </div>
              </el-form-item>
            </el-col>
          </el-row>

          <el-row :gutter="16" class="form-grid">
            <el-col :span="24">
              <el-form-item label="上游模型" required>
                <el-input
                  v-model="form.upstreamModel"
                  placeholder="向上游请求时使用的 model，如 gpt-4o"
                  maxlength="128"
                  show-word-limit
                />
              </el-form-item>
            </el-col>
          </el-row>

          <el-form-item label="备注">
            <el-input
              v-model="form.remark"
              type="textarea"
              :rows="2"
              maxlength="255"
              show-word-limit
              placeholder="选填，记录模型用途、注意事项等"
            />
          </el-form-item>
        </div>

        <div class="space-line"/>

        <div class="slot-body model-section">
          <ModelAccountBindPanel
            :accounts="form.accounts"
            :strategy="form.accountSelectionStrategy"
            @update:accounts="onAccountsChange"
            @update:strategy="onStrategyChange"
            @update:base-url="onAccountBaseUrl"
          />
        </div>

        <div class="space-line"/>

        <div class="slot-body model-section">
          <div class="section-head">
            <div>
              <h3>绑定配置</h3>
              <p>维护计费规则绑定；启用前必须配置完整。</p>
            </div>
          </div>

          <div class="binding-card">
            <div class="binding-card__head">
              <span>计费规则</span>
              <small>下拉选择规则（按统一模型的模型族筛选候选）；下方只回显当前已绑定的那一条</small>
            </div>
            <el-form-item label="绑定计费规则" required class="bind-block-item">
              <RemoteEntitySelect
                v-model="form.billingRuleCode"
                :load-function="loadBillingRuleOptions"
                :extra-params="billingRuleFilterParams"
                :disabled="form.accounts.length === 0 || !form.logicalModelCode"
                placeholder="请选择计费规则"
                style="width: 100%"
              />
            </el-form-item>
            <el-table
              v-if="boundBillingRule"
              :data="[boundBillingRule]"
              row-key="code"
              border
              class="bind-table"
            >
              <el-table-column prop="code" label="规则编码" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="bind-list__text">{{ displayText(row.code) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="模型族" min-width="140" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="bind-list__text">{{
                      row.modelFamilyName || row.modelFamilyCode || "默认（所有模型族）"
                    }}</span>
                </template>
              </el-table-column>
              <el-table-column label="计费模式" min-width="110" show-overflow-tooltip>
                <template #default="{ row }">{{ modeLabel(row.billingMode) }}</template>
              </el-table-column>
              <el-table-column label="进阶方案" min-width="110" show-overflow-tooltip>
                <template #default="{ row }">{{ planLabel(row.pricingPlan) }}</template>
              </el-table-column>
              <el-table-column label="是否启用" width="90" align="center">
                <template #default="{ row }">
                  <el-tag size="small" :type="row.enabled === false ? 'info' : 'success'">
                    {{ row.enabled === false ? "停用" : "启用" }}
                  </el-tag>
                </template>
              </el-table-column>
            </el-table>
            <div v-else class="empty-billing-rule">
              {{
                form.billingRuleCode ? "已绑定的计费规则不存在或已删除，请重新选择" : "尚未绑定计费规则，请从上方下拉选择"
              }}
            </div>
          </div>
        </div>

        <div class="space-line"/>

        <div class="slot-body model-section">
          <div class="section-head">
            <div>
              <h3>调用配置</h3>
              <p>按接口协议维护上游路径，并配置请求适配器与 Usage 解析器。</p>
            </div>
            <el-button size="small" @click="addApiBinding">新增协议</el-button>
          </div>
          <div class="api-usage-section">
            <div v-if="form.apiBindings.length === 0" class="empty-api-binding">
              暂未配置 API 协议，网关会使用协议默认路径和供应商默认 Usage 解析逻辑。
            </div>
            <div v-for="(binding, index) in form.apiBindings" :key="binding.uid" class="api-binding-card">
              <div class="api-binding-card__head">
                <span>协议 {{ index + 1 }}</span>
                <div class="api-binding-card__head-actions">
                  <el-form-item label="启用" class="inline-switch">
                    <el-switch v-model="binding.enabled"/>
                  </el-form-item>
                  <el-form-item label="" label-width="0">
                    <el-button text type="danger" @click="removeApiBinding(index)">删除</el-button>
                  </el-form-item>
                </div>
              </div>

              <el-row :gutter="12" class="api-binding-card__row">
                <el-col :span="12">
                  <el-form-item label="接口协议" required>
                    <EnumControl
                      v-model="binding.protocol"
                      enum-name="ModelApiProtocolEnum"
                      filterable
                      placeholder="请选择接口协议"
                      :include-codes="allowedApiProtocolCodes"
                      @update:model-value="(code) => onProtocolChange(binding, code)"
                    />
                  </el-form-item>
                </el-col>
                <el-col :span="12">
                  <el-form-item label="请求适配器">
                    <el-select
                      v-model="binding.requestAdapter"
                      default-first-option
                      clearable
                      filterable
                      placeholder="留空时使用透传（默认）"
                      style="width: 100%"
                    >
                      <el-option
                        v-for="item in requestAdapterOptions"
                        :key="item.code"
                        :label="requestAdapterLabel(item)"
                        :value="item.code"
                      />
                    </el-select>
                  </el-form-item>
                </el-col>
              </el-row>

              <el-row :gutter="12" class="api-binding-card__row">
                <el-col :span="24">
                  <el-form-item label="上游路径">
                    <el-input v-model="binding.apiPath" placeholder="为空时使用协议默认路径"/>
                  </el-form-item>
                </el-col>
              </el-row>

              <el-row :gutter="12" class="api-binding-card__row">
                <el-col :span="12">
                  <el-form-item>
                    <template #label>
                      <span>Usage</span>
                      <el-tooltip content="查看说明" placement="top">
                        <el-link
                          class="usage-extractor-guide-link"
                          type="primary"
                          :underline="false"
                          :href="usageExtractorGuideHref"
                          target="_blank"
                          rel="noopener"
                          aria-label="查看说明"
                        >
                          <el-icon>
                            <QuestionFilled/>
                          </el-icon>
                        </el-link>
                      </el-tooltip>
                    </template>
                    <el-select
                      v-model="binding.usageExtractor"
                      filterable
                      placeholder="请选择 Usage 解析器"
                      style="width: 100%"
                    >
                      <el-option
                        v-for="item in filteredUsageExtractorOptions"
                        :key="item.code"
                        :label="usageExtractorLabel(item)"
                        :value="item.code"
                      />
                    </el-select>
                  </el-form-item>
                </el-col>
                <el-col :span="12">
                  <el-form-item label="流式Usage">
                    <el-select
                      v-model="binding.streamUsageExtractor"
                      clearable
                      filterable
                      placeholder="留空时复用 Usage 解析器"
                      style="width: 100%"
                    >
                      <el-option
                        v-for="item in streamUsageExtractorOptions"
                        :key="item.code"
                        :label="usageExtractorLabel(item)"
                        :value="item.code"
                      />
                    </el-select>
                  </el-form-item>
                </el-col>
              </el-row>

              <el-row :gutter="12" class="api-binding-card__row">
                <el-col :span="7">
                  <el-form-item label="调用方式">
                    <el-radio-group
                      :model-value="binding.taskMode"
                      @update:model-value="(mode) => onTaskModeChange(binding, mode)"
                    >
                      <el-radio-button :value="TASK_MODE_SYNC">同步</el-radio-button>
                      <el-radio-button :value="TASK_MODE_ASYNC">异步</el-radio-button>
                    </el-radio-group>
                  </el-form-item>
                </el-col>
                <!-- 任务档案只在异步下出现：同步是「提交即终态」，没有可选的档案 -->
                <el-col v-if="binding.taskMode === TASK_MODE_ASYNC" :span="17">
                  <el-form-item label="任务档案">
                    <el-select
                      :model-value="binding.asyncProfileCode"
                      :disabled="!binding.protocol"
                      :placeholder="binding.protocol ? '请选择任务档案' : '先选择接口协议'"
                      clearable
                      filterable
                      style="width: 100%"
                      @update:model-value="(value) => onAsyncProfileChange(binding, value)"
                    >
                      <el-option
                        v-for="item in asyncProfileOptionsOf(binding.protocol)"
                        :key="String(item.value)"
                        :label="String(item.label ?? item.value)"
                        :value="String(item.value)"
                        :disabled="item.disabled === true"
                      />
                    </el-select>
                    <div
                      v-if="binding.asyncProfileCode"
                      class="async-profile-hint"
                      :class="{ 'async-profile-hint--warn': isAsyncProfileMissing(binding) }"
                    >
                      {{ asyncProfileHintOf(binding) }}
                    </div>
                  </el-form-item>
                </el-col>
              </el-row>

            </div>
          </div>
        </div>

        <div class="space-line"/>

        <TrafficPolicySection
          class="slot-body model-section"
          mode="rate"
          title="限流配置"
          description="按需配置模型级限流；留空则不在模型维度覆盖。"
          v-model:rate-limit="form.rateLimitPolicy"
        />
      </el-form>
    </el-scrollbar>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
    </template>
  </el-drawer>
</template>

<script setup lang="ts">
import {displayText} from "@/utils/format";
import {EnabledStatus} from "@/constants/status";
import {type PropType, computed, nextTick, reactive, ref, watch} from "vue";
import {useRouter} from "vue-router";
import {ElMessage} from "element-plus";
import {QuestionFilled, RefreshRight} from "@element-plus/icons-vue";
import type {Dict, Row, ModelAccountBinding} from "@/types";
import EnumControl from "../common/EnumControl.vue";
import RemoteEntitySelect from "../common/RemoteEntitySelect.vue";
import TrafficPolicySection from "../common/TrafficPolicySection.vue";
import ModelAccountBindPanel from "./ModelAccountBindPanel.vue";
import {useModelTypes} from "@/composables/useModelTypes";

import {
  emptyRateLimitPolicy,
  isEmptyRateLimitPolicy,
  normalizeRateLimitPolicy,
  type RateLimitPolicy
} from "@/utils/trafficPolicy";
import {
  checkModelCode,
  createModel,
  getModel,
  listRequestAdapters,
  listUsageExtractors,
  updateModel
} from "@/api/models";
import {listBillingRules} from "@/api/billing";
import {listAsyncTaskProfileOptions} from "@/api/asyncTaskProfiles";
import {listBillingRuleOptions, listLogicalModelOptions, listProviderAccountOptions} from "@/api/options";
import {normalizeOptionList, toOptionsLoader} from "@/utils/options";
import {normalizeProtocolCode} from "@/utils/protocolCode";
import {useMissingOptionGuard} from "@/composables/useMissingOptionGuard";
import {useCodeBindingLock} from "@/composables/useCodeBindingLock";
import {useEnumText} from "@/composables/useEnumText";

/**
 * 单条协议绑定的调用方式。
 *
 * <p>⭐ 只是界面开关，不是落库字段：库里的唯一事实是 {@code asyncProfileCode}
 * （空 = 同步）。拆成独立字段是为了让「选了异步但还没选档案」这一瞬间可表达——
 * 若由编码反推，下拉一空就会自动弹回同步，人再也选不到档案。</p>
 */
type TaskMode = "sync" | "async";

const TASK_MODE_SYNC: TaskMode = "sync";
const TASK_MODE_ASYNC: TaskMode = "async";

/** 模型 API 绑定行（表单内 uid 用于 :key 稳定渲染） */
interface ModelApiBinding {
  uid: string;
  id: number | null;
  protocol: string;
  /**
   * 任务档案（异步查询口径档案编码，`kb_async_task_profiles.profile_code`）。
   *
   * <p>空串 = 同步：该协议提交即终态，网关不建任务行。非空时网关把「提交 → 轮询 → 回推」
   * 交给档案描述的口径，档案里写错一个表达式就只影响这一条绑定。</p>
   */
  asyncProfileCode: string;
  /** 调用方式开关（同步/异步），只驱动界面，落库只认 {@code asyncProfileCode} */
  taskMode: TaskMode;
  apiPath: string;
  requestAdapter: string;
  usageExtractor: string;
  streamUsageExtractor: string;
  enabled: boolean;
  remark: string;
}

const props = defineProps({
  modelValue: {type: Boolean, default: false},
  /** 编辑态只接主键：打开时按 id 拉详情，不复用列表行数据 */
  modelId: {type: Number as PropType<number | null>, default: null},
  /** 复制新建：按源 id 拉详情后去主键、改编码，不把拼好的行从列表传进来 */
  copyFromId: {type: Number as PropType<number | null>, default: null}
});

const emit = defineEmits(["update:modelValue", "saved"]);

const router = useRouter();
/**
 * 提取器说明页链接（UsageExtractorView）：新标签页打开——
 * 当前是抽屉表单，页内跳转会卸载列表页连带丢掉未保存的编辑状态。
 */
const usageExtractorGuideHref = router.resolve({name: "model-management-usage-extractors"}).href;

const {loadOptions: loadModelTypes, protocolsOf} = useModelTypes();
const logicalModelOptions = ref<Row[]>([]);
/** 当前已绑定的计费规则行（按 code 精确取回，表格只展示它）；未绑定为 null */
const boundBillingRule = ref<Row | null>(null);
const usageExtractorOptions = ref<Row[]>([]);
const requestAdapterOptions = ref<Row[]>([]);
/**
 * 任务档案候选（只含<b>启用</b>档案；流式协议的项由后端标 {@code disabled}）。
 *
 * <p>⚠ 后端只返回启用档案，不返回「停用了但 disabled」的项：选中一个必然被保存接口
 * 拒绝的选项毫无意义。因此这里的「找不到」既可能是停用也可能是删除，
 * 提示文案不再细分原因，只要求人重选。</p>
 */
const asyncProfileOptions = ref<Row[]>([]);
const saving = ref(false);
const detailLoading = ref(false);
const modelCodeChecking = ref(false);
const modelCodeError = ref("");
const modelCodeValidated = ref(false);
const resettingForm = ref(false);
/** 当前选中账户的上游地址（只读展示用；host 归账户所有，模型侧不保存） */
const accountBaseUrl = ref("");

const MODEL_CODE_MAX_LEN = 128;

interface ModelFormState {
  id: number | string | null;
  modelCode: string;
  /** 上游模型：向上游发起请求时写入请求体 model 参数，与 modelCode 可不同 */
  upstreamModel: string;
  /** 模型级路径前缀（如供应商 endpoint_id），空表示无前缀；上游 host 由供应商账户提供 */
  basePath: string;
  remark: string;
  accounts: ModelAccountBinding[];
  accountSelectionStrategy: string;
  logicalModelCode: string | null;
  /** 绑定计费规则用业务码 code（kb_billing_rules.code），不绑主键 id */
  billingRuleCode: string | null;
  version: string;
  enabled: boolean;
  rateLimitPolicy: RateLimitPolicy;
  apiBindings: ModelApiBinding[];
}

const form = reactive<ModelFormState>({
  id: null,
  modelCode: "",
  upstreamModel: "",
  basePath: "",
  remark: "",
  accounts: [],
  accountSelectionStrategy: "WEIGHTED",
  logicalModelCode: null,
  billingRuleCode: null,
  version: "",
  enabled: false,
  rateLimitPolicy: emptyRateLimitPolicy(),
  apiBindings: []
});

const isEdit = computed(() => props.modelId != null);
/** 编码引用处数（路由目标 / 池条目 / 厂商映射 / API 绑定 / 折扣策略）：>0 时编码不可改 */
const boundCount = ref(0);
const {codeLocked, codeLockHint} = useCodeBindingLock(() => isEdit.value, () => boundCount.value);
const selectedLogicalModel = computed(() => logicalModelOptions.value.find((item) => item.value === form.logicalModelCode));
const metaOf = (row: Row | undefined): Row => (row?.meta as Row) ?? {};
/** 计费规则按「模型族」过滤：模型族由绑定的统一模型派生（后端 br.model_family 存 item_code） */
const billingRuleFilterParams = computed(() => ({
  modelFamilyCode: metaOf(selectedLogicalModel.value).modelFamily || undefined
}));
/** 已绑计费规则的计费模式码（未绑定/未回显时不收敛候选） */
const boundBillingMode = computed(() => {
  const code = boundBillingRule.value?.billingMode;
  const normalized = typeof code === "string" ? code.trim().toUpperCase() : "";
  return normalized || null;
});

/** 解析器是否声明支持指定计费模式：声明即契约，未列入即不出现在收敛后的候选里 */
function supportsBillingMode(item: Row, mode: string): boolean {
  const modes = item?.billingModes;
  return Array.isArray(modes) && modes.some((code) => String(code).trim().toUpperCase() === mode);
}

/** Usage 解析器候选：按已绑计费规则的计费模式收敛，减少筛选范围 */
const filteredUsageExtractorOptions = computed(() => {
  const mode = boundBillingMode.value;
  if (!mode) {
    return usageExtractorOptions.value;
  }
  return usageExtractorOptions.value.filter((item) => supportsBillingMode(item, mode));
});

const streamUsageExtractorOptions = computed(() =>
  filteredUsageExtractorOptions.value.filter((item) => item.streamSupported !== false)
);
const allowedApiProtocolCodes = computed(() =>
  allowedProtocolsForModelType(String(metaOf(selectedLogicalModel.value).modelType || ""))
);

const loadLogicalModelOptions = toOptionsLoader(listLogicalModelOptions, logicalModelOptions);

const loadBillingRuleOptions = toOptionsLoader(listBillingRuleOptions);

/**
 * 按业务码精确取回已绑定的那一条规则（表格只展示它）。
 *
 * <p>走 code 精确匹配而非 keyword 模糊搜索 —— 模糊搜可能命中不到、或命中一堆同前缀规则。
 */
async function loadBoundBillingRule(code: string | null) {
  const target = code?.trim();
  if (!target) {
    boundBillingRule.value = null;
    return;
  }
  const data = await listBillingRules({pageNum: 1, pageSize: 1, code: target});
  boundBillingRule.value = normalizeOptionList(data).find((item) => item.code === target) ?? null;
}

async function loadUsageExtractors() {
  const data = await listUsageExtractors();
  const arr = Array.isArray(data) ? data : [];
  usageExtractorOptions.value = arr;
  return arr;
}

/**
 * 取列表首个 Usage 提取器编码作为默认值。
 *
 * 后端 UsageExtractorCatalog 按 @Order 升序返回，默认提取器（DefaultTokenUsageExtractor @Order(0)）
 * 恒为列表首项，故「第一项」即「默认项」，无需前端硬编码编码。列表未加载时回退空串，由后端兜底。
 */
function firstUsageExtractorCode(): string {
  return usageExtractorOptions.value[0]?.code ?? "";
}

async function loadRequestAdapters() {
  const data = await listRequestAdapters();
  requestAdapterOptions.value = Array.isArray(data) ? data : [];
  normalizeApiBindingRequestAdapters();
  return data;
}

/**
 * 加载任务档案候选。
 *
 * <p>⚠ 这里的 {@code catch} 是有意的：这条链路是可选增强，它挂了不该连带取消
 * {@code Promise.all} 之后的协议归一与计费规则回显——那会让整张表单停在一份半成品状态。
 * 错误提示已由请求拦截器弹出，这里不再重复。</p>
 */
async function loadAsyncTaskProfileOptions() {
  try {
    const data = await listAsyncTaskProfileOptions();
    asyncProfileOptions.value = normalizeOptionList(data);
  } catch {
    // 候选为空时任务档案下拉不可选，同步配置照常可存；回显不依赖候选（见 asyncProfileHintOf）
  }
}

function isEnabledLogicalModel(model: Row): boolean {
  if (!model) {
    return false;
  }
  const status = metaOf(model).status;
  // 状态已数字化：1-启用 0-停用；0 是合法值，禁止 truthy 判断
  return status == null ? model.disabled !== true : status === EnabledStatus.ENABLED;
}

const modeLabel = useEnumText("BillingModeEnum", {fallback: displayText});
const planLabel = useEnumText("PricingPlanEnum", {fallback: displayText});
function usageExtractorLabel(item: Row): string {
  return item?.label || item?.code || "";
}

function requestAdapterLabel(item: Row): string {
  return item?.label || item?.code || "";
}

/** 选中供应商账户后只读展示上游地址：host 归账户所有，模型侧不再回填、也不再允许覆盖。 */
function onAccountBaseUrl(baseUrl: unknown) {
  accountBaseUrl.value = String(baseUrl ?? "");
}

function onAccountsChange(accounts: ModelAccountBinding[]) {
  form.accounts = Array.isArray(accounts) ? accounts : [];
}

function onStrategyChange(strategy: unknown) {
  form.accountSelectionStrategy = String(strategy || "WEIGHTED");
}

async function loadPrimaryAccountBaseUrl(accountCode: string | null | undefined) {
  const code = String(accountCode ?? "").trim();
  if (!code) {
    accountBaseUrl.value = "";
    return;
  }
  try {
    const page = await listProviderAccountOptions({values: [code], enabledOnly: false});
    const item = (page?.list || []).find((row) => String(row.value) === code);
    accountBaseUrl.value = item?.meta?.baseUrl ?? "";
  } catch {
    accountBaseUrl.value = "";
  }
}

/** 新建时的默认版本：打开表单时的当前时间（小时级，如 v2026092910） */
function defaultVersion(): string {
  return `v${formatHourVersion(new Date())}`;
}

/** 版本输入框获得焦点时，若为空则自动以当前时间（小时级，如 v2026092910）填充；不覆盖已有值 */
function fillVersionOnFocus() {
  if (!String(form.version ?? "").trim()) {
    form.version = defaultVersion();
  }
}

/** 刷新按钮：无论是否为空，直接以当前时间（小时级）重新生成最新版本 */
function refreshVersion() {
  form.version = defaultVersion();
}

function formatHourVersion(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}${pad(date.getHours())}`;
}

function fillForm(row: Row) {
  form.id = row.id;
  form.modelCode = row.modelCode || "";
  form.upstreamModel = row.upstreamModel || "";
  form.basePath = row.basePath || "";
  form.remark = row.remark || "";
  form.accounts = normalizeAccountBindings(row.accounts);
  form.accountSelectionStrategy = row.accountSelectionStrategy || "WEIGHTED";
  form.logicalModelCode = row.logicalModelCode ?? null;
  form.billingRuleCode = row.billingRuleCode ?? null;
  form.version = row.version || "1.0.0";
  form.enabled = row.enabled === true;
  form.rateLimitPolicy = normalizeRateLimitPolicy(row.rateLimitPolicy);
  form.apiBindings = normalizeApiBindings(row.apiBindings);
  boundCount.value = Number(row.boundCount ?? 0);
  if (form.modelCode) {
    modelCodeValidated.value = true;
  }
}

watch(
  () => form.modelCode,
  () => {
    if (!props.modelValue) {
      return;
    }
    modelCodeValidated.value = false;
    if (modelCodeError.value) {
      modelCodeError.value = "";
    }
  }
);

watch(
  () => [form.accounts.map((item) => item.accountCode).join(","), form.logicalModelCode],
  async ([accountCodes, logicalModelCode], [oldAccountCodes, oldLogicalModelCode]) => {
    if (!props.modelValue || resettingForm.value) {
      return;
    }
    if (accountCodes !== oldAccountCodes || logicalModelCode !== oldLogicalModelCode) {
      // 模型族随统一模型变化，已绑定的规则不再适用，一并清空
      form.billingRuleCode = null;
      boundBillingRule.value = null;
    }
    if (accountCodes !== oldAccountCodes) {
      void loadPrimaryAccountBaseUrl(form.accounts[0]?.accountCode);
    }
  }
);

// 表格只回显已绑定那一条：绑定码变化即按 code 精确取回（含下拉选择后的即时回显）
watch(
  () => form.billingRuleCode,
  async (code) => {
    if (!props.modelValue) {
      return;
    }
    await loadBoundBillingRule(code);
  }
);

watch(
  () => selectedLogicalModel.value?.modelType,
  () => {
    if (!props.modelValue || resettingForm.value) {
      return;
    }
    normalizeApiBindingProtocols();
  }
);

function buildModelCopy(source: Dict): Dict {
  return {
    ...source,
    id: null,
    modelCode: `${String(source.modelCode ?? "").trim()}-copy`,
    enabled: false,
    apiBindings: Array.isArray(source.apiBindings)
      ? source.apiBindings.map((item: Dict) => ({...item, id: null}))
      : []
  };
}

async function resetForm(): Promise<boolean> {
  resettingForm.value = true;
  modelCodeError.value = "";
  modelCodeValidated.value = false;
  try {
    const sourceId = props.copyFromId ?? props.modelId;
    if (sourceId != null) {
      detailLoading.value = true;
      try {
        const detail = await getModel(sourceId);
        if (!detail) throw new Error("模型详情为空");
        fillForm(props.copyFromId != null ? buildModelCopy(detail) : detail);
        void loadPrimaryAccountBaseUrl(form.accounts[0]?.accountCode);
      } finally {
        detailLoading.value = false;
      }
    } else {
      form.id = null;
      form.modelCode = "";
      form.upstreamModel = "";
      form.basePath = "";
      form.remark = "";
      form.accounts = [];
      form.accountSelectionStrategy = "WEIGHTED";
      accountBaseUrl.value = "";
      form.logicalModelCode = null;
      form.billingRuleCode = null;
      form.version = defaultVersion();
      form.enabled = false;
      form.rateLimitPolicy = emptyRateLimitPolicy();
      form.apiBindings = [];
      boundCount.value = 0;
    }
    return true;
  } catch {
    ElMessage.error("模型详情加载失败");
    emit("update:modelValue", false);
    return false;
  } finally {
    // 等 accounts / logicalModelCode 的联动 watch .flush 完再放开守卫，
    // 否则它们会把刚从详情回填的 billingRuleCode 当「用户改绑」清掉。
    await nextTick();
    resettingForm.value = false;
  }
}

watch(
  () => [props.modelValue, props.modelId, props.copyFromId] as const,
  async ([visible]) => {
    if (visible) {
      if (!(await resetForm())) return;
      await Promise.all([
        // 带 values 精确回显已绑定统一模型，保证 selectedLogicalModel（协议联动/提交校验）在首屏即有值
        loadLogicalModelOptions({values: form.logicalModelCode ? [form.logicalModelCode] : []}),
        loadModelTypes(),
        loadUsageExtractors(),
        loadRequestAdapters(),
        // 任务档案候选必须在协议归一之前就绪：归一里会按候选剔除「协议已不匹配」的旧绑定
        loadAsyncTaskProfileOptions()
      ]);
      // 表单重置后按已绑定码取回那一条规则（watch 在同值时不触发，这里显式补一次）
      await loadBoundBillingRule(form.billingRuleCode);
      // 协议映射表（/api/models/types）此时已就绪：对已绑定协议做一次复核。
      // 允许列表未就绪时 normalizeApiBindingProtocols 仅保留原值，这里再跑一次，
      // 剔除真正不被当前统一模型类型允许的协议，保证接口返回值（已保存协议）正确映射回来。
      if (form.apiBindings.length) {
        normalizeApiBindingProtocols();
      }
    }
  }
);

function onClosed() {
  form.id = null;
  modelCodeError.value = "";
}

/**
 * 模型编码失焦：只做唯一性校验，不再自动填充上游模型。
 *
 * <p>⭐ 上游模型名常与编码不同（日期后缀、供应商别名、endpoint 形态），用编码兜底
 * 会把一个未经确认的值静默写进请求体 model，且必填校验拦不住它。上游模型一律人工填写，
 * 留空由 {@code validateRequired} 拦下（判例：ModelFormDrawer.test.ts「不自动填充上游模型」）。</p>
 */
function onModelCodeBlur() {
  void validateModelCode();
}

async function validateModelCode() {
  // 编辑已有模型时编码只读（身份码不可改），无需再校验唯一性
  if (isEdit.value) {
    modelCodeError.value = "";
    modelCodeValidated.value = true;
    return true;
  }
  const code = form.modelCode?.trim();
  if (!code) {
    modelCodeError.value = "请填写模型编码";
    modelCodeValidated.value = false;
    return false;
  }
  if (code.length > MODEL_CODE_MAX_LEN) {
    modelCodeError.value = `模型编码不能超过 ${MODEL_CODE_MAX_LEN} 个字符`;
    modelCodeValidated.value = false;
    return false;
  }
  modelCodeChecking.value = true;
  try {
    const res = await checkModelCode(code, isEdit.value ? form.id : null);
    if (res?.available) {
      modelCodeError.value = "";
      modelCodeValidated.value = true;
      return true;
    }
    modelCodeError.value = `模型编码“${code}”已存在，请更换后重试`;
    modelCodeValidated.value = false;
    return false;
  } catch {
    modelCodeValidated.value = false;
    return false;
  } finally {
    modelCodeChecking.value = false;
  }
}

function validateRequired(showMessage = true) {
  const checks: Array<[unknown, string]> = [
    [form.modelCode?.trim(), "请填写模型编码"],
    [form.upstreamModel?.trim(), "请填写上游模型"],
    [form.accounts.length > 0, "请至少绑定一个供应商账户"],
    [form.logicalModelCode, "请选择统一模型"],
    [form.billingRuleCode, "请选择计费规则"]
  ];
  const failed = checks.find(([ok]) => !ok);
  if (failed && showMessage) {
    ElMessage.warning(failed[1]);
  }
  if (failed) {
    return false;
  }
  if (!selectedLogicalModel.value || !isEnabledLogicalModel(selectedLogicalModel.value)) {
    if (showMessage) {
      ElMessage.warning("只能绑定已启用的统一模型");
    }
    return false;
  }
  if (form.accounts.some((item) => !String(item.accountCode ?? "").trim())) {
    if (showMessage) {
      ElMessage.warning("请选择供应商账户");
    }
    return false;
  }
  if (form.accounts.some((item) => Number(item.weight) < 0 || !Number.isFinite(Number(item.weight)))) {
    if (showMessage) {
      ElMessage.warning("权重不能为负数");
    }
    return false;
  }
  if (form.accounts.some((item) => Number(item.priority) < 0 || !Number.isFinite(Number(item.priority)))) {
    if (showMessage) {
      ElMessage.warning("优先级不能为负数");
    }
    return false;
  }
  if (form.enabled && !form.accounts.some((item) => item.enabled === true)) {
    if (showMessage) {
      ElMessage.warning("启用模型至少需要一个启用的账户绑定");
    }
    return false;
  }
  return true;
}

function beforeEnableChange() {
  if (!form.enabled && !validateRequired(true)) {
    return false;
  }
  return true;
}

function createApiBinding(source: Dict = {}): ModelApiBinding {
  const asyncProfileCode = String(source.asyncProfileCode ?? "").trim();
  return {
    uid: source.uid || `${Date.now()}-${Math.random().toString(36).slice(2)}`,
    id: source.id ?? null,
    protocol: normalizeProtocolForModelType(source.protocol),
    asyncProfileCode,
    // 回填时按编码反推：已绑档案的绑定一定停在「异步」，否则下拉会被藏起来
    taskMode: asyncProfileCode ? TASK_MODE_ASYNC : TASK_MODE_SYNC,
    apiPath: source.apiPath || "",
    requestAdapter: normalizeRequestAdapterCode(source.requestAdapter),
    usageExtractor: source.usageExtractor || firstUsageExtractorCode(),
    streamUsageExtractor: source.streamUsageExtractor || "",
    enabled: source.enabled !== false,
    remark: source.remark || ""
  };
}

function normalizeApiBindings(list: unknown): ModelApiBinding[] {
  return Array.isArray(list) ? list.map((item) => createApiBinding(item)) : [];
}

function normalizeAccountBindings(list: unknown): ModelAccountBinding[] {
  if (!Array.isArray(list)) {
    return [];
  }
  return list
    .filter((item): item is Dict => Boolean(item))
    .map((item) => ({
      accountCode: String(item.accountCode ?? "").trim(),
      accountType: item.accountType ?? null,
      providerName: item.providerName ?? null,
      weight: Number.isFinite(Number(item.weight)) ? Number(item.weight) : 100,
      priority: Number.isFinite(Number(item.priority)) ? Number(item.priority) : 100,
      enabled: item.enabled === true
    }))
    .filter((item) => item.accountCode !== "");
}

function addApiBinding() {
  const usedProtocols = new Set(form.apiBindings.map((item) => normalizeProtocolCode(item.protocol)).filter(Boolean));
  form.apiBindings.push(createApiBinding({protocol: firstAvailableProtocolCode(usedProtocols)}));
}

function removeApiBinding(index: number) {
  form.apiBindings.splice(index, 1);
}

function validateApiBindings() {
  const protocols = new Set();
  for (const binding of form.apiBindings) {
    if (!binding.protocol) {
      ElMessage.warning("请选择接口协议");
      return false;
    }
    if (!isProtocolAllowedForModelType(binding.protocol)) {
      ElMessage.warning(`接口协议与模型类型不匹配：${binding.protocol}`);
      return false;
    }
    if (protocols.has(binding.protocol)) {
      ElMessage.warning("接口协议不能重复");
      return false;
    }
    protocols.add(binding.protocol);
    if (!binding.usageExtractor?.trim()) {
      ElMessage.warning(`Usage 解析器必填：${binding.protocol}`);
      return false;
    }
    // 选了异步却没选档案：落库只剩 asyncProfileCode 为空，静默存下去会变成同步，
    // 与人刚才的操作相反——拦在提交前说清楚
    if (binding.taskMode === TASK_MODE_ASYNC && !binding.asyncProfileCode) {
      ElMessage.warning(`请选择任务档案：${binding.protocol}`);
      return false;
    }
    // 档案被删/停用后，老绑定的编码会留在表单里：前端先说清是哪一条，别让人对着后端 400 猜
    if (binding.asyncProfileCode && !asyncProfileOption(binding.asyncProfileCode)) {
      ElMessage.warning(`任务档案已停用或不存在：${binding.asyncProfileCode}（${binding.protocol}）`);
      return false;
    }
  }
  return true;
}

function allowedProtocolsForModelType(modelType: string): string[] {
  // 可选协议完全由后端 /api/models/types 提供，前端不再维护类型到协议的映射
  return protocolsOf(modelType);
}

function isProtocolAllowedForModelType(protocol: string) {
  const code = normalizeProtocolCode(protocol);
  return Boolean(code) && allowedApiProtocolCodes.value.includes(code);
}

function firstAllowedProtocolCode() {
  return allowedApiProtocolCodes.value[0] || "CHAT_COMPLETIONS";
}

function firstAvailableProtocolCode(usedProtocols = new Set()) {
  return allowedApiProtocolCodes.value.find((code) => !usedProtocols.has(code)) || firstAllowedProtocolCode();
}

function normalizeProtocolForModelType(protocol: string, usedProtocols = new Set<unknown>()) {
  const code = normalizeProtocolCode(protocol);
  // 协议映射表（allowedApiProtocolCodes，源自 /api/models/types）未就绪时不做任何改写，
  // 保留已保存协议。否则统一模型刚选中、协议列表接口尚未返回时，空列表会把已有协议误清空，
  // 表现为「接口协议类型与接口返回值（已保存协议）没有成功映射」。
  if (allowedApiProtocolCodes.value.length === 0) {
    return code || firstAllowedProtocolCode();
  }
  return code && isProtocolAllowedForModelType(code) && !usedProtocols.has(code)
    ? code
    : firstAvailableProtocolCode(usedProtocols);
}

function normalizeApiBindingProtocols() {
  const usedProtocols = new Set();
  for (const binding of form.apiBindings) {
    binding.protocol = normalizeProtocolForModelType(binding.protocol, usedProtocols);
    usedProtocols.add(binding.protocol);
  }
  pruneAsyncProfileCodes();
}

/** 候选里的档案行（按 {@code value} = 档案编码匹配；找不到返回 undefined） */
function asyncProfileOption(profileCode: unknown): Row | undefined {
  const code = String(profileCode ?? "").trim();
  if (!code) {
    return undefined;
  }
  return asyncProfileOptions.value.find((item) => String(item.value ?? "") === code);
}

/**
 * 任务档案候选按<b>绑定自己的接口协议</b>过滤。
 *
 * <p>⭐ 档案与协议是绑定的（后端保存时校验两者一致），所以这里只给同一协议的档案：
 * 跨协议选进来必然存不进去。流式协议的项后端标 {@code disabled}，界面上置灰而不是隐藏——
 * 藏起来会让人以为「这个协议没有档案」。</p>
 */
function asyncProfileOptionsOf(protocol: unknown): Row[] {
  const code = normalizeProtocolCode(protocol);
  if (!code) {
    return [];
  }
  return asyncProfileOptions.value.filter((item) => normalizeProtocolCode(metaOf(item).protocol) === code);
}

/** 已绑定档案在候选里找不到：要么被停用、要么被删除（后端保存时会拒） */
function isAsyncProfileMissing(binding: ModelApiBinding): boolean {
  return Boolean(binding.asyncProfileCode) && !asyncProfileOption(binding.asyncProfileCode);
}

/** 毫秒转粗粒度可读时长（仅界面提示，不参与任何判断） */
function humanDuration(ms: unknown): string {
  const value = Number(ms);
  if (!Number.isFinite(value) || value <= 0) {
    return "未配置";
  }
  if (value % 3600000 === 0) {
    return `${value / 3600000} 小时`;
  }
  if (value % 60000 === 0) {
    return `${value / 60000} 分钟`;
  }
  if (value % 1000 === 0) {
    return `${value / 1000} 秒`;
  }
  return `${value} 毫秒`;
}

/** 任务超时按**分钟**存（2026-11-02 起与库列同单位），不适用上面那套毫秒换算 */
function humanMinutes(value: unknown): string {
  const minutes = Number(value);
  if (!Number.isFinite(minutes) || minutes <= 0) {
    return "未配置";
  }
  if (minutes % 60 === 0) {
    return `${minutes / 60} 小时`;
  }
  return `${minutes} 分钟`;
}

/**
 * 已绑定档案的只读口径提示。
 *
 * <p>不打开档案页也能确认「这个模型到底怎么轮询」。信息全部来自 options 的 {@code meta}，
 * 不额外发请求——档案管理页才是改口径的地方。</p>
 */
function asyncProfileHintOf(binding: ModelApiBinding): string {
  const option = asyncProfileOption(binding.asyncProfileCode);
  if (!option) {
    return `档案 ${binding.asyncProfileCode} 已停用或不存在，保存会被拒绝`;
  }
  const meta = metaOf(option);
  return `${displayText(meta.queryMethod)} ${displayText(meta.queryPath)}`
    + ` · 轮询间隔 ${humanDuration(meta.pollIntervalMs)} · 超时 ${humanMinutes(meta.timeoutMinutes)}`;
}

/** 切换调用方式：切回同步即清空档案（同步是「提交即终态」，留着一个档案会两边不一致） */
function onTaskModeChange(binding: ModelApiBinding, mode: unknown) {
  const next = mode === TASK_MODE_ASYNC ? TASK_MODE_ASYNC : TASK_MODE_SYNC;
  binding.taskMode = next;
  if (next === TASK_MODE_SYNC) {
    binding.asyncProfileCode = "";
  }
}

/** 选中任务档案（空值 = 还没选，保存时按「请选择任务档案」拦下） */
function onAsyncProfileChange(binding: ModelApiBinding, value: unknown) {
  binding.asyncProfileCode = String(value ?? "").trim();
}

/**
 * 切换接口协议时清掉不再适用的任务档案。
 *
 * <p>⚠ 不静默清空：绑定的档案属于另一家上游，悄悄清掉会让人以为「上次选的那个还在」。
 * 清空后调用方式仍停在异步，档案下拉留着等人重选——不要顺手弹回同步。</p>
 *
 * <p>⚠ 用参数里的新协议判断，<b>不读</b> {@code binding.protocol}——{@code v-model} 与
 * 本监听同时挂在 {@code update:model-value} 上，两者执行顺序不保证，读绑定值可能读到旧值。</p>
 */
function onProtocolChange(binding: ModelApiBinding, protocol: unknown) {
  const next = normalizeProtocolCode(protocol);
  const current = String(binding.asyncProfileCode ?? "").trim();
  if (!current) {
    return;
  }
  const option = asyncProfileOption(current);
  if (option && normalizeProtocolCode(metaOf(option).protocol) === next) {
    return;
  }
  binding.asyncProfileCode = "";
  ElMessage.warning(`已切换接口协议，任务档案「${current}」不再适用，请重新选择`);
}

/**
 * 剔除与所属协议不匹配的任务档案（加载/联动归一后调用）。
 *
 * <p>只在候选已就绪时判定：候选为空（加载失败或一条启用档案都没有）时无从判断，
 * 此时保留原值比清空安全——清空会静默把异步配置降级成同步。</p>
 */
function pruneAsyncProfileCodes() {
  if (asyncProfileOptions.value.length === 0) {
    return;
  }
  for (const binding of form.apiBindings) {
    const option = asyncProfileOption(binding.asyncProfileCode);
    if (!option) {
      continue;
    }
    if (normalizeProtocolCode(metaOf(option).protocol) !== normalizeProtocolCode(binding.protocol)) {
      binding.asyncProfileCode = "";
    }
  }
}

/** 请求适配器下拉首项（后端以 @Order(0) 保证「透传」排第一），与网关运行时兜底一致 */
function firstRequestAdapterCode() {
  return String(requestAdapterOptions.value[0]?.code || "").trim().toUpperCase();
}

/** 留空 → 下拉首项（透传）；下拉未就绪时保持留空，提交后端按透传兜底 */
function normalizeRequestAdapterCode(requestAdapter: unknown) {
  const code = String(requestAdapter ?? "").trim().toUpperCase();
  return code || firstRequestAdapterCode();
}

/** 适配器下拉加载完成后补齐留空项（表单回显早于下拉加载，需二次归一） */
function normalizeApiBindingRequestAdapters() {
  for (const binding of form.apiBindings) {
    binding.requestAdapter = normalizeRequestAdapterCode(binding.requestAdapter);
  }
}

function buildApiBindingsPayload() {
  return form.apiBindings.map((binding) => ({
    id: binding.id,
    protocol: binding.protocol,
    // 空串统一收敛成 null：后端把「未选」与「空编码」当同一件事，两种形状并存会多一条脏分支
    asyncProfileCode: binding.asyncProfileCode?.trim() || null,
    apiPath: binding.apiPath?.trim() || null,
    requestAdapter: binding.requestAdapter?.trim() || null,
    usageExtractor: binding.usageExtractor?.trim() || firstUsageExtractorCode(),
    streamUsageExtractor: binding.streamUsageExtractor?.trim() || null,
    enabled: binding.enabled,
    remark: binding.remark?.trim() || null
  }));
}

function buildPayload() {
  return {
    modelCode: form.modelCode?.trim(),
    upstreamModel: form.upstreamModel?.trim(),
    basePath: form.basePath?.trim() || "",
    remark: form.remark?.trim() || null,
    accounts: form.accounts.map((item) => ({
      accountCode: item.accountCode,
      weight: Number.isFinite(Number(item.weight)) ? Number(item.weight) : 0,
      priority: Number.isFinite(Number(item.priority)) ? Number(item.priority) : 100,
      enabled: item.enabled === true
    })),
    accountSelectionStrategy: form.accountSelectionStrategy || "WEIGHTED",
    logicalModelCode: form.logicalModelCode,
    billingRuleCode: form.billingRuleCode,
    version: form.version,
    enabled: form.enabled,
    rateLimitPolicy: isEmptyRateLimitPolicy(form.rateLimitPolicy) ? null : normalizeRateLimitPolicy(form.rateLimitPolicy),
    apiBindings: buildApiBindingsPayload()
  };
}

// 下拉缺失值守卫：已选项被删除/无权限时阻止提交（options 契约第 10 条）
const missing = useMissingOptionGuard();

async function submit() {
  if (missing.hasMissing.value) {
    ElMessage.warning(missing.hint.value);
    return;
  }
  if (!validateRequired(true)) {
    return;
  }
  if (!(await validateModelCode())) {
    return;
  }
  if (!validateApiBindings()) {
    return;
  }
  saving.value = true;
  try {
    const payload = buildPayload();
    if (isEdit.value) {
      await updateModel(form.id!, payload);
      ElMessage.success("已保存");
    } else {
      await createModel(payload);
      ElMessage.success("已创建");
    }
    emit("update:modelValue", false);
    emit("saved");
  } catch (err) {
    const msg = (err as Error)?.message || "";
    if (msg.includes("模型编码")) {
      modelCodeError.value = msg;
    }
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.model-form {
  padding-bottom: 8px;
}

.model-section {
  border-color: #e4e7ed;
  box-shadow: 0 8px 24px rgba(31, 45, 61, 0.04);
}

.form-grid :deep(.el-form-item) {
  margin-bottom: 14px;
}

/* Usage 标签旁的说明链接：紧贴标签文字，弱化字号不抢控件视觉 */
.usage-extractor-guide-link {
  margin-left: 6px;
  font-size: 12px;
  font-weight: 400;
  vertical-align: -2px;
}

.binding-card,
.api-binding-card {
  border: 1px solid var(--knot-border, #e4e7ed);
  background: var(--knot-panel, #fff);
  padding: 14px;
}

.binding-card__head,
.api-binding-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--knot-border, #ebeef5);
}

.binding-card__head span,
.api-binding-card__head span {
  color: var(--knot-text, #303133);
  font-size: 13px;
  font-weight: 600;
}

/* 标题栏右侧操作区：启用开关与删除按钮同一行，开关不再占表单行 */
.api-binding-card__head-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.binding-card__head small {
  color: #909399;
  font-size: 12px;
}

.bind-block-item {
  margin-bottom: 10px;
}

.bind-table {
  margin-top: 10px;
  width: 100%;
}

.empty-billing-rule {
  margin-top: 10px;
  border: 1px dashed var(--knot-border, #dcdfe6);
  background: var(--knot-panel-muted, #fafafa);
  color: #909399;
  font-size: 12px;
  padding: 14px;
  text-align: center;
}

.bind-table :deep(.el-table__cell) {
  font-size: 12px;
}

.bind-table :deep(th.el-table__cell) {
  font-size: 12px;
  font-weight: 600;
}

.bind-table :deep(.cell) {
  padding-left: 12px;
  padding-right: 12px;
}

.bind-list__text {
  font-size: 12px;
}

.api-usage-section {
  display: grid;
  gap: 12px;
}

.api-binding-card__row + .api-binding-card__row {
  margin-top: 4px;
}

/* 任务档案口径提示：贴在下拉下方，不占表单行高 */
.async-profile-hint {
  width: 100%;
  margin-top: 2px;
  color: #909399;
  font-size: 12px;
  line-height: 1.5;
  word-break: break-all;
}

.async-profile-hint--warn {
  color: #e6a23c;
}

.empty-api-binding {
  border: 1px dashed var(--knot-border, #dcdfe6);
  background: var(--knot-panel-muted, #fafafa);
  color: #909399;
  font-size: 12px;
  padding: 14px;
  text-align: center;
}

@media (max-width: 900px) {
  .section-head {
    display: block;
  }

  .inline-switch {
    margin-top: 12px;
  }

  /* 标题栏内的开关与删除按钮本就同排，不需要窄屏下推 */
  .api-binding-card__head .inline-switch {
    margin-top: 0;
  }
}

</style>

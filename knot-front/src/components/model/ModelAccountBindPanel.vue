<template>
  <div class="account-bind-panel">
    <div class="account-bind-panel__head">
      <div>
        <h3>账户绑定</h3>
        <p>同一模型只能绑定同一供应商的多个账户；网关按选择策略在这些账户间选路。</p>
      </div>
      <div class="account-bind-panel__strategy">
        <span class="account-bind-panel__strategy-label">选择策略</span>
        <EnumControl
          :model-value="strategy"
          enum-name="ModelPoolSelectionStrategyEnum"
          :include-codes="STRATEGY_CODES"
          :disabled="disabled"
          placeholder="请选择账户选择策略"
          style="width: 180px"
          @update:model-value="onStrategyChange"
        />
      </div>
    </div>

    <el-form-item label="添加账户" class="account-bind-pick">
      <ProviderAccountTreeSelect
        :model-value="selectedCodes"
        multiple
        :disabled="disabled"
        placeholder="选择供应商账户（可多选添加）"
        style="width: 100%"
        @change="onAccountSelectionChange"
      />
    </el-form-item>

    <el-table
      v-if="accounts.length"
      :data="accounts"
      row-key="accountCode"
      border
      size="small"
      class="account-bind-table"
    >
      <el-table-column label="账户" min-width="170" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="account-bind-table__code">{{ row.accountCode }}</span>
          <span v-if="accountTypeLabel(row.accountType)" class="account-bind-table__type">
            {{ accountTypeLabel(row.accountType) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="供应商" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ displayText(row.providerName) }}</template>
      </el-table-column>
      <el-table-column label="权重" width="130">
        <template #default="{ row }">
          <el-input-number
            :model-value="row.weight"
            :min="0"
            :max="100000"
            :step="10"
            :disabled="disabled"
            size="small"
            controls-position="right"
            style="width: 100%"
            @update:model-value="(value: number | undefined) => updateAccount(row, {weight: value ?? 0})"
          />
        </template>
      </el-table-column>
      <el-table-column label="优先级" width="130">
        <template #default="{ row }">
          <el-input-number
            :model-value="row.priority"
            :min="0"
            :max="100000"
            :step="10"
            :disabled="disabled"
            size="small"
            controls-position="right"
            style="width: 100%"
            @update:model-value="(value: number | undefined) => updateAccount(row, {priority: value ?? 0})"
          />
        </template>
      </el-table-column>
      <el-table-column label="启用" width="80" align="center">
        <template #default="{ row }">
          <el-switch
            :model-value="row.enabled === true"
            :disabled="disabled"
            @update:model-value="(value: string | number | boolean) => updateAccount(row, {enabled: value === true})"
          />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="80" align="center">
        <template #default="{ row }">
          <el-button link type="danger" :disabled="disabled" @click="removeAccount(row.accountCode)">移除</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div v-else class="account-bind-empty">尚未绑定供应商账户，请从上方多选添加</div>
  </div>
</template>

<script setup lang="ts">
import {computed, type PropType} from "vue";
import {ElMessage} from "element-plus";
import EnumControl from "../common/EnumControl.vue";
import ProviderAccountTreeSelect from "../provider/ProviderAccountTreeSelect.vue";
import {useEnumOptions} from "@/composables/useEnumOptions";
import {displayText} from "@/utils/format";
import type {ModelAccountBinding, ProviderAccountMeta, TreeNodeOption} from "@/types";

defineOptions({name: "ModelAccountBindPanel"});

/** 一期开放的账户选择策略：LEAST_LOAD 不开放（后端拒绝） */
const STRATEGY_CODES = ["WEIGHTED", "PRIORITY", "RANDOM"];

const props = defineProps({
  accounts: {type: Array as PropType<ModelAccountBinding[]>, default: () => []},
  strategy: {type: String, default: "WEIGHTED"},
  disabled: {type: Boolean, default: false}
});

const emit = defineEmits(["update:accounts", "update:strategy", "update:base-url"]);

const {labelOf} = useEnumOptions();

const selectedCodes = computed(() => props.accounts.map((item) => item.accountCode));

function accountTypeLabel(accountType: unknown): string {
  const code = String(accountType ?? "").trim();
  if (!code) {
    return "";
  }
  const label = labelOf("ProviderAccountTypeEnum", code, "");
  return label && label !== code ? label : "";
}

function onStrategyChange(value: unknown): void {
  emit("update:strategy", String(value || "WEIGHTED"));
}

function updateAccount(row: ModelAccountBinding, patch: Partial<ModelAccountBinding>): void {
  emit("update:accounts", props.accounts.map((item) =>
    item.accountCode === row.accountCode ? {...item, ...patch} : item));
}

function removeAccount(accountCode: string): void {
  emit("update:accounts", props.accounts.filter((item) => item.accountCode !== accountCode));
  emit("update:base-url", "");
}

function onAccountSelectionChange(selected: unknown): void {
  const nodes = (Array.isArray(selected) ? selected : selected ? [selected] : []) as TreeNodeOption<ProviderAccountMeta>[];
  const existing = new Map(props.accounts.map((item) => [item.accountCode, item]));
  const providers = new Set<string>();
  for (const node of nodes) {
    const providerCode = node.meta?.providerCode;
    if (providerCode) {
      providers.add(String(providerCode));
    }
  }
  if (providers.size > 1) {
    ElMessage.warning("同一模型只能绑定同一供应商的账户");
    return;
  }
  const next = nodes.map((node) => {
    const code = String(node.value);
    const current = existing.get(code);
    if (current) {
      return current;
    }
    const meta = node.meta;
    return {
      accountCode: code,
      accountType: meta?.accountType ?? null,
      providerName: meta?.providerName ?? null,
      weight: 100,
      priority: 100,
      enabled: true
    } satisfies ModelAccountBinding;
  });
  emit("update:accounts", next);
  emit("update:base-url", nodes[0]?.meta?.baseUrl ?? "");
}
</script>

<style scoped>
.account-bind-panel__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--knot-border, #ebeef5);
}

.account-bind-panel__head h3 {
  margin: 0;
  color: var(--knot-text, #303133);
  font-size: 13px;
  font-weight: 600;
}

.account-bind-panel__head p {
  margin: 4px 0 0;
  color: #909399;
  font-size: 12px;
}

.account-bind-panel__strategy {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: none;
}

.account-bind-panel__strategy-label {
  color: #606266;
  font-size: 12px;
  white-space: nowrap;
}

.account-bind-pick {
  margin-bottom: 10px;
}

.account-bind-table {
  width: 100%;
}

.account-bind-table :deep(.el-table__cell) {
  font-size: 12px;
}

.account-bind-table :deep(.el-input__wrapper) {
  box-shadow: 0 0 0 1px #AAAAAA inset;
}

.account-bind-table__code {
  font-size: 12px;
}

.account-bind-table__type {
  margin-left: 6px;
  color: #909399;
  font-size: 12px;
}

.account-bind-empty {
  border: 1px dashed var(--knot-border, #dcdfe6);
  background: var(--knot-panel-muted, #fafafa);
  color: #909399;
  font-size: 12px;
  padding: 14px;
  text-align: center;
}
</style>

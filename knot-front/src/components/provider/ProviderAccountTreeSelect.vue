<template>
  <TreeSelect
    v-bind="$attrs"
    :model-value="modelValue"
    :options="treeOptions"
    :loading="loading"
    :disabled="disabled"
    :placeholder="placeholder"
    :multiple="multiple"
    filterable
    clearable
    leaf-only
    @update:model-value="onUpdate"
    @change="onChange"
  />
</template>

<script setup lang="ts">
import {computed, onMounted, ref, watch, type PropType} from "vue";
import TreeSelect from "../common/TreeSelect.vue";
import {listProviderAccountOptions} from "@/api/options";
import {useEnumOptions} from "@/composables/useEnumOptions";
import type {OptionItem, ProviderAccountMeta, TreeNodeOption} from "@/types";

defineOptions({inheritAttrs: false});

/**
 * 供应商账户两级树下拉：父行=供应商（只展开/折叠），子行=账户（选中值恒为账户 code）。
 *
 * <p>数据策略：账户是配置型数据（个位数供应商 × 少量账户），onMounted 翻页聚合全量
 * （单页上限 50 = 后端 OptionQuery.MAX_PAGE_SIZE）后交给 TreeSelect 本地过滤；
 * 已选账户经 values 单查回显——enabledOnly=false 才能带回禁用账户，
 * 合并进树后禁用账户可见但禁选，不存在"已选项从树上消失"的退化。</p>
 */
const props = defineProps({
  modelValue: {type: [String, Number, Array] as PropType<string | number | (string | number)[] | null>, default: null},
  placeholder: {type: String, default: "请选择供应商账户"},
  disabled: {type: Boolean, default: false},
  /** 仅列启用账户，默认 true */
  enabledOnly: {type: Boolean, default: true},
  /** 多选：modelValue 为账户编码数组，单选用法保持标量 */
  multiple: {type: Boolean, default: false}
});

const emit = defineEmits(["update:modelValue", "change"]);

const ACCOUNT_PAGE_SIZE = 50;

const {labelOf} = useEnumOptions();

/** 子行展示「账户码（类型）」；类型未加载或缺失时只显示账户码。 */
function accountLabel(item: OptionItem<ProviderAccountMeta>): string {
  const code = String(item.value);
  const type = item.meta?.accountType;
  const typeLabel = type ? labelOf("ProviderAccountTypeEnum", type, "") : "";
  return typeLabel && typeLabel !== type ? `${code}（${typeLabel}）` : code;
}

const loading = ref(false);
const enabledItems = ref<OptionItem<ProviderAccountMeta>[]>([]);
/** 已选账户回显项（含禁用账户；全量列表 enabledOnly 会过滤掉它们） */
const echoItems = ref<OptionItem<ProviderAccountMeta>[]>([]);
/** 回显请求序号：modelValue 连续变化时丢弃过期响应，防止旧值覆盖新值 */
let echoSeq = 0;

/** 回显项优先（带禁用态），全量项补全；按 value 去重。 */
const mergedItems = computed(() => {
  const map = new Map<string, OptionItem<ProviderAccountMeta>>();
  for (const item of echoItems.value) {
    map.set(String(item.value), item);
  }
  for (const item of enabledItems.value) {
    map.set(String(item.value), item);
  }
  return Array.from(map.values());
});

const treeOptions = computed<TreeNodeOption<ProviderAccountMeta>[]>(() => {
  const groups = new Map<string, TreeNodeOption<ProviderAccountMeta>>();
  for (const item of mergedItems.value) {
    const providerCode = item.meta?.providerCode || "unknown";
    const providerName = item.meta?.providerName || providerCode;
    let parent = groups.get(providerCode);
    if (!parent) {
      parent = {value: providerCode, label: providerName, children: []};
      groups.set(providerCode, parent);
    }
    if (!parent.children) {
      parent.children = [];
    }
    parent.children.push({
      value: item.value,
      // 子行展示账户编码与类型标签（供应商信息由父行承载，robin 2026-10-22 拍板）
      label: accountLabel(item),
      disabled: item.disabled === true,
      meta: item.meta ?? null
    });
  }
  return Array.from(groups.values());
});

async function loadEnabled(): Promise<void> {
  loading.value = true;
  try {
    const items: OptionItem<ProviderAccountMeta>[] = [];
    let pageNum = 1;
    let total = Number.POSITIVE_INFINITY;
    while (items.length < total) {
      const page = await listProviderAccountOptions({
        pageNum,
        pageSize: ACCOUNT_PAGE_SIZE,
        enabledOnly: props.enabledOnly
      });
      total = page.total;
      items.push(...(page.list || []));
      if (!page.list || page.list.length === 0) {
        break;
      }
      pageNum += 1;
    }
    enabledItems.value = items;
  } finally {
    loading.value = false;
  }
}

function selectedCodes(value: unknown): string[] {
  if (Array.isArray(value)) {
    return value.map(String).filter((code) => code !== "");
  }
  if (value == null || value === "") {
    return [];
  }
  return [String(value)];
}

/** 已选账户 values 单查回显；enabledOnly=false 才能拿到禁用账户（byValues SQL 带禁用标记）。 */
async function loadEcho(values: string[]): Promise<void> {
  const seq = ++echoSeq;
  const page = await listProviderAccountOptions({values, enabledOnly: false});
  if (seq !== echoSeq) {
    return;
  }
  echoItems.value = page.list || [];
}

watch(
  () => props.modelValue,
  (value) => {
    const codes = selectedCodes(value);
    if (codes.length === 0) {
      echoItems.value = [];
      return;
    }
    const covered = new Set(mergedItems.value.map((item) => String(item.value)));
    const missing = codes.filter((code) => !covered.has(code));
    if (missing.length > 0) {
      loadEcho(missing);
    }
  },
  {immediate: true, deep: true}
);

onMounted(() => {
  loadEnabled();
});

function onUpdate(value: unknown): void {
  emit("update:modelValue", value);
}

/** change 签名：(account | account[], value)——多选时 selected 为节点数组。 */
function onChange(value: unknown, selected: unknown): void {
  const fallback = props.multiple ? [] : null;
  emit("change", (selected as TreeNodeOption<ProviderAccountMeta> | TreeNodeOption<ProviderAccountMeta>[] | null) ?? fallback, value);
}
</script>

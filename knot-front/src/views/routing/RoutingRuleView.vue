<template>
  <PageSection>
    <div class="list-page-shell">
      <FilterBar @query="handleQuery" @reset="handleReset">
        <KeywordInput
          v-model="query.keyword"
          placeholder="按规则编码、名称、应用、用户筛选"
          @query="handleQuery"
        />
      </FilterBar>

      <section class="list-page-block list-page-block--content">
        <div class="list-page-toolbar">
          <div class="list-page-toolbar__actions list-page-toolbar__actions--start">
            <el-button type="primary" @click="openCreate">新建规则</el-button>
          </div>
          <div class="list-page-toolbar__actions list-page-toolbar__actions--end">
            <el-segmented v-model="scope" :options="scopeOptions" @change="onScopeChange" />
          </div>
        </div>

        <RoutingRuleListPanel
          :rows="rows"
          :loading="loading"
          :total="total"
          :page-num="pageNum"
          :page-size="pageSize"
          :show-refresh="false"
          @edit="openEdit"
          @test="openTest"
          @batch="openBatchTest"
          @log="openChangeLog"
          @page-change="onPageChange"
          @size-change="onSizeChange"
          @changed="load"
        />
      </section>
    </div>

    <RoutingRuleFormDrawer v-model="formVisible" :rule-id="editingRuleId" @saved="onRuleSaved" />

    <RoutingRuleTestDrawer
      v-model="testVisible"
      :rule-id="testRuleId"
      :rule-name="testRuleName"
      :rule-code="testRuleCode"
      :secret-key="testSecretKey"
      :consumer-return-usage-detail="testConsumerReturnUsageDetail"
    />

    <!-- 多维验证：勾选多条预设用例并发跑，只看成功/失败，失败自动归因到参数 -->
    <RoutingRuleBatchTestDrawer
      v-model="batchVisible"
      :rule-id="batchRuleId"
      :rule-name="batchRuleName"
      :rule-code="batchRuleCode"
      :secret-key="batchSecretKey"
    />

    <OperationLogDrawer
      v-model="logDrawer"
      :title="`路由规则变更日志 - ${logRuleName || ''}`"
      :load-logs="loadRoutingRuleOperationLogs"
    />
  </PageSection>
</template>

<script setup lang="ts">
import type {Dict, Row} from "@/types";
import {ref} from "vue";
import PageSection from "../../components/common/PageSection.vue";
import FilterBar from "../../components/common/FilterBar.vue";
import KeywordInput from "../../components/common/KeywordInput.vue";
import {useListQuery} from "@/composables/useListQuery";
import OperationLogDrawer from "../../components/common/OperationLogDrawer.vue";
import RoutingRuleListPanel from "../../components/routing/RoutingRuleListPanel.vue";
import RoutingRuleFormDrawer from "../../components/routing/RoutingRuleFormDrawer.vue";
import RoutingRuleTestDrawer from "../../components/routing/RoutingRuleTestDrawer.vue";
import RoutingRuleBatchTestDrawer from "../../components/routing/RoutingRuleBatchTestDrawer.vue";
import {listRoutingRuleOperationLogs} from "@/api/operationLogs";
import {listRoutingRules, getRoutingConsumerByCode} from "@/api/routing";
import {useLogDrawer} from "@/composables/useLogDrawer";
import {useFormDrawer} from "@/composables/useFormDrawer";
import {useRoutingRuleScope, type RoutingRuleScope} from "@/composables/useRoutingRuleScope";
const {id: logRuleId, name: logRuleName, visible: logDrawer, open: openChangeLog} = useLogDrawer({labelFields: ["name", "ruleCode"]});
// 编辑抽屉只收规则 id：列表不再下发限流/额度、重试、摘除与选择策略，整表数据按 id 拉详情获取
const {visible: formVisible, editing: editingRuleId, openCreate, openEdit} = useFormDrawer<number | null>({
  emptyValue: null,
  toEditing: (row) => row.id as number
});

const {scope, setScope, loadScopePreference} = useRoutingRuleScope();

const scopeOptions = [
  {label: "我创建的", value: "mine"},
  {label: "全部", value: "all"}
];

const {
  query,
  rows,
  loading,
  total,
  pageNum,
  pageSize,
  load,
  onPageChange,
  onSizeChange,
  resetPage,
  handleQuery,
  handleReset
} = useListQuery({
  apiFn: (params: Dict) => listRoutingRules({...params, mineOnly: scope.value === "mine"}),
  fields: {keyword: ""}
});

function onScopeChange(value: string | number | boolean) {
  const next: RoutingRuleScope = value === "mine" ? "mine" : "all";
  void setScope(next);
  return resetPage();
}

/** 服务端记住的作用域与本地不同（如换设备）时，以服务端为准并重查列表 */
async function restoreScopePreference() {
  const changed = await loadScopePreference();
  if (changed) {
    await resetPage();
  }
}

const testVisible = ref(false);
const testRuleId = ref<number | null>(null);
const testRuleName = ref("");
const testRuleCode = ref("");
const testSecretKey = ref("");
const testConsumerReturnUsageDetail = ref(false);

const batchVisible = ref(false);
const batchRuleId = ref<number | null>(null);
const batchRuleName = ref("");
const batchRuleCode = ref("");
const batchSecretKey = ref("");

function onRuleSaved() {
  resetPage();
}

async function openTest(row: Row) {
  testRuleId.value = row.id;
  testRuleName.value = row.name || row.ruleCode || "";
  testRuleCode.value = row.ruleCode || "";
  const consumer = await loadConsumerContext(row.consumerCode);
  testSecretKey.value = consumer.secretKey;
  testConsumerReturnUsageDetail.value = consumer.returnUsageDetail;
  testVisible.value = true;
}

/**
 * 多维验证入口：与单条测试同一份消费者上下文（密钥 + 规则编码），只是抽屉不同。
 * 两个抽屉各持自己的状态，避免「关掉一个把另一个的密钥清了」。
 */
async function openBatchTest(row: Row) {
  batchRuleId.value = row.id;
  batchRuleName.value = row.name || row.ruleCode || "";
  batchRuleCode.value = row.ruleCode || "";
  const consumer = await loadConsumerContext(row.consumerCode);
  batchSecretKey.value = consumer.secretKey;
  batchVisible.value = true;
}

/**
 * 取规则绑定消费者的密钥与「返回消费详情」开关：规则实际只绑一个消费者（consumerCode），
 * 抽屉以该消费者的密钥发起测试。走按业务码取详情端点（而非主键 id），
 * 下拉候选用 POST /options，刻意不含 secretKey。
 */
async function loadConsumerContext(consumerCode: string | null | undefined) {
  if (!consumerCode) {
    return {secretKey: "", returnUsageDetail: false};
  }
  try {
    const detail = await getRoutingConsumerByCode(consumerCode);
    return {
      secretKey: detail?.secretKey || "",
      returnUsageDetail: detail?.returnUsageDetail === true
    };
  } catch {
    return {secretKey: "", returnUsageDetail: false};
  }
}

function loadRoutingRuleOperationLogs() {
  return listRoutingRuleOperationLogs(logRuleId.value!);
}


load();
void restoreScopePreference();
</script>

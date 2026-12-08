<template>
  <div>
    <el-table v-loading="loading" :data="rows" :row-class-name="rowClassName" stripe border>
      <el-table-column prop="id" label="ID" width="80" align="center" header-align="center" />
      <el-table-column prop="ruleCode" label="规则编码" min-width="240" show-overflow-tooltip />
      <el-table-column label="路由目标" min-width="240">
        <template #default="{ row }">
          <div v-if="targetsLabel(row.targets).length" class="cell-targets">
            <span
              v-for="(label, index) in targetsLabel(row.targets)"
              :key="index"
              class="cell-targets__line"
            >{{ label }}</span>
          </div>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="消费者" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">
          {{ consumerNameLabel(row.consumerName) }}
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="170" align="center" show-overflow-tooltip>
        <template #default="{ row }">
          {{ formatDateTime(row.updatedAt) }}
        </template>
      </el-table-column>
      <el-table-column label="启用" width="90" align="center">
        <template #default="{ row }">
          <el-switch
            :model-value="isRowEnabled(row)"
            :loading="togglingId === row.id"
            :disabled="isDeletedRow(row)"
            inline-prompt
            active-text="启用"
            inactive-text="禁用"
            @change="(value) => handleEnabledChange(row, value)"
          />
        </template>
      </el-table-column>
      <el-table-column label="应用" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">
          {{ displayText(row.appName) }}
        </template>
      </el-table-column>
      <el-table-column label="应用场景" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">
          {{ displayText(row.appScenario) }}
        </template>
      </el-table-column>
      <el-table-column label="归属用户" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          {{ userLabel(row) }}
        </template>
      </el-table-column>
      <el-table-column label="统一模型" min-width="240" show-overflow-tooltip>
        <template #default="{ row }">
          {{ displayText(row.logicalModelName || row.logicalModelCode) }}
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="170" align="center" show-overflow-tooltip>
        <template #default="{ row }">
          {{ formatDateTime(row.createdAt) }}
        </template>
      </el-table-column>
      <el-table-column label="操作" width="200" align="center" fixed="right" header-align="center">
        <template #default="{ row }">
          <RowActions :actions="rowActions(row)" @action="(action) => handleAction(action, row)" />
        </template>
      </el-table-column>
    </el-table>

    <ListPagination
      :total="total"
      :page-num="pageNum"
      :page-size="pageSize"
      :show-refresh="showRefresh"
      @refresh="emit('refresh')"
      @page-change="(page) => emit('page-change', page)"
      @size-change="(size) => emit('size-change', size)"
    />
  </div>
</template>

<script setup lang="ts">
import {isRowEnabled, normalizeEnabledFlag} from "@/utils/enabledFlag";
import {DataAnalysis, Delete, Document, Edit, RefreshLeft, VideoPlay} from "@element-plus/icons-vue";
import ListPagination from "../common/ListPagination.vue";
import RowActions from "../common/RowActions.vue";
import {ElMessage, ElMessageBox} from "element-plus";
import {deleteRoutingRule, restoreRoutingRule, updateRoutingRuleStatus} from "@/api/routing";
import {useEnabledToggle} from "@/composables/useEnabledToggle";
import {formatDateTime, displayText} from "@/utils/format";
import {deletedRowClassName, isDeletedRow} from "@/utils/rowState";
import type {PropType} from "vue";
import type {Row, RowAction} from "@/types";


defineProps({
  rows: { type: Array as PropType<Row[]>, default: (): Row[] => [] },
  loading: { type: Boolean, default: false },
  total: { type: Number, default: 0 },
  pageNum: { type: Number, default: 1 },
  pageSize: { type: Number, default: 20 },
  showRefresh: { type: Boolean, default: true }
});

const emit = defineEmits([
  "create",
  "refresh",
  "edit",
  "test",
  "batch",
  "log",
  "page-change",
  "size-change",
  "changed"
]);

const { togglingId, onEnabledChange } = useEnabledToggle({
  updateApi: updateRoutingRuleStatus
});

/** 已删除行：浅红底标识（排序已由后端 is_deleted asc 沉到末尾） */
const rowClassName = deletedRowClassName;

/** 已删除行只留「日志 / 恢复」：编辑、测试、多维验证与再删除都无意义 */
function rowActions(row: Row): RowAction[] {
  if (isDeletedRow(row)) {
    return [
      {key: "log", label: "日志", icon: Document},
      {key: "restore", label: "恢复", icon: RefreshLeft, type: "success"}
    ];
  }
  return [
    {key: "edit", label: "编辑", icon: Edit},
    {key: "test", label: "测试", icon: VideoPlay},
    {key: "batch", label: "多维验证", icon: DataAnalysis},
    {key: "log", label: "日志", icon: Document},
    {key: "delete", label: "删除", icon: Delete, type: "danger"}
  ];
}

function targetsLabel(targets: unknown): string[] {
  if (!Array.isArray(targets) || !targets.length) {
    return [];
  }
  return targets.map((t: Row) => {
    const code = t.targetCode || t.targetId || "";
    return t.primary ? `${code}（主）` : String(code);
  });
}

function consumerNameLabel(consumerName: unknown) {
  return consumerName ? String(consumerName) : "-";
}

/** 归属用户展示为「姓名(用户名)」；真实姓名为空时回退纯用户名 */
function userLabel(row: Row): string {
  const username = row.username;
  const realName = row.userRealName;
  if (realName) {
    return `${realName}(${username})`;
  }
  return displayText(username);
}

function handleAction(action: string, row: Row): void {
  if (action === "edit") {
    emit("edit", row);
    return;
  }
  if (action === "test") {
    emit("test", row);
    return;
  }
  if (action === "batch") {
    emit("batch", row);
    return;
  }
  if (action === "log") {
    emit("log", row);
    return;
  }
  if (action === "delete") {
    handleDelete(row);
    return;
  }
  if (action === "restore") {
    handleRestore(row);
  }
}

/**
 * 逻辑删除：不物理删除，行仍留在列表末尾（浅红底）并可恢复。
 * rule_code 唯一键不区分删除态，删除后同编码无法新建，所以确认文案说「可恢复」而不是「不可恢复」。
 * 后端错误提示由 http 层统一弹出，这里只发成功消息。
 */
async function handleDelete(row: Row): Promise<void> {
  await ElMessageBox.confirm(
    `确认删除路由规则“${row.name || row.ruleCode}”？删除后仍保留在列表末尾，可恢复。`,
    "删除规则",
    {type: "warning", confirmButtonText: "确认删除", cancelButtonText: "取消"}
  );
  await deleteRoutingRule(Number(row.id));
  ElMessage.success("已删除");
  emit("changed");
}

/** 恢复已删除规则：只清删除标记，启用态需另行打开（后端不自动启用） */
async function handleRestore(row: Row): Promise<void> {
  await restoreRoutingRule(Number(row.id));
  ElMessage.success("已恢复，规则保持停用，需手动启用");
  emit("changed");
}

async function handleEnabledChange(row: Row, enabled: string | number | boolean) {
  const flag = normalizeEnabledFlag(enabled);
  // 列表开关是第二个「启用」入口，抽屉的提交校验管不到它。
  // 不预检就只会看到开关打开后被后端 400 静默弹回；这里直接给出可执行提示。
  if (flag && row.appId == null) {
    const prev = isRowEnabled(row);
    row.enabled = prev; // 受控开关强制回弹；脏数据行也保持原值，不掩盖问题
    ElMessage.warning("启用规则前请先绑定应用");
    return;
  }
  await onEnabledChange(row, enabled);
  emit("changed");
}
</script>

<style scoped>
.cell-targets {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 2px 0;
}

/* 路由目标每个目标独占一行，字号比常规单元格小一号 */
.cell-targets__line {
  display: block;
  color: var(--el-text-color-regular);
  font-size: 12px;
  line-height: 1.5;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>

// @vitest-environment jsdom
import {describe, it, expect, vi, beforeEach, afterEach} from "vitest";
import {readFileSync} from "node:fs";
import {resolve} from "node:path";
import {nextTick} from "vue";
import {mount, flushPromises} from "@vue/test-utils";
import {ElMessage, ElMessageBox, ElSwitch} from "element-plus";
import type {Row} from "@/types";
import RoutingRuleListPanel from "@/components/routing/RoutingRuleListPanel.vue";

// 隔离网络：列表行的启用开关 / 删除 / 恢复最终都调这些 API
vi.mock("@/api/routing", () => ({
  updateRoutingRuleStatus: vi.fn().mockResolvedValue(undefined),
  deleteRoutingRule: vi.fn().mockResolvedValue(undefined),
  restoreRoutingRule: vi.fn().mockResolvedValue(undefined)
}));

import {deleteRoutingRule, restoreRoutingRule, updateRoutingRuleStatus} from "@/api/routing";

/**
 * 「启用规则必须绑定应用」在列表开关这个第二入口的守门。
 *
 * 抽屉的 submit 校验只管表单保存；这里的开关直接调 /status 接口，
 * 旧实现没有任何前置检查，用户只会看到开关打开后被后端 400 静默弹回。
 * 后端仍是唯一权威校验，前端预检只负责给出可执行提示、不发无效请求。
 */
function row(id: number, enabled: boolean, appId: number | null, appName: string | null = "应用一"): Row {
  return {
    id, enabled, appId, appName,
    ruleCode: `R_${id}`, targets: [], consumerName: "消费者一",
    appScenario: null, username: null, userRealName: null,
    logicalModelName: null, logicalModelCode: null,
    updatedAt: "", createdAt: ""
  } as Row;
}

/** 已逻辑删除的行：后端列表项下发 deleted=true（boolean，不是 0/1），排序已由后端沉到末尾 */
function deletedRow(id: number): Row {
  return {...row(id, false, 1), deleted: true} as Row;
}

/**
 * RowActions 替身：保留 actions prop 供断言，同时把点击转发成 action 事件。
 * 用 true 做 stub 只能验证「渲染了」，验证不了「已删除行剩几个动作」。
 */
const RowActionsStub = {
  name: "RowActions",
  props: ["actions"],
  emits: ["action"],
  template: "<div class='row-actions-stub' />"
};

async function mountList(rows: Row[]) {
  const wrapper = mount(RoutingRuleListPanel, {
    props: {rows},
    global: {stubs: {ListPagination: true, RowActions: RowActionsStub}}
  });
  // el-table 在 jsdom 下需要两次 nextTick 才把 body 行渲染出来
  await nextTick();
  await nextTick();
  return wrapper;
}

/** 取第 index 行的操作 key 序列（顺序即界面顺序） */
function actionsOf(wrapper: Awaited<ReturnType<typeof mountList>>, index: number): string[] {
  const component = wrapper.findAllComponents(RowActionsStub)[index];
  return (component.props("actions") as Array<{ key: string }>).map((action) => action.key);
}

// jsdom 环境下 import.meta.url 不是 file scheme，用 vitest 的 cwd（knot-front）定位源码
const source = readFileSync(
  resolve(process.cwd(), "src/components/routing/RoutingRuleListPanel.vue"),
  "utf8"
);

describe("RoutingRuleListPanel 启用开关前置守卫", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.spyOn(ElMessage, "warning").mockImplementation(() => ({}) as never);
    vi.spyOn(ElMessage, "success").mockImplementation(() => ({}) as never);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("未绑定应用的停用规则：启用被拦，不调状态接口且提示可执行的下一步", async () => {
    const rows = [row(1, false, null)];
    const wrapper = await mountList(rows);

    await wrapper.findAllComponents(ElSwitch)[0].vm.$emit("change", true);
    await flushPromises();
    await nextTick();

    expect(updateRoutingRuleStatus).not.toHaveBeenCalled();
    expect(vi.mocked(ElMessage.warning)).toHaveBeenCalledWith("启用规则前请先绑定应用");
    expect(rows[0].enabled).toBe(false);
    expect(wrapper.emitted("changed")).toBeFalsy();
  });

  it("已绑定应用的停用规则：启用正常走状态接口", async () => {
    const rows = [row(2, false, 12)];
    const wrapper = await mountList(rows);

    await wrapper.findAllComponents(ElSwitch)[0].vm.$emit("change", true);
    await flushPromises();

    expect(updateRoutingRuleStatus).toHaveBeenCalledWith(2, true);
    expect(vi.mocked(ElMessage.warning)).not.toHaveBeenCalled();
    expect(wrapper.emitted("changed")).toBeTruthy();
  });

  it("停用一条已启用的脏数据规则不受绑定应用约束", async () => {
    const rows = [row(3, true, null)];
    const wrapper = await mountList(rows);

    await wrapper.findAllComponents(ElSwitch)[0].vm.$emit("change", false);
    await flushPromises();

    expect(updateRoutingRuleStatus).toHaveBeenCalledWith(3, false);
    expect(vi.mocked(ElMessage.warning)).not.toHaveBeenCalled();
  });

  it("应用名空值走统一占位出口 displayText", () => {
    expect(source).toContain("{{ displayText(row.appName) }}");
    expect(source).not.toContain('prop="appName"');
  });
});

describe("RoutingRuleListPanel 逻辑删除", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.spyOn(ElMessage, "success").mockImplementation(() => ({}) as never);
    vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("已删除行：浅红底 + 开关禁用 + 只留日志与恢复", async () => {
    const wrapper = await mountList([row(11, false, 1), deletedRow(12)]);

    expect(wrapper.findAll(".el-table__row.row-deleted").length).toBe(1);
    expect(wrapper.findAllComponents(ElSwitch)[1].props("disabled")).toBe(true);
    expect(actionsOf(wrapper, 1)).toEqual(["log", "restore"]);
  });

  it("在用行：操作列含删除，不含恢复", async () => {
    const wrapper = await mountList([row(13, true, 1)]);

    expect(actionsOf(wrapper, 0)).toEqual(["edit", "test", "batch", "log", "delete"]);
  });

  it("确认删除后调删除接口并刷新列表", async () => {
    const wrapper = await mountList([row(14, true, 1)]);

    wrapper.findAllComponents(RowActionsStub)[0].vm.$emit("action", "delete");
    await flushPromises();

    expect(ElMessageBox.confirm).toHaveBeenCalled();
    expect(deleteRoutingRule).toHaveBeenCalledWith(14);
    expect(wrapper.emitted("changed")).toBeTruthy();
  });

  it("恢复只调恢复接口，不顺手改启用态", async () => {
    const wrapper = await mountList([deletedRow(15)]);

    wrapper.findAllComponents(RowActionsStub)[0].vm.$emit("action", "restore");
    await flushPromises();

    expect(restoreRoutingRule).toHaveBeenCalledWith(15);
    // 恢复后规则保持停用：自动启用会让误删的规则在没人盯着时重新上线
    expect(updateRoutingRuleStatus).not.toHaveBeenCalled();
    expect(wrapper.emitted("changed")).toBeTruthy();
  });
});

// @vitest-environment jsdom
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount, type VueWrapper} from "@vue/test-utils";
import {ElInputNumber, ElMessage} from "element-plus";
import ModelAccountBindPanel from "@/components/model/ModelAccountBindPanel.vue";
import type {Dict} from "@/types";

vi.mock("@/composables/useEnumOptions", () => ({
  useEnumOptions: () => ({
    labelOf: (_enumName: string, code: unknown, fallback?: string) =>
      code === "OFFICIAL" ? "官方直连" : (fallback ?? "")
  })
}));

const AccountTreeStub = {
  name: "ProviderAccountTreeSelect",
  props: {
    modelValue: {type: [Array, String], default: null},
    multiple: {type: Boolean, default: false},
    disabled: {type: Boolean, default: false},
    placeholder: {type: String, default: ""}
  },
  emits: ["change", "update:modelValue"],
  template: "<i class='account-tree-stub'/>"
};

const EnumControlStub = {
  name: "EnumControl",
  props: ["modelValue", "enumName", "includeCodes", "disabled"],
  emits: ["update:modelValue"],
  template: "<i class='strategy-stub'>{{ modelValue }}</i>"
};

function mountPanel(props: Dict = {}): VueWrapper {
  return mount(ModelAccountBindPanel, {
    props: {
      accounts: [
        {accountCode: "acct-1", accountType: "OFFICIAL", providerName: "OpenAI", weight: 100, priority: 100, enabled: true}
      ],
      strategy: "WEIGHTED",
      ...props
    },
    global: {stubs: {ProviderAccountTreeSelect: AccountTreeStub, EnumControl: EnumControlStub}}
  });
}

function node(value: string, providerCode = "prov-1", baseUrl = "https://api.openai.com/v1") {
  return {
    value,
    label: `${value}（官方直连）`,
    meta: {providerCode, providerName: providerCode === "prov-1" ? "OpenAI" : "Claude", accountType: "OFFICIAL", baseUrl}
  };
}

beforeEach(() => {
  vi.clearAllMocks();
  vi.spyOn(ElMessage, "warning").mockImplementation(() => ({}) as never);
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe("ModelAccountBindPanel 账户绑定面板", () => {
  it("空态提示 + 多选树 + 策略只开放一期三档（不含 LEAST_LOAD）", () => {
    const wrapper = mountPanel({accounts: []});

    expect(wrapper.text()).toContain("尚未绑定供应商账户");
    const tree = wrapper.findComponent(AccountTreeStub);
    expect(tree.props("multiple")).toBe(true);
    expect(tree.props("modelValue")).toEqual([]);

    const strategy = wrapper.findComponent(EnumControlStub);
    expect(strategy.props("enumName")).toBe("ModelPoolSelectionStrategyEnum");
    expect(strategy.props("includeCodes")).toEqual(["WEIGHTED", "PRIORITY", "RANDOM"]);
  });

  it("同供应商多选添加：保留已有配置、新账户补默认权重/优先级/启用并回传 baseUrl", async () => {
    const wrapper = mountPanel();
    const nodes = [node("acct-1"), node("acct-2")];

    await wrapper.findComponent(AccountTreeStub).vm.$emit("change", nodes, ["acct-1", "acct-2"]);
    await flushPromises();

    const accounts = wrapper.emitted("update:accounts")?.at(-1)?.[0] as Dict[];
    expect(accounts).toEqual([
      {accountCode: "acct-1", accountType: "OFFICIAL", providerName: "OpenAI", weight: 100, priority: 100, enabled: true},
      {accountCode: "acct-2", accountType: "OFFICIAL", providerName: "OpenAI", weight: 100, priority: 100, enabled: true}
    ]);
    expect(wrapper.emitted("update:base-url")?.at(-1)).toEqual(["https://api.openai.com/v1"]);
  });

  it("跨供应商多选被拒绝：提示同供应商约束且不发更新", async () => {
    const wrapper = mountPanel();

    await wrapper.findComponent(AccountTreeStub).vm.$emit("change", [node("acct-1"), node("acct-2", "prov-2")], []);
    await flushPromises();

    expect(vi.mocked(ElMessage.warning)).toHaveBeenCalledWith("同一模型只能绑定同一供应商的账户");
    expect(wrapper.emitted("update:accounts")).toBeFalsy();
  });

  it("修改权重与移除账户都通过 update:accounts 整体回传", async () => {
    const wrapper = mountPanel();
    await flushPromises();
    const weightInput = wrapper.findComponent(ElInputNumber);
    await weightInput.vm.$emit("update:modelValue", 30);
    await flushPromises();

    expect((wrapper.emitted("update:accounts")?.at(-1)?.[0] as Dict[])[0].weight).toBe(30);

    await wrapper.find(".account-bind-table .el-button").trigger("click");
    await flushPromises();
    expect(wrapper.emitted("update:accounts")?.at(-1)?.[0]).toEqual([]);
  });

  it("切换策略回传 update:strategy", async () => {
    const wrapper = mountPanel();

    await wrapper.findComponent(EnumControlStub).vm.$emit("update:modelValue", "RANDOM");
    await flushPromises();

    expect(wrapper.emitted("update:strategy")?.at(-1)).toEqual(["RANDOM"]);
  });
});

// @vitest-environment jsdom
import {afterEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {defineComponent} from "vue";
import ProviderAccountTreeSelect from "./ProviderAccountTreeSelect.vue";

vi.mock("@/api/options", () => ({
  listProviderAccountOptions: vi.fn()
}));

vi.mock("@/composables/useEnumOptions", () => {
  const labels: Record<string, string> = {
    OFFICIAL: "官方直连",
    OFFICIAL_TRANSFER: "官转",
    POOL: "号池"
  };
  return {
    useEnumOptions: () => ({
      labelOf: (_enumName: string, code: unknown, fallback?: string) =>
        (typeof code === "string" && labels[code]) || fallback || ""
    })
  };
});

const TreeSelectStub = defineComponent({
  name: "TreeSelect",
  props: {options: {type: Array, default: () => []}, modelValue: {default: null}, multiple: {type: Boolean, default: false}},
  emits: ["update:modelValue", "change"],
  template: "<div class='tree-select-stub'/>"
});

const mounted: ReturnType<typeof mount>[] = [];

afterEach(() => {
  mounted.splice(0).forEach((wrapper) => wrapper.unmount());
});

describe("供应商账户树选择器 · 选项展示类型标签", () => {
  it("子行 label 为 账户码（类型标签），缺类型或未识别类型时只显示账户码", async () => {
    const {listProviderAccountOptions} = await import("@/api/options");
    vi.mocked(listProviderAccountOptions).mockResolvedValue({
      list: [
        {value: "openai-default", label: "OpenAI / openai-default", meta: {providerCode: "openai", providerName: "OpenAI", baseUrl: "https://api.openai.com", accountType: "OFFICIAL"}},
        {value: "openai-pool", label: "OpenAI / openai-pool", meta: {providerCode: "openai", providerName: "OpenAI", baseUrl: "https://api.openai.com", accountType: "POOL"}},
        {value: "openai-legacy", label: "OpenAI / openai-legacy", meta: {providerCode: "openai", providerName: "OpenAI", baseUrl: "https://api.openai.com"}},
        {value: "openai-future", label: "OpenAI / openai-future", meta: {providerCode: "openai", providerName: "OpenAI", baseUrl: "https://api.openai.com", accountType: "FUTURE"}}
      ],
      total: 4
    } as never);

    const wrapper = mount(ProviderAccountTreeSelect, {
      props: {modelValue: null},
      global: {stubs: {TreeSelect: TreeSelectStub}}
    });
    mounted.push(wrapper);
    await flushPromises();

    const options = wrapper.findComponent(TreeSelectStub).props("options") as Array<{label: string; children: Array<{label: string}>}>;
    expect(options).toHaveLength(1);
    expect(options[0].label).toBe("OpenAI");
    expect(options[0].children.map((child) => child.label)).toEqual([
      "openai-default（官方直连）",
      "openai-pool（号池）",
      "openai-legacy",
      "openai-future"
    ]);
  });

  it("多选：multiple 透传，数组已选按 values 回显，change 透传节点数组", async () => {
    const {listProviderAccountOptions} = await import("@/api/options");
    vi.mocked(listProviderAccountOptions).mockResolvedValue({
      list: [
        {value: "acct-1", label: "acct-1", meta: {providerCode: "openai", providerName: "OpenAI", baseUrl: "https://api.openai.com", accountType: "OFFICIAL"}},
        {value: "acct-2", label: "acct-2", meta: {providerCode: "openai", providerName: "OpenAI", baseUrl: "https://api.openai.com", accountType: "POOL"}}
      ],
      total: 2
    } as never);

    const wrapper = mount(ProviderAccountTreeSelect, {
      props: {modelValue: ["acct-1", "acct-2"], multiple: true},
      global: {stubs: {TreeSelect: TreeSelectStub}}
    });
    mounted.push(wrapper);
    await flushPromises();

    const tree = wrapper.findComponent(TreeSelectStub);
    expect(tree.props("multiple")).toBe(true);
    expect(listProviderAccountOptions).toHaveBeenCalledWith({values: ["acct-1", "acct-2"], enabledOnly: false});

    const nodes = [{value: "acct-1", label: "acct-1", meta: {providerCode: "openai"}}];
    await tree.vm.$emit("change", ["acct-1"], nodes);
    await flushPromises();
    expect(wrapper.emitted("change")?.at(-1)?.[0]).toEqual(nodes);
  });
});

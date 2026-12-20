// @vitest-environment jsdom
import {beforeEach, describe, expect, it, vi} from "vitest";

const hoisted = vi.hoisted(() => ({
  listRoutingRules: vi.fn(),
  getRoutingConsumerByCode: vi.fn(),
  getMySettings: vi.fn(),
  saveMySettings: vi.fn(),
  replace: vi.fn()
}));

vi.mock("vue-router", async (importOriginal) => {
  const actual = await importOriginal<typeof import("vue-router")>();
  return {
    ...actual,
    useRoute: () => ({query: {}}),
    useRouter: () => ({replace: hoisted.replace})
  };
});

vi.mock("@/api/routing", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/routing")>();
  return {
    ...actual,
    listRoutingRules: hoisted.listRoutingRules,
    getRoutingConsumerByCode: hoisted.getRoutingConsumerByCode
  };
});

vi.mock("@/api/userSettings", () => ({
  getMySettings: hoisted.getMySettings,
  saveMySettings: hoisted.saveMySettings
}));

import {flushPromises, mount} from "@vue/test-utils";
import RoutingRuleView from "@/views/routing/RoutingRuleView.vue";

const stubs = {
  PageSection: {template: "<div><slot /></div>"},
  FilterBar: {template: "<div><slot /></div>"},
  KeywordInput: true,
  RoutingRuleListPanel: true,
  RoutingRuleFormDrawer: true,
  RoutingRuleTestDrawer: true,
  RoutingRuleBatchTestDrawer: true,
  OperationLogDrawer: true
};

function mountView() {
  return mount(RoutingRuleView, {global: {stubs}});
}

describe("RoutingRuleView scope switch", () => {
  beforeEach(() => {
    localStorage.clear();
    vi.clearAllMocks();
    hoisted.listRoutingRules.mockResolvedValue({list: [], total: 0});
    hoisted.getMySettings.mockResolvedValue({});
    hoisted.saveMySettings.mockResolvedValue({});
    hoisted.getRoutingConsumerByCode.mockResolvedValue({});
  });

  it("queries mine by default on first visit", async () => {
    mountView();
    await flushPromises();
    expect(hoisted.listRoutingRules).toHaveBeenCalledWith(
      expect.objectContaining({mineOnly: true, pageNum: 1})
    );
  });

  it("re-queries all and remembers the choice after switching", async () => {
    localStorage.setItem("knot_token", "token");
    const wrapper = mountView();
    await flushPromises();
    hoisted.listRoutingRules.mockClear();

    const segmented = wrapper.findComponent({name: "ElSegmented"});
    segmented.vm.$emit("update:modelValue", "all");
    segmented.vm.$emit("change", "all");
    await flushPromises();

    expect(hoisted.listRoutingRules).toHaveBeenCalledWith(
      expect.objectContaining({mineOnly: false})
    );
    expect(localStorage.getItem("knot-routing-rule-scope")).toBe("all");
    expect(hoisted.saveMySettings).toHaveBeenCalledWith(
      {routing_rule_scope: "all"},
      {silentError: true, skipIdleTouch: true}
    );
  });

  it("restores the remote all preference and re-queries on open", async () => {
    localStorage.setItem("knot_token", "token");
    hoisted.getMySettings.mockResolvedValue({routing_rule_scope: "all"});
    mountView();
    await flushPromises();

    expect(localStorage.getItem("knot-routing-rule-scope")).toBe("all");
    expect(hoisted.listRoutingRules).toHaveBeenLastCalledWith(
      expect.objectContaining({mineOnly: false})
    );
  });
});

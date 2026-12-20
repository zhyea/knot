// @vitest-environment jsdom
import {beforeEach, describe, expect, it, vi} from "vitest";

const api = vi.hoisted(() => ({
  getMySettings: vi.fn(),
  saveMySettings: vi.fn()
}));

vi.mock("@/api/userSettings", () => api);

async function loadComposable() {
  vi.resetModules();
  return await import("@/composables/useRoutingRuleScope");
}

describe("useRoutingRuleScope", () => {
  beforeEach(() => {
    localStorage.clear();
    vi.clearAllMocks();
    api.getMySettings.mockResolvedValue({});
    api.saveMySettings.mockResolvedValue({});
  });

  it("defaults to mine when nothing is stored", async () => {
    const {useRoutingRuleScope} = await loadComposable();
    expect(useRoutingRuleScope().scope.value).toBe("mine");
  });

  it("falls back to mine for an invalid stored value", async () => {
    localStorage.setItem("knot-routing-rule-scope", "unknown");
    const {useRoutingRuleScope} = await loadComposable();
    expect(useRoutingRuleScope().scope.value).toBe("mine");
  });

  it("persists locally without calling settings API when logged out", async () => {
    const {useRoutingRuleScope} = await loadComposable();
    await useRoutingRuleScope().setScope("all");
    expect(useRoutingRuleScope().scope.value).toBe("all");
    expect(localStorage.getItem("knot-routing-rule-scope")).toBe("all");
    expect(api.saveMySettings).not.toHaveBeenCalled();
  });

  it("saves to user settings when logged in", async () => {
    localStorage.setItem("knot_token", "token");
    const {useRoutingRuleScope} = await loadComposable();
    await useRoutingRuleScope().setScope("all");
    expect(localStorage.getItem("knot-routing-rule-scope")).toBe("all");
    expect(api.saveMySettings).toHaveBeenCalledWith(
      {routing_rule_scope: "all"},
      {silentError: true, skipIdleTouch: true}
    );
  });

  it("applies remote all preference and reports change", async () => {
    localStorage.setItem("knot_token", "token");
    api.getMySettings.mockResolvedValue({routing_rule_scope: "all"});
    const mod = await loadComposable();
    const changed = await mod.loadRoutingRuleScopePreference();
    expect(changed).toBe(true);
    expect(mod.useRoutingRuleScope().scope.value).toBe("all");
    expect(localStorage.getItem("knot-routing-rule-scope")).toBe("all");
  });

  it("reports no change when remote matches local", async () => {
    localStorage.setItem("knot_token", "token");
    localStorage.setItem("knot-routing-rule-scope", "all");
    api.getMySettings.mockResolvedValue({routing_rule_scope: "all"});
    const mod = await loadComposable();
    expect(await mod.loadRoutingRuleScopePreference()).toBe(false);
  });

  it("does not let an in-flight remote load override a newer local choice", async () => {
    localStorage.setItem("knot_token", "token");
    localStorage.setItem("knot-routing-rule-scope", "mine");
    let resolveSettings: (value: unknown) => void = () => undefined;
    api.getMySettings.mockReturnValue(
      new Promise((resolve) => {
        resolveSettings = resolve;
      })
    );
    const mod = await loadComposable();
    const loading = mod.loadRoutingRuleScopePreference();
    await mod.useRoutingRuleScope().setScope("all");
    resolveSettings({routing_rule_scope: "mine"});
    expect(await loading).toBe(false);
    expect(mod.useRoutingRuleScope().scope.value).toBe("all");
    expect(localStorage.getItem("knot-routing-rule-scope")).toBe("all");
  });
});

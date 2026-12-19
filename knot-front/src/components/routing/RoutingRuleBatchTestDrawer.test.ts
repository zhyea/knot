// @vitest-environment jsdom
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {flushPromises, mount, enableAutoUnmount, type VueWrapper} from "@vue/test-utils";
import RoutingRuleBatchTestDrawer from "@/components/routing/RoutingRuleBatchTestDrawer.vue";

/**
 * 多维验证抽屉的接线测试：断言「点了什么 → 界面变成什么」。
 *
 * <p>并发池与归因引擎各有单测（`utils/concurrency.test.ts` / 后端两组 JUnit），
 * 本文件只守一件事：这两块产出有没有真的接到模板上——状态标签、归因区、开始/停止的可用性。
 * 纯逻辑全绿但模板绑错名字，是任何门禁都发现不了的那类问题。</p>
 */

vi.mock("@/api/routing", () => ({
  getRoutingRuleDebugContext: vi.fn(),
  getTestRequestPreset: vi.fn(),
  testRoutingRule: vi.fn(),
  diagnoseRoutingRuleTest: vi.fn()
}));

vi.mock("@/composables/useDebugCapabilities", () => ({
  useDebugCapabilities: () => ({
    loadOptions: vi.fn().mockResolvedValue(undefined),
    canonicalOf: (code: unknown) => String(code || ""),
    gatewayPathOf: () => "/openai/v1/chat/completions",
    hintOf: () => ""
  })
}));

vi.mock("@/composables/useEnumOptions", () => ({
  useEnumOptions: () => ({
    // 文案取后端 label 的行为不在本文件断言范围：这里只要「能显示成中文」即可
    labelOf: (_key: string, code: unknown, fallback?: string) =>
      ({PARAMETER: "参数问题", NON_PARAMETER: "非参数问题", UNDETERMINED: "无法判定"}[String(code)] || fallback || String(code))
  })
}));

import {
  diagnoseRoutingRuleTest,
  getRoutingRuleDebugContext,
  getTestRequestPreset,
  testRoutingRule
} from "@/api/routing";

const contextApi = vi.mocked(getRoutingRuleDebugContext);
const presetApi = vi.mocked(getTestRequestPreset);
const gatewayApi = vi.mocked(testRoutingRule);
const diagnoseApi = vi.mocked(diagnoseRoutingRuleTest);

enableAutoUnmount(afterEach);

const PRESETS = [
  {id: 1, name: "对话基础用例", protocolCode: "CHAT_COMPLETIONS", modelFamily: null},
  {id: 2, name: "温度越界用例", protocolCode: "CHAT_COMPLETIONS", modelFamily: null}
];

function debugContext() {
  return {
    targets: [{
      targetType: "MODEL",
      targetId: 11,
      targetCode: "m1",
      targetName: "模型一",
      primary: true,
      modelFamilies: [],
      protocols: ["CHAT_COMPLETIONS"],
      presets: PRESETS
    }],
    protocols: ["CHAT_COMPLETIONS"],
    presets: PRESETS
  };
}

async function openDrawer(): Promise<VueWrapper> {
  const wrapper = mount(RoutingRuleBatchTestDrawer, {
    props: {modelValue: false, ruleId: 1, ruleName: "规则A", ruleCode: "r1", secretKey: "sk-test"}
  });
  await wrapper.setProps({modelValue: true});
  await flushPromises();
  return wrapper;
}

function buttonByText(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll("button").find((item) => item.text().includes(text));
  if (!found) {
    throw new Error(`找不到按钮：${text}`);
  }
  return found;
}

beforeEach(() => {
  contextApi.mockResolvedValue(debugContext() as never);
  presetApi.mockResolvedValue({requestBody: "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"} as never);
  gatewayApi.mockReset();
  diagnoseApi.mockReset();
});

describe("RoutingRuleBatchTestDrawer 接线", () => {
  it("打开即按 debug-context 渲染用例，未勾选时开始按钮禁用", async () => {
    const wrapper = await openDrawer();

    const text = wrapper.text();
    expect(text).toContain("对话基础用例");
    expect(text).toContain("温度越界用例");
    expect(buttonByText(wrapper, "开始验证").attributes("disabled")).toBeDefined();
  });

  it("勾选并执行后：成功/失败分别落到状态列，失败用例拿到归因", async () => {
    gatewayApi
      .mockResolvedValueOnce({status: 200, data: {}, headers: {}} as never)
      .mockRejectedValueOnce(Object.assign(new Error("temperature 超出范围"), {
        response: {status: 400, data: {error: {message: "temperature must be <= 2"}}}
      }));
    diagnoseApi.mockResolvedValue([{
      presetId: 2,
      cause: "PARAMETER",
      summary: "疑似请求体参数导致失败：temperature",
      suspects: [{path: "temperature", value: "3", reason: "错误信息点名字段「temperature」", source: "ERROR_TEXT"}],
      checks: [{path: "temperature", rule: "可选，提供时须为 0~2 的数值", status: "FAIL", detail: "当前值 3 超出范围"}],
      review: {available: false, reason: "复核未配置：knot.jev.judge-rule-code 缺失"}
    }] as never);

    const wrapper = await openDrawer();
    await buttonByText(wrapper, "全选").trigger("click");
    await buttonByText(wrapper, "开始验证").trigger("click");
    await flushPromises();
    await flushPromises();

    const text = wrapper.text();
    expect(text).toContain("成功");
    expect(text).toContain("失败");
    expect(text).toContain("成功 1");
    expect(text).toContain("失败 1");

    // 只把失败用例送归因，且带上实际发出的请求体
    expect(diagnoseApi).toHaveBeenCalledTimes(1);
    const payload = diagnoseApi.mock.calls[0][1];
    expect(payload).toHaveLength(1);
    expect(payload[0].presetId).toBe(2);
    expect(payload[0].httpStatus).toBe(400);
    expect(payload[0].requestBody).toEqual({messages: [{role: "user", content: "hi"}]});

    // 展开失败行才渲染归因：分类标签、疑似参数、复核降级原因都要落到界面上
    // ⚠ 必须点「失败那一条」的展开图标：第一行是成功用例，展开它只会显示「无需归因」
    const failedRow = wrapper.findAll(".el-table__row").find((row) => row.text().includes("温度越界用例"));
    expect(failedRow).toBeTruthy();
    const expandIcon = failedRow!.find(".el-table__expand-icon");
    expect(expandIcon.exists()).toBe(true);
    await expandIcon.trigger("click");
    await flushPromises();

    const detail = wrapper.text();
    expect(detail).toContain("参数问题");
    expect(detail).toContain("temperature");
    expect(detail).toContain("复核不可用");
  });

  it("预设请求体里的 model 原样发往网关（逻辑模型过滤条件）", async () => {
    presetApi.mockResolvedValue({
      requestBody: "{\"model\":\"gpt-4o\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"
    } as never);
    gatewayApi.mockResolvedValue({status: 200, data: {}, headers: {}} as never);

    const wrapper = await openDrawer();
    await buttonByText(wrapper, "全选").trigger("click");
    await buttonByText(wrapper, "开始验证").trigger("click");
    await flushPromises();
    await flushPromises();

    expect(gatewayApi).toHaveBeenCalledTimes(2);
    expect(gatewayApi.mock.calls[0][1]).toMatchObject({model: "gpt-4o"});
  });

  it("缺少密钥时给出禁用原因，不发任何请求", async () => {
    const wrapper = mount(RoutingRuleBatchTestDrawer, {
      props: {modelValue: false, ruleId: 1, ruleName: "规则A", ruleCode: "r1", secretKey: ""}
    });
    await wrapper.setProps({modelValue: true});
    await flushPromises();

    expect(wrapper.text()).toContain("无法发起验证");
    await buttonByText(wrapper, "全选").trigger("click");
    await buttonByText(wrapper, "开始验证").trigger("click");
    await flushPromises();
    expect(gatewayApi).not.toHaveBeenCalled();
  });
});

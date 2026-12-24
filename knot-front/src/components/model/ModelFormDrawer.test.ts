// @vitest-environment jsdom
import {describe, it, expect, vi, beforeEach, afterEach} from "vitest";
import {mount, flushPromises, type VueWrapper} from "@vue/test-utils";
import {ElDrawer, ElMessage, ElSelect} from "element-plus";
import ModelFormDrawer from "@/components/model/ModelFormDrawer.vue";

/**
 * `ModelFormDrawer` 的存量行为固化（改进清单 §4.7：1113 行 / 57 次提交 / **零测试**，
 * 拆不拆先不论，测试必须先补）。
 *
 * <p>本文件刻意 mock 掉「外部世界」——4 个 api 模块与 `useModelTypes`（协议映射表）——
 * 由测试持有协议列表，这样才能驱动「协议映射表未就绪 / 就绪」两种时序。
 * 子组件（EnumControl / RemoteEntitySelect / ProviderAccountTreeSelect / TrafficPolicySection）
 * 用透传 modelValue 的 stub 替掉，便于读回绑定值；Element Plus 本体用真实组件。</p>
 *
 * <p>断言落点刻意选**业务可见行为**：抽屉标题、错误提示、以及「提交出去的 payload」。
 * 尤其协议归一与请求适配器兜底——它们出错不会报错，只会静默写错库。</p>
 */

const h = vi.hoisted(() => ({
  /** `protocolsOf(modelType)` 的返回值：测试用它模拟「协议映射表就绪 / 未就绪」 */
  protocols: [] as string[],
  loadModelTypes: (() => Promise.resolve()) as () => Promise<unknown>
}));

vi.mock("vue-router", () => ({
  useRouter: () => ({resolve: () => ({href: "/model-management/usage-extractors"})})
}));

vi.mock("@/composables/useModelTypes", async () => {
  const {ref} = await import("vue");
  return {
    useModelTypes: () => ({
      loading: ref(false),
      loadOptions: () => h.loadModelTypes(),
      protocolsOf: () => h.protocols,
      defaultCode: ref("")
    })
  };
});

vi.mock("@/composables/useEnumOptions", () => ({
  useEnumOptions: () => ({labelOf: (_enumName: string, code: unknown) => (code == null ? "-" : String(code))})
}));

vi.mock("@/api/models", () => ({
  checkModelCode: vi.fn(),
  createModel: vi.fn(),
  getModel: vi.fn(),
  listRequestAdapters: vi.fn(),
  listUsageExtractors: vi.fn(),
  updateModel: vi.fn()
}));

vi.mock("@/api/billing", () => ({listBillingRules: vi.fn()}));

// 任务档案候选：选项接口在打开抽屉时会调一次，必须挡住，否则 jsdom 会真发 XHR
vi.mock("@/api/asyncTaskProfiles", () => ({listAsyncTaskProfileOptions: vi.fn()}));

vi.mock("@/api/options", () => ({
  listBillingRuleOptions: vi.fn(),
  listLogicalModelOptions: vi.fn(),
  listProviderAccountOptions: vi.fn()
}));

import {checkModelCode, createModel, getModel, listRequestAdapters, listUsageExtractors, updateModel} from "@/api/models";
import {listBillingRules} from "@/api/billing";
import {listAsyncTaskProfileOptions} from "@/api/asyncTaskProfiles";
import {listBillingRuleOptions, listLogicalModelOptions, listProviderAccountOptions} from "@/api/options";

const MODEL_ID = 7;
const LOGICAL_CODE = "lm-gpt";
const BILLING_CODE = "br-token";

const LOGICAL_OPTION = {
  value: LOGICAL_CODE,
  label: "GPT 统一模型",
  meta: {modelType: "CHAT", modelFamily: "openai", status: 1}
};

const EXTRACTORS = [
  {code: "openai.usage", label: "OpenAI 用量", billingModes: ["TOKEN"], streamSupported: true},
  {code: "video.usage", label: "视频用量", billingModes: ["PER_SECOND"], streamSupported: false}
];

const ADAPTERS = [
  {code: "passthrough", label: "透传"},
  {code: "openai.chat", label: "OpenAI Chat"}
];

/**
 * 任务档案候选：`value` 是档案编码，`meta.protocol` 决定它出现在哪个协议的下拉里。
 * 与真实接口一致——只返回启用档案，流式协议的项由后端标 `disabled`。
 */
const ASYNC_PROFILES = [
  {
    value: "KLING_TASK",
    label: "KLING_TASK",
    disabled: false,
    meta: {
      protocol: "CHAT_COMPLETIONS",
      queryMethod: "GET",
      queryPath: "/v1/videos/{task_id}",
      pollIntervalMs: 5000,
      timeoutMinutes: 30
    }
  },
  {
    value: "RESPONSES_TASK",
    label: "RESPONSES_TASK",
    disabled: true,
    meta: {
      protocol: "RESPONSES",
      queryMethod: "GET",
      queryPath: "/v1/responses/{task_id}",
      pollIntervalMs: 3000,
      timeoutMinutes: 10
    }
  }
];

const EnumControlStub = {
  name: "EnumControl",
  props: ["modelValue", "enumName", "includeCodes"],
  template: "<i class='enum-stub' :data-enum='enumName'>{{ modelValue }}</i>"
};
const RemoteSelectStub = {
  name: "RemoteEntitySelect",
  props: ["modelValue", "loadFunction", "extraParams", "disabled", "placeholder"],
  template: "<i class='remote-stub'/>"
};
const AccountTreeStub = {
  name: "ProviderAccountTreeSelect",
  props: ["modelValue"],
  emits: ["change", "update:modelValue"],
  template: "<i class='account-stub'/>"
};
const TrafficStub = {
  name: "TrafficPolicySection",
  props: ["rateLimit", "mode", "title", "description"],
  template: "<i class='traffic-stub'/>"
};
/** 输入数字替身：不实现 min 钳制，便于验证提交前的负数兜底校验 */
const InputNumberStub = {
  name: "ElInputNumber",
  props: ["modelValue", "min", "max", "step", "disabled", "size", "controlsPosition"],
  emits: ["update:modelValue"],
  template: "<i class='input-number-stub'/>"
};

function editModel(overrides: Record<string, unknown> = {}) {
  return {
    id: MODEL_ID,
    modelCode: "gpt-4o",
    upstreamModel: "gpt-4o",
    basePath: "/ep-1",
    remark: "备注",
    accounts: [
      {accountCode: "acct-1", accountType: "OFFICIAL", providerName: "OpenAI", weight: 100, priority: 100, enabled: true}
    ],
    accountSelectionStrategy: "WEIGHTED",
    logicalModelCode: LOGICAL_CODE,
    billingRuleCode: BILLING_CODE,
    version: "1.0.0",
    enabled: true,
    rateLimitPolicy: {rpm: 0, tpm: 0},
    apiBindings: [
      {
        id: 11,
        protocol: "CHAT_COMPLETIONS",
        asyncProfileCode: null,
        apiPath: "/v1/chat/completions",
        requestAdapter: "OPENAI_CHAT",
        usageExtractor: "openai.usage",
        streamUsageExtractor: "",
        enabled: true,
        remark: ""
      }
    ],
    boundCount: 0,
    ...overrides
  };
}

/**
 * 打开抽屉必须走 setProps：初始化挂在 watch([modelValue, modelId]) 上，没有 immediate。
 * 测试仍以 `model` 夹具描述「要编辑哪条」，由这里翻译成只传 id + 详情桩，模拟真实调用链。
 */
async function openDrawer(
  props: Record<string, unknown> = {},
  detailImpl?: () => Promise<unknown>
): Promise<VueWrapper> {
  const {model, ...rest} = props as {model?: {id?: number | string} | null};
  if (detailImpl) vi.mocked(getModel).mockImplementation(detailImpl as never);
  else vi.mocked(getModel).mockResolvedValue((model ?? null) as never);
  const wrapper = mount(ModelFormDrawer, {
    props: {modelValue: false, modelId: model?.id == null ? null : Number(model.id), ...rest},
    global: {
      stubs: {
        EnumControl: EnumControlStub,
        RemoteEntitySelect: RemoteSelectStub,
        ProviderAccountTreeSelect: AccountTreeStub,
        TrafficPolicySection: TrafficStub,
        ElInputNumber: InputNumberStub
      }
    }
  });
  await wrapper.setProps({modelValue: true});
  await flushPromises();
  return wrapper;
}

/** 协议下拉（排除账户选择策略那个同组件枚举）：只取 ModelApiProtocolEnum 的实例 */
function protocolControls(wrapper: VueWrapper) {
  return wrapper.findAllComponents(EnumControlStub)
    .filter((control) => control.props("enumName") === "ModelApiProtocolEnum");
}

/** 读回每个 API 绑定当前的协议值（按渲染顺序） */
function protocolsOf(wrapper: VueWrapper): string[] {
  return protocolControls(wrapper).map((control) => control.text());
}

const ACCOUNT_NODE = {
  value: "acct-1",
  label: "acct-1（官方直连）",
  meta: {providerCode: "prov-1", providerName: "OpenAI", accountType: "OFFICIAL", baseUrl: "https://api.openai.com/v1"}
};

/** 选账户 → 触发 ModelAccountBindPanel 的 change（多选节点数组） */
async function selectAccounts(wrapper: VueWrapper, nodes: Array<Record<string, unknown>>): Promise<void> {
  const tree = wrapper.findComponent(AccountTreeStub);
  tree.vm.$emit("change", nodes, nodes.map((node) => node.value));
  await flushPromises();
}

function saveButton(wrapper: VueWrapper) {
  const buttons = wrapper.findAll(".el-drawer__footer .el-button");
  const save = buttons.find((b) => b.text().includes("保存"));
  if (!save) {
    throw new Error("找不到保存按钮");
  }
  return save;
}

function warned(): string[] {
  return vi.mocked(ElMessage.warning).mock.calls.map((call) => String(call[0]));
}

describe("ModelFormDrawer 供应商模型表单", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    h.protocols = ["CHAT_COMPLETIONS", "RESPONSES"];
    h.loadModelTypes = vi.fn().mockResolvedValue(undefined);

    vi.mocked(listLogicalModelOptions).mockResolvedValue({list: [LOGICAL_OPTION]} as never);
    vi.mocked(listProviderAccountOptions).mockResolvedValue({
      list: [{value: "acct-1", label: "OpenAI / acct-1", meta: ACCOUNT_NODE.meta}],
      total: 1
    } as never);
    vi.mocked(listBillingRuleOptions).mockResolvedValue({list: [{code: BILLING_CODE, label: "Token 计费"}]} as never);
    vi.mocked(listBillingRules).mockResolvedValue({
      list: [{code: BILLING_CODE, billingMode: "TOKEN", pricingPlan: "FIXED", providerName: "OpenAI"}]
    } as never);
    vi.mocked(listUsageExtractors).mockResolvedValue(EXTRACTORS as never);
    vi.mocked(listRequestAdapters).mockResolvedValue(ADAPTERS as never);
    vi.mocked(listAsyncTaskProfileOptions).mockResolvedValue(ASYNC_PROFILES as never);
    vi.mocked(getModel).mockResolvedValue(null);
    vi.mocked(checkModelCode).mockResolvedValue({available: true} as never);
    vi.mocked(createModel).mockResolvedValue({});
    vi.mocked(updateModel).mockResolvedValue({});

    vi.spyOn(ElMessage, "warning").mockImplementation(() => ({}) as never);
    vi.spyOn(ElMessage, "success").mockImplementation(() => ({}) as never);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  // ==================== 打开与回填 ====================

  it("新建：模型编码失焦不自动填充上游模型，留空必须人工填写", async () => {
    const wrapper = await openDrawer();
    const codeInput = wrapper.find('input[placeholder="请输入供应商模型编码"]');
    await codeInput.setValue("gpt-4o-mini");
    await codeInput.trigger("blur");
    await flushPromises();

    // 上游模型名常与编码不同（日期后缀 / 供应商别名），用编码兜底会把未经确认的值静默存库
    const upstreamInput = wrapper.find('input[placeholder^="向上游请求时使用的 model"]');
    expect((upstreamInput.element as HTMLInputElement).value).toBe("");
    // 失焦仍要走唯一性校验，只是不再顺手改别的字段
    expect(checkModelCode).toHaveBeenCalledWith("gpt-4o-mini", null);

    await saveButton(wrapper).trigger("click");
    await flushPromises();
    expect(warned()).toContain("请填写上游模型");
    expect(createModel).not.toHaveBeenCalled();
  });

  it("新建：标题为新建态，加载五类候选且不拉详情", async () => {
    const wrapper = await openDrawer();

    expect(wrapper.findComponent(ElDrawer).props("title")).toBe("新建供应商模型");
    expect(h.loadModelTypes).toHaveBeenCalledTimes(1);
    expect(listLogicalModelOptions).toHaveBeenCalledTimes(1);
    expect(listUsageExtractors).toHaveBeenCalledTimes(1);
    expect(listRequestAdapters).toHaveBeenCalledTimes(1);
    expect(listAsyncTaskProfileOptions).toHaveBeenCalledTimes(1);
    expect(getModel).not.toHaveBeenCalled();
    // 新建默认版本：v + 年(yyyy)月日时
    expect((wrapper.find('input[placeholder^="如 v"]').element as HTMLInputElement).value).toMatch(/^v\d{10}$/);
  });

  it("编辑：标题为编辑态，按 id 拉详情并按 code 精确回显计费规则", async () => {
    const wrapper = await openDrawer({model: editModel()});

    expect(wrapper.findComponent(ElDrawer).props("title")).toBe("编辑供应商模型");
    expect(getModel).toHaveBeenCalledWith(MODEL_ID);
    // 走 code 精确匹配，不是 keyword 模糊搜索
    expect(listBillingRules).toHaveBeenCalledWith(expect.objectContaining({code: BILLING_CODE, pageSize: 1}));
    expect(wrapper.text()).toContain(BILLING_CODE);
  });

  it("编辑：详情加载失败即关抽屉，不留可编辑的旧行快照", async () => {
    const error = vi.spyOn(ElMessage, "error").mockImplementation(() => ({}) as never);
    const wrapper = await openDrawer({model: editModel()}, () => Promise.reject(new Error("boom")));

    expect(error).toHaveBeenCalledWith("模型详情加载失败");
    expect(wrapper.emitted("update:modelValue")?.at(-1)).toEqual([false]);
    expect(wrapper.emitted("saved")).toBeFalsy();
  });

  it("编辑：已绑计费规则被模糊命中但不含目标码时，表格回落为提示而非误展示", async () => {
    vi.mocked(listBillingRules).mockResolvedValue({
      list: [{code: "br-token-v2", billingMode: "TOKEN"}]
    } as never);

    const wrapper = await openDrawer({model: editModel()});

    expect(wrapper.text()).not.toContain("br-token-v2");
    expect(wrapper.text()).toContain("已绑定的计费规则不存在或已删除，请重新选择");
  });

  it("编码改码锁：编辑且已被引用时只读并给出引用处数", async () => {
    const locked = await openDrawer({model: editModel({boundCount: 3})});
    const lockedInput = locked.find('input[placeholder="请输入供应商模型编码"]');
    expect((lockedInput.element as HTMLInputElement).readOnly).toBe(true);
    expect(locked.text()).toContain("已被 3 处引用");

    const free = await openDrawer({model: editModel({boundCount: 0})});
    const freeInput = free.find('input[placeholder="请输入供应商模型编码"]');
    expect((freeInput.element as HTMLInputElement).readOnly).toBe(false);
    expect(free.text()).not.toContain("已被 3 处引用");
  });

  // ==================== 协议归一（两处静默风险） ====================

  it("协议映射表未就绪时不得改写已保存协议", async () => {
    // 映射表为空 = /api/models/types 还没回来；此时清空或改写成默认协议都会静默丢用户配置
    h.protocols = [];

    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [
          {id: 11, protocol: "RESPONSES", usageExtractor: "openai.usage", enabled: true},
          {id: 12, protocol: "MESSAGES", usageExtractor: "openai.usage", enabled: true}
        ]
      })
    });

    expect(protocolsOf(wrapper)).toEqual(["RESPONSES", "MESSAGES"]);
  });

  it("协议映射就绪后：不被当前模型类型允许的协议被收敛，重复协议顺延到下一个可用", async () => {
    h.protocols = ["CHAT_COMPLETIONS", "RESPONSES"];

    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [
          // EMBEDDINGS 不在允许列表 → 收敛成首个可用
          {id: 11, protocol: "EMBEDDINGS", usageExtractor: "openai.usage", enabled: true},
          // 与上一行撞车 → 顺延到下一个未被占用的
          {id: 12, protocol: "CHAT_COMPLETIONS", usageExtractor: "openai.usage", enabled: true}
        ]
      })
    });

    expect(protocolsOf(wrapper)).toEqual(["CHAT_COMPLETIONS", "RESPONSES"]);
  });

  // ==================== 提交校验（四条拒绝 + 缺值） ====================

  it("必填缺失时拦在提交前，不发请求", async () => {
    const wrapper = await openDrawer({
      model: editModel({upstreamModel: "", billingRuleCode: null})
    });

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("请填写上游模型");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("统一模型已停用（status=0）时拒绝提交——0 是合法值，不能用 truthy 判断", async () => {
    vi.mocked(listLogicalModelOptions).mockResolvedValue({
      list: [{...LOGICAL_OPTION, meta: {...LOGICAL_OPTION.meta, status: 0}}]
    } as never);

    const wrapper = await openDrawer({model: editModel()});
    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("只能绑定已启用的统一模型");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("接口协议与模型类型不匹配时拒绝提交", async () => {
    h.protocols = ["CHAT_COMPLETIONS"];
    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [{id: 11, protocol: "RESPONSES", usageExtractor: "openai.usage", enabled: true}]
      })
    });
    // 打开时已被收敛成合法协议，这里手工改回非法值模拟「映射表就绪前先选了别的」
    const enumControl = protocolControls(wrapper)[0];
    await enumControl.vm.$emit("update:modelValue", "EMBEDDINGS");
    await flushPromises();

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("接口协议与模型类型不匹配：EMBEDDINGS");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("接口协议重复时拒绝提交", async () => {
    h.protocols = ["CHAT_COMPLETIONS", "RESPONSES"];
    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [
          {id: 11, protocol: "CHAT_COMPLETIONS", usageExtractor: "openai.usage", enabled: true},
          {id: 12, protocol: "RESPONSES", usageExtractor: "openai.usage", enabled: true}
        ]
      })
    });
    // 把第二条改成与第一条相同
    const second = protocolControls(wrapper)[1];
    await second.vm.$emit("update:modelValue", "CHAT_COMPLETIONS");
    await flushPromises();

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("接口协议不能重复");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("Usage 解析器为空时拒绝提交", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [{id: 11, protocol: "CHAT_COMPLETIONS", usageExtractor: "", enabled: true}]
      })
    });

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("Usage 解析器必填：CHAT_COMPLETIONS");
    expect(updateModel).not.toHaveBeenCalled();
  });

  // ==================== 提交 payload ====================

  it("编辑提交：空值归一成 null、字段 trim、适配器补下拉首项", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        basePath: "  /ep-1  ",
        remark: "   ",
        apiBindings: [
          {
            id: 11,
            protocol: "CHAT_COMPLETIONS",
            apiPath: "  ",
            requestAdapter: "",
            usageExtractor: "openai.usage",
            streamUsageExtractor: "  ",
            enabled: true,
            remark: "  "
          }
        ]
      })
    });

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(updateModel).toHaveBeenCalledTimes(1);
    const [id, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(id).toBe(MODEL_ID);
    expect(payload).toMatchObject({
      modelCode: "gpt-4o",
      upstreamModel: "gpt-4o",
      basePath: "/ep-1",
      remark: null,
      enabled: true,
      rateLimitPolicy: null
    });
    expect(payload.apiBindings).toEqual([
      {
        id: 11,
        protocol: "CHAT_COMPLETIONS",
        asyncProfileCode: null,
        apiPath: null,
        requestAdapter: "PASSTHROUGH",
        usageExtractor: "openai.usage",
        streamUsageExtractor: null,
        enabled: true,
        remark: null
      }
    ]);
  });

  it("适配器候选未加载时不写死默认值——留空交给后端兜底", async () => {
    vi.mocked(listRequestAdapters).mockResolvedValue([] as never);

    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [{id: 11, protocol: "CHAT_COMPLETIONS", requestAdapter: "", usageExtractor: "openai.usage", enabled: true}]
      })
    });

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.apiBindings[0].requestAdapter).toBeNull();
  });

  it("新建提交走 createModel，并带上新建态默认值", async () => {
    const wrapper = await openDrawer();
    await wrapper.find('input[placeholder="请输入供应商模型编码"]').setValue("gpt-4o-mini");
    await wrapper.find('input[placeholder^="向上游请求时使用的 model"]').setValue("gpt-4o-mini");
    // 上游模型必须人工填写；编码失焦只触发唯一性校验，不再兜底填充
    await wrapper.find('input[placeholder="请输入供应商模型编码"]').trigger("blur");
    await flushPromises();

    // 统一模型 / 账户 → 触发联动清空计费规则，故计费规则最后再推
    const remoteSelects = wrapper.findAllComponents(RemoteSelectStub);
    await remoteSelects[0].vm.$emit("update:modelValue", LOGICAL_CODE);
    await selectAccounts(wrapper, [ACCOUNT_NODE]);
    await remoteSelects[remoteSelects.length - 1].vm.$emit("update:modelValue", BILLING_CODE);
    await flushPromises();

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(checkModelCode).toHaveBeenCalledWith("gpt-4o-mini", null);
    expect(createModel).toHaveBeenCalledTimes(1);
    const payload = vi.mocked(createModel).mock.calls[0][0];
    expect(payload).toMatchObject({
      modelCode: "gpt-4o-mini",
      upstreamModel: "gpt-4o-mini",
      enabled: false,
      accounts: [{accountCode: "acct-1", weight: 100, priority: 100, enabled: true}],
      accountSelectionStrategy: "WEIGHTED"
    });
    expect(payload.providerAccountCode).toBeUndefined();
    expect(updateModel).not.toHaveBeenCalled();
  });

  // ==================== 账户绑定（号池） ====================

  it("编辑：按详情回填多个账户与策略，提交 accounts 且不再带 providerAccountCode", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        accounts: [
          {accountCode: "acct-1", accountType: "OFFICIAL", providerName: "OpenAI", weight: 70, priority: 10, enabled: true},
          {accountCode: "acct-2", accountType: "POOL", providerName: "OpenAI", weight: 30, priority: 20, enabled: false}
        ],
        accountSelectionStrategy: "PRIORITY"
      })
    });

    const panelText = wrapper.find(".account-bind-panel").text();
    expect(panelText).toContain("acct-1");
    expect(panelText).toContain("acct-2");

    const strategy = wrapper.findAllComponents(EnumControlStub)
      .find((control) => control.props("enumName") === "ModelPoolSelectionStrategyEnum");
    expect(strategy?.props("modelValue")).toBe("PRIORITY");
    expect(strategy?.props("includeCodes")).toEqual(["WEIGHTED", "PRIORITY", "RANDOM"]);

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.accounts).toEqual([
      {accountCode: "acct-1", weight: 70, priority: 10, enabled: true},
      {accountCode: "acct-2", weight: 30, priority: 20, enabled: false}
    ]);
    expect(payload.accountSelectionStrategy).toBe("PRIORITY");
    expect(payload.providerAccountCode).toBeUndefined();
  });

  it("未绑定账户时拒绝提交", async () => {
    const wrapper = await openDrawer({model: editModel({accounts: []})});

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("请至少绑定一个供应商账户");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("启用模型至少需要一个启用的账户绑定", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        enabled: true,
        accounts: [{accountCode: "acct-1", weight: 100, priority: 100, enabled: false}]
      })
    });

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("启用模型至少需要一个启用的账户绑定");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("账户权重为负时拒绝提交", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        accounts: [{accountCode: "acct-1", weight: 100, priority: 100, enabled: true}]
      })
    });
    // el-input-number 的 min=0 阻止界面输入负数；这里直接改表单态验证兜底校验
    const vm = wrapper.vm as unknown as { form: { accounts: Array<{weight: number}> } };
    vm.form.accounts[0].weight = -1;
    await flushPromises();

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("权重不能为负数");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("保存成功后关闭抽屉并抛出 saved", async () => {
    const wrapper = await openDrawer({model: editModel()});
    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(wrapper.emitted("update:modelValue")?.at(-1)).toEqual([false]);
    expect(wrapper.emitted("saved")).toBeTruthy();
  });

  it("后端因编码冲突报错时回填到编码字段，而不是只弹一句提示", async () => {
    vi.mocked(updateModel).mockRejectedValue(new Error("模型编码“gpt-4o”已存在，请更换后重试"));

    const wrapper = await openDrawer({model: editModel()});
    await saveButton(wrapper).trigger("click");
    await flushPromises();
    // el-form-item 的 error 文案走 refDebounced(validateState, 100)，需等防抖窗口过去才落 DOM
    await new Promise((resolve) => setTimeout(resolve, 150));
    await flushPromises();

    expect(wrapper.text()).toContain("模型编码“gpt-4o”已存在，请更换后重试");
    expect(wrapper.emitted("saved")).toBeFalsy();
  });

  // ==================== 联动 ====================

  it("切换供应商账户或统一模型时清空已绑计费规则（模型族会变）", async () => {
    const wrapper = await openDrawer({model: editModel()});
    expect(wrapper.text()).toContain(BILLING_CODE);

    const selects = wrapper.findAllComponents(RemoteSelectStub);
    // [0] = 统一模型，[1] = 计费规则
    await selects[0].vm.$emit("update:modelValue", "lm-claude");
    await flushPromises();

    expect(wrapper.text()).toContain("尚未绑定计费规则，请从上方下拉选择");
  });

  it("计费规则候选按统一模型派生的模型族过滤", async () => {
    const wrapper = await openDrawer({model: editModel()});
    const billingSelect = wrapper.findAllComponents(RemoteSelectStub)[1];

    expect(billingSelect.props("extraParams")).toEqual({modelFamilyCode: "openai"});
    expect(billingSelect.props("disabled")).toBe(false);
  });

  // ==================== 任务档案（异步档案绑定） ====================

  it("任务档案原样回填并随绑定一起提交（空值归一成 null）", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [
          {
            id: 11,
            protocol: "CHAT_COMPLETIONS",
            asyncProfileCode: "KLING_TASK",
            requestAdapter: "OPENAI_CHAT",
            usageExtractor: "openai.usage",
            enabled: true
          }
        ]
      })
    });

    // 只读口径提示：不点开档案页也能确认「怎么轮询」
    expect(wrapper.text()).toContain("/v1/videos/{task_id}");
    expect(wrapper.text()).toContain("轮询间隔 5 秒");

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.apiBindings[0].asyncProfileCode).toBe("KLING_TASK");
  });

  it("切换接口协议时清空不匹配的任务档案并提示，档案留空时拦在提交前", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [
          {
            id: 11,
            protocol: "CHAT_COMPLETIONS",
            asyncProfileCode: "KLING_TASK",
            requestAdapter: "OPENAI_CHAT",
            usageExtractor: "openai.usage",
            enabled: true
          }
        ]
      })
    });

    // KLING_TASK 属于 CHAT_COMPLETIONS；切到 RESPONSES 后它不再适用
    await protocolControls(wrapper)[0].vm.$emit("update:modelValue", "RESPONSES");
    await flushPromises();

    expect(warned().some((text) => text.includes("KLING_TASK"))).toBe(true);
    expect(wrapper.text()).not.toContain("/v1/videos/{task_id}");
    // 调用方式仍停在异步：档案下拉留着等人重选，不悄悄弹回同步
    expect(wrapper.text()).toContain("任务档案");

    // 档案空着保存 = 想把异步配置静默降级成同步，必须拦下
    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("请选择任务档案：RESPONSES");
    expect(updateModel).not.toHaveBeenCalled();

    // 明确改回同步后才允许落地，且提交的档案为 null
    await wrapper.findAll(".el-radio-button__original-radio")[0].setValue(true);
    await flushPromises();
    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.apiBindings[0].asyncProfileCode).toBeNull();
  });

  it("已绑定档案被停用/删除时拦在提交前，并指出是哪一条", async () => {
    vi.mocked(listAsyncTaskProfileOptions).mockResolvedValue([] as never);

    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [
          {
            id: 11,
            protocol: "CHAT_COMPLETIONS",
            asyncProfileCode: "GONE_TASK",
            requestAdapter: "OPENAI_CHAT",
            usageExtractor: "openai.usage",
            enabled: true
          }
        ]
      })
    });

    // 候选为空时不做归一剔除（无从判断），只提示；清空与否由人决定
    expect(wrapper.text()).toContain("已停用或不存在");

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("任务档案已停用或不存在：GONE_TASK（CHAT_COMPLETIONS）");
    expect(updateModel).not.toHaveBeenCalled();
  });

  // ==================== 调用方式（同步 / 异步 开关） ====================

  it("默认同步：卡片不渲染任务档案，提交 asyncProfileCode 为 null", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [{id: 11, protocol: "CHAT_COMPLETIONS", usageExtractor: "openai.usage", enabled: true}]
      })
    });

    expect(wrapper.text()).not.toContain("任务档案");
    // 同步是默认态，开关明确落在「同步」上
    const radios = wrapper.findAll(".el-radio-button__original-radio");
    expect((radios[0].element as HTMLInputElement).checked).toBe(true);
    expect((radios[1].element as HTMLInputElement).checked).toBe(false);

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.apiBindings[0].asyncProfileCode).toBeNull();
  });

  it("切到异步才展示任务档案，选中后随绑定一起提交", async () => {
    const wrapper = await openDrawer({model: editModel()});
    expect(wrapper.text()).not.toContain("任务档案");

    await wrapper.findAll(".el-radio-button__original-radio")[1].setValue(true);
    await flushPromises();

    expect(wrapper.text()).toContain("任务档案");
    const archiveSelect = wrapper.findAllComponents(ElSelect)
      .find((item) => item.props("placeholder") === "请选择任务档案");
    expect(archiveSelect).toBeTruthy();

    await archiveSelect!.vm.$emit("update:modelValue", "KLING_TASK");
    await flushPromises();
    // 选中即接上只读口径提示
    expect(wrapper.text()).toContain("/v1/videos/{task_id}");

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.apiBindings[0].asyncProfileCode).toBe("KLING_TASK");
  });

  it("切回同步会清掉已选档案，不把异步配置带进同步提交", async () => {
    const wrapper = await openDrawer({
      model: editModel({
        apiBindings: [
          {
            id: 11,
            protocol: "CHAT_COMPLETIONS",
            asyncProfileCode: "KLING_TASK",
            requestAdapter: "OPENAI_CHAT",
            usageExtractor: "openai.usage",
            enabled: true
          }
        ]
      })
    });
    expect(wrapper.text()).toContain("任务档案");

    await wrapper.findAll(".el-radio-button__original-radio")[0].setValue(true);
    await flushPromises();

    expect(wrapper.text()).not.toContain("任务档案");
    expect(wrapper.text()).not.toContain("/v1/videos/{task_id}");

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.apiBindings[0].asyncProfileCode).toBeNull();
  });

  it("选了异步却没选档案时拦在提交前，不静默存成同步", async () => {
    const wrapper = await openDrawer({model: editModel()});

    await wrapper.findAll(".el-radio-button__original-radio")[1].setValue(true);
    await flushPromises();

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    expect(warned()).toContain("请选择任务档案：CHAT_COMPLETIONS");
    expect(updateModel).not.toHaveBeenCalled();
  });

  it("协议卡片的启用开关在标题栏，关掉后随绑定提交 enabled=false", async () => {
    const wrapper = await openDrawer({model: editModel()});

    const headSwitch = wrapper.find(".api-binding-card__head .el-switch");
    expect(headSwitch.exists()).toBe(true);
    // 正文不再保留第二个启用开关
    expect(wrapper.findAll(".api-binding-card__row .el-switch")).toHaveLength(0);

    await headSwitch.trigger("click");
    await flushPromises();

    await saveButton(wrapper).trigger("click");
    await flushPromises();

    const [, payload] = vi.mocked(updateModel).mock.calls[0];
    expect(payload.apiBindings[0].enabled).toBe(false);
  });
});

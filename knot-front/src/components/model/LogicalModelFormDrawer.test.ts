// @vitest-environment jsdom
import {describe, it, expect, vi, beforeEach} from "vitest";
import {mount, flushPromises, type VueWrapper} from "@vue/test-utils";
import {ElMessage} from "element-plus";
import LogicalModelFormDrawer from "@/components/model/LogicalModelFormDrawer.vue";

const RemoteSelectStub = {
  name: "RemoteEntitySelect",
  props: ["modelValue", "loadFunction", "extraParams", "disabled", "placeholder", "multiple"],
  template: "<i class='remote-stub'/>"
};
const PlainStub = {template: "<i/>"};

vi.mock("@/api/logicalModels", () => ({
  checkLogicalModelCode: vi.fn(),
  createLogicalModel: vi.fn(),
  getLogicalModel: vi.fn(),
  updateLogicalModel: vi.fn()
}));

vi.mock("@/api/options", () => ({
  listLogicalModelOptions: vi.fn()
}));

import {checkLogicalModelCode, createLogicalModel, getLogicalModel, updateLogicalModel} from "@/api/logicalModels";
import {listLogicalModelOptions} from "@/api/options";

const MODEL_ID = 7;

function detail(overrides: Record<string, unknown> = {}) {
  return {
    id: MODEL_ID,
    modelCode: "gpt-5.2",
    modelName: "GPT 5.2",
    modelType: "CHAT",
    modelFamily: "gpt",
    description: "",
    tags: [],
    useCases: [],
    contextWindow: null,
    maxOutputTokens: null,
    inputModalities: ["text"],
    outputModalities: ["text"],
    languages: ["zh-CN"],
    visibility: "PUBLIC",
    publishStatus: 2,
    enabled: true,
    sortOrder: 0,
    featured: false,
    remark: "",
    boundCount: 1,
    compatibleLogicalModelCodes: ["gpt-6-luna"],
    ...overrides
  };
}

async function openDrawer(props: Record<string, unknown> = {}): Promise<VueWrapper> {
  const wrapper = mount(LogicalModelFormDrawer, {
    props: {modelValue: false, modelId: null, ...props},
    global: {
      stubs: {
        EnumControl: PlainStub,
        EnumSelect: PlainStub,
        RemoteEntitySelect: RemoteSelectStub
      }
    }
  });
  await wrapper.setProps({modelValue: true});
  await flushPromises();
  return wrapper;
}

function remote(wrapper: VueWrapper) {
  return wrapper.findComponent(RemoteSelectStub);
}

function saveButton(wrapper: VueWrapper) {
  const buttons = wrapper.findAll(".el-drawer__footer .el-button");
  const save = buttons[buttons.length - 1];
  if (!save) throw new Error("save button not found");
  return save;
}

describe("LogicalModelFormDrawer compatible models", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(checkLogicalModelCode).mockResolvedValue({available: true} as never);
    vi.mocked(createLogicalModel).mockResolvedValue({} as never);
    vi.mocked(updateLogicalModel).mockResolvedValue({} as never);
    vi.mocked(getLogicalModel).mockResolvedValue(detail() as never);
    vi.mocked(listLogicalModelOptions).mockResolvedValue({
      list: [],
      total: 0,
      pageNum: 1,
      pageSize: 20,
      missingValues: []
    } as never);
    vi.spyOn(ElMessage, "warning").mockImplementation(() => ({}) as never);
    vi.spyOn(ElMessage, "success").mockImplementation(() => ({}) as never);
  });

  it("defaults compatible models to an empty array on create", async () => {
    const wrapper = await openDrawer();
    expect(remote(wrapper).props("modelValue")).toEqual([]);
  });

  it("fills compatible models from detail on edit", async () => {
    const wrapper = await openDrawer({modelId: MODEL_ID});
    expect(getLogicalModel).toHaveBeenCalledWith(MODEL_ID);
    expect(remote(wrapper).props("modelValue")).toEqual(["gpt-6-luna"]);
  });

  it("submits selected compatible models", async () => {
    const wrapper = await openDrawer();
    await wrapper.find('input[placeholder*="knot-chat-premium"]').setValue("gpt-5.2");
    await wrapper.find('input[placeholder*="Knot Chat Premium"]').setValue("GPT 5.2");
    await remote(wrapper).vm.$emit("update:modelValue", ["gpt-6-luna"]);
    await flushPromises();
    await saveButton(wrapper).trigger("click");
    await flushPromises();
    expect(createLogicalModel).toHaveBeenCalledTimes(1);
    expect(vi.mocked(createLogicalModel).mock.calls[0][0]).toMatchObject({
      compatibleLogicalModelCodes: ["gpt-6-luna"]
    });
  });

  it("submits empty array when compatible models are cleared", async () => {
    const wrapper = await openDrawer();
    await wrapper.find('input[placeholder*="knot-chat-premium"]').setValue("gpt-5.2");
    await wrapper.find('input[placeholder*="Knot Chat Premium"]').setValue("GPT 5.2");
    await saveButton(wrapper).trigger("click");
    await flushPromises();
    expect(vi.mocked(createLogicalModel).mock.calls[0][0]).toMatchObject({
      compatibleLogicalModelCodes: []
    });
  });

  it("loads options excluding self and disabling disabled targets", async () => {
    const wrapper = await openDrawer({modelId: MODEL_ID});
    const loadFunction = remote(wrapper).props("loadFunction") as (
      params: Record<string, unknown>
    ) => Promise<{list: Array<{value: string; disabled?: boolean}>}>;
    vi.mocked(listLogicalModelOptions).mockResolvedValue({
      list: [
        {value: "gpt-5.2", label: "GPT 5.2", meta: {status: 1}},
        {value: "gpt-6-luna", label: "GPT 6 Luna", meta: {status: 1}},
        {value: "gpt-old", label: "Old", meta: {status: 0}}
      ],
      total: 3,
      pageNum: 1,
      pageSize: 20,
      missingValues: []
    } as never);

    const page = await loadFunction({});
    expect(page.list.map((item) => item.value)).toEqual(["gpt-6-luna", "gpt-old"]);
    expect(page.list[0].disabled).toBe(false);
    expect(page.list[1].disabled).toBe(true);
  });
});

package org.chobit.knot.svc.service;

import java.util.List;
import java.util.Map;
import org.chobit.knot.common.constants.enums.EnumOptionItem;
import org.chobit.knot.common.constants.enums.ModelTypeEnum;
import org.chobit.knot.svc.service.support.EnumOptionRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;



class EnumOptionRegistryTest {

    private final EnumOptionRegistry registry = new EnumOptionRegistry();

    // ---------- 取值辅助：数组结构下按 code 精确取 label ----------

    private String labelOf(List<EnumOptionItem> options, Object code) {
        return options.stream()
                .filter(item -> code.equals(item.code()))
                .map(EnumOptionItem::label)
                .findFirst()
                .orElse(null);
    }

    private List<EnumOptionItem> optionsOf(String key) {
        List<EnumOptionItem> options = registry.enumMap().get(key);
        assertNotNull(options, "missing enum: " + key);
        return options;
    }

    private void assertLabel(String key, Object code, String expected) {
        assertEquals(expected, labelOf(optionsOf(key), code),
                "label mismatch for " + key + "." + code);
    }

    @Test
    void exposesOnlyMigratedEnums() {
        Map<String, List<EnumOptionItem>> map = registry.enumMap();

        assertEquals(27, map.size());
        assertTrue(map.containsKey("ModelTypeEnum"));
        assertTrue(map.containsKey("ModelApiProtocolEnum"));
        assertTrue(map.containsKey("BillingModeEnum"));
        assertTrue(map.containsKey("PricingPlanEnum"));
        // EntityStatusEnum 已被 EnabledStatusEnum 取代（五态混用 -> 二态 1/0 + is_deleted）
        assertFalse(map.containsKey("EntityStatusEnum"), "EntityStatusEnum must not be registered");
        assertTrue(map.containsKey("EnabledStatusEnum"));
        assertTrue(map.containsKey("RouteTargetTypeEnum"));
        assertTrue(map.containsKey("BillingUnitEnum"));
        assertTrue(map.containsKey("CurrencyCodeEnum"));
        assertTrue(map.containsKey("QuotaWindowEnum"));
        assertTrue(map.containsKey("ModelPoolSelectionStrategyEnum"));
        assertTrue(map.containsKey("PluginExtensionPoint"));
        assertTrue(map.containsKey("PluginStageCode"));
        assertTrue(map.containsKey("PluginTypeEnum"));
        assertTrue(map.containsKey("OperationLogStatusEnum"));
        assertTrue(map.containsKey("ScheduledTaskRunStatusEnum"));
        assertTrue(map.containsKey("AsyncTaskStatusEnum"));
        assertTrue(map.containsKey("AsyncTaskDeliveryStatusEnum"));
        assertTrue(map.containsKey("RoutingTestStatusEnum"));
        assertTrue(map.containsKey("LogicalModelVisibilityEnum"));
        assertTrue(map.containsKey("LogicalModelPublishStatusEnum"));
        // 本次收口：以下三个枚举此前由前端自建第二份词表，现已改为单一来源下发
        assertTrue(map.containsKey("ModerationSeverityEnum"));
        assertTrue(map.containsKey("PricingPhase"));
        assertTrue(map.containsKey("BillingCheckCode"));
        // 多维验证的失败归因三态：界面按 code 着色，label 只能有这一份来源
        assertTrue(map.containsKey("RoutingDiagnosisCauseEnum"));
        assertTrue(map.containsKey("ProviderAccountTypeEnum"));
        assertLabel("ProviderAccountTypeEnum", "POOL", "号池");
        assertLabel("ProviderAccountTypeEnum", "OFFICIAL_TRANSFER", "官转");
    }

    @Test
    void asyncTaskStatusExposesNumericLabels() {
        // 管理端「异步任务」列表按 code 渲染文案。⚠ 0（待处理）必须能取到 label——
        // 前端若写 if (status) 判断，状态 0 会被当假值整行不渲染，这是本库的头号风险
        assertEquals(6, optionsOf("AsyncTaskStatusEnum").size());
        assertLabel("AsyncTaskStatusEnum", 0, "待处理");
        assertLabel("AsyncTaskStatusEnum", 1, "轮询中");
        assertLabel("AsyncTaskStatusEnum", 2, "成功");
        assertLabel("AsyncTaskStatusEnum", 5, "已取消");
    }

    @Test
    void asyncTaskDeliveryStatusExposesNumericLabels() {
        // 详情抽屉的「回调交付」段单独渲染这个维度。⭐ 同样必须能取到 0（无需回调）的 label：
        // 它是合法值，前端写 if (code) 会把「无需回调」整段吞掉
        assertEquals(4, optionsOf("AsyncTaskDeliveryStatusEnum").size());
        assertLabel("AsyncTaskDeliveryStatusEnum", 0, "无需回调");
        assertLabel("AsyncTaskDeliveryStatusEnum", 1, "待回调");
        assertLabel("AsyncTaskDeliveryStatusEnum", 2, "回调成功");
        assertLabel("AsyncTaskDeliveryStatusEnum", 3, "回调失败");
    }

    @Test
    void billingEnumsExposeLabels() {
        assertEquals(8, optionsOf("BillingModeEnum").size());
        assertLabel("BillingModeEnum", "TOKEN", "Token");
        assertLabel("BillingModeEnum", "FREE", "免费");

        assertEquals(5, optionsOf("PricingPlanEnum").size());
        assertLabel("PricingPlanEnum", "FIXED", "固定价");
        assertLabel("PricingPlanEnum", "TIERED", "阶梯价");
        assertLabel("PricingPlanEnum", "PEAK_OFF_PEAK", "高低峰价");
        assertLabel("PricingPlanEnum", "VENDOR_MINIMAX", "厂商定制(MiniMax)");
        assertLabel("PricingPlanEnum", "DIMENSION_TIERED", "维度分档价");

        assertEquals(2, optionsOf("RouteTargetTypeEnum").size());
        assertLabel("RouteTargetTypeEnum", "MODEL", "模型");
        assertLabel("RouteTargetTypeEnum", "MODEL_POOL", "模型池");

        assertEquals(7, optionsOf("BillingUnitEnum").size());
        assertLabel("BillingUnitEnum", "CUSTOM", "自定义");
        // PER_MINUTE 已于 2026-10-17 退役：60 是唯一非 10 的幂基数，会逼出不终止除法；
        // audio/video 统一按秒计费，前端不应再见到该选项
        assertNull(labelOf(optionsOf("BillingUnitEnum"), "PER_MINUTE"));

        assertEquals(2, optionsOf("CurrencyCodeEnum").size());
        assertLabel("CurrencyCodeEnum", "CNY", "CNY");

        assertEquals(5, optionsOf("QuotaWindowEnum").size());
        assertLabel("QuotaWindowEnum", "MONTH", "每月");
        assertLabel("QuotaWindowEnum", "MINUTE", "每分钟");

        assertEquals(4, optionsOf("ModelPoolSelectionStrategyEnum").size());
        assertLabel("ModelPoolSelectionStrategyEnum", "RANDOM", "随机");
        assertLabel("ModelPoolSelectionStrategyEnum", "LEAST_LOAD", "最少负载");

        assertEquals(3, optionsOf("LogicalModelVisibilityEnum").size());
        assertLabel("LogicalModelVisibilityEnum", "PUBLIC", "公开");

        assertEquals(3, optionsOf("LogicalModelPublishStatusEnum").size());
        assertLabel("LogicalModelPublishStatusEnum", 3, "已下架");
        // 发布状态已数字化（NumericEnumOption），字符串 code 不应命中
        assertNull(labelOf(optionsOf("LogicalModelPublishStatusEnum"), "ARCHIVED"));

        assertEquals(2, optionsOf("OperationLogStatusEnum").size());
        assertLabel("OperationLogStatusEnum", 2, "失败");

        assertEquals(3, optionsOf("ScheduledTaskRunStatusEnum").size());
        assertLabel("ScheduledTaskRunStatusEnum", 1, "运行中");

        assertEquals(2, optionsOf("PluginExtensionPoint").size());
        assertLabel("PluginExtensionPoint", "GATEWAY_EXCHANGE", "网关请求处理链路");

        assertEquals(1, optionsOf("PluginTypeEnum").size());
        assertLabel("PluginTypeEnum", "SYNC", "同步插件");
    }

    @Test
    void newlyRegisteredEnumsExposeLabels() {
        // 这三个枚举此前由前端自建第二份词表，现已收口为单一来源（/api/enum-options）
        assertEquals(3, optionsOf("ModerationSeverityEnum").size());
        assertLabel("ModerationSeverityEnum", 1, "低");
        assertLabel("ModerationSeverityEnum", 2, "中");
        assertLabel("ModerationSeverityEnum", 3, "高");
        // 严重度最小码是 1：数字 0 不应命中
        assertNull(labelOf(optionsOf("ModerationSeverityEnum"), 0));

        assertEquals(2, optionsOf("PricingPhase").size());
        assertLabel("PricingPhase", "PEAK", "高峰");
        assertLabel("PricingPhase", "OFF_PEAK", "低峰");

        assertEquals(8, optionsOf("BillingCheckCode").size());
        assertLabel("BillingCheckCode", "USAGE_NOT_EMPTY", "用量非空");
        assertLabel("BillingCheckCode", "TOTAL_TOKENS_CONSISTENT", "总量一致");
        assertLabel("BillingCheckCode", "COST_FORMULA_MATCH", "金额公式");
        assertLabel("BillingCheckCode", "GATEWAY_RECOMPUTE_MATCH", "被告=重算");
        assertLabel("BillingCheckCode", "RULE_MODE_MATCH", "模式匹配");
        assertLabel("BillingCheckCode", "RULE_SOURCE_EXPECTED", "规则来源");
        assertLabel("BillingCheckCode", "UPSTREAM_COST_DEVIATION", "上游偏离");
        assertLabel("BillingCheckCode", "ASYNC_SETTLEMENT_CONSISTENCY", "异步结算一致");

        assertEquals(3, optionsOf("RoutingDiagnosisCauseEnum").size());
        assertLabel("RoutingDiagnosisCauseEnum", "PARAMETER", "参数问题");
        assertLabel("RoutingDiagnosisCauseEnum", "NON_PARAMETER", "非参数问题");
        assertLabel("RoutingDiagnosisCauseEnum", "UNDETERMINED", "无法判定");
    }

    @Test
    void enabledStatusExposesNumericCodesNotDeleted() {
        List<EnumOptionItem> options = optionsOf("EnabledStatusEnum");

        assertEquals(2, options.size());
        // 数字 code 必须保持 Integer 运行时类型，否则 Jackson 会序列化成字符串
        assertInstanceOf(Integer.class, options.get(0).code());
        assertLabel("EnabledStatusEnum", 1, "启用");
        assertLabel("EnabledStatusEnum", 0, "禁用");
        // 数字 0 不能被误判成「未设置」：它必须能命中 DISABLED
        assertEquals("禁用", labelOf(options, 0));
        // 字符串 "0" 不应命中数字 0（严格类型比较）
        assertNull(labelOf(options, "0"));
        // 删除语义不得再出现在状态选项里
        assertNull(labelOf(options, "DELETED"));
    }

    @Test
    void everyOptionHasCodeAndLabel() {
        registry.enumMap().forEach((key, options) -> {
            assertFalse(options.isEmpty(), "empty options: " + key);
            options.forEach(item -> {
                assertNotNull(item.code(), "null code in " + key);
                assertFalse(item.label().isBlank(), "blank label for " + key + "." + item.code());
            });
        });
    }

    @Test
    void modelTypeEnumMatchesFourteenModelTypes() {
        List<EnumOptionItem> options = optionsOf("ModelTypeEnum");

        assertEquals(14, options.size());
        assertLabel("ModelTypeEnum", "CHAT", "对话");
        assertLabel("ModelTypeEnum", "DECISION", "决策");
        assertLabel("ModelTypeEnum", "UTILITY", "工具辅助");
    }

    @Test
    void returnedCollectionsAreImmutable() {
        Map<String, List<EnumOptionItem>> map = registry.enumMap();

        assertThrows(UnsupportedOperationException.class, () -> map.remove("ModelTypeEnum"));
        assertThrows(UnsupportedOperationException.class, () -> map.get("ModelTypeEnum").clear());
    }


    @Test
    void PrintSimpleName() {
        System.out.println(ModelTypeEnum.class.getSimpleName());
    }
}

package org.chobit.knot.svc.service.support;

import org.chobit.knot.common.constants.enums.AsyncTaskDeliveryStatusEnum;
import org.chobit.knot.common.constants.enums.AsyncTaskStatusEnum;
import org.chobit.knot.common.constants.enums.BillingModeEnum;
import org.chobit.knot.common.constants.enums.BillingUnitEnum;
import org.chobit.knot.common.constants.enums.CurrencyCodeEnum;
import org.chobit.knot.common.constants.enums.EnabledStatusEnum;
import org.chobit.knot.common.constants.enums.EnumOption;
import org.chobit.knot.common.constants.enums.EnumOptionItem;
import org.chobit.knot.common.constants.enums.LogicalModelPublishStatusEnum;
import org.chobit.knot.common.constants.enums.LogicalModelVisibilityEnum;
import org.chobit.knot.common.constants.enums.ModelApiProtocolEnum;
import org.chobit.knot.common.constants.enums.ModerationActionEnum;
import org.chobit.knot.common.constants.enums.ModerationScopeEnum;
import org.chobit.knot.common.constants.enums.ModelPoolSelectionStrategyEnum;
import org.chobit.knot.common.constants.enums.ModelTypeEnum;
import org.chobit.knot.common.constants.enums.NumericEnumOption;
import org.chobit.knot.common.constants.enums.PricingPlanEnum;
import org.chobit.knot.common.constants.enums.ProviderAccountTypeEnum;
import org.chobit.knot.common.constants.enums.QuotaWindowEnum;
import org.chobit.knot.common.constants.enums.RouteTargetTypeEnum;
import org.chobit.knot.common.constants.enums.RoutingDiagnosisCauseEnum;
import org.chobit.knot.common.constants.enums.RoutingTestStatusEnum;
import org.chobit.knot.common.constants.enums.ScheduledTaskRunStatusEnum;
import org.chobit.knot.common.pricing.PricingPhase;
import org.chobit.knot.svc.dto.routing.BillingCheckCode;
import org.chobit.knot.common.constants.enums.OperationLogStatusEnum;
import org.chobit.knot.common.moderation.ModerationSeverityEnum;
import org.chobit.knot.plugin.PluginExtensionPoint;
import org.chobit.knot.plugin.PluginStageCode;
import org.chobit.knot.plugin.PluginTypeEnum;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collects the enum options maintained in code and exposed to the front end through {@code GET /api/enum-options}.
 * Enums still kept in {@code ks_enum_configs} stay editable by administrators and are served by {@code /api/system/enums}.
 */
@Component
public class EnumOptionRegistry {

    /**
     * Front end key of an enum -> its options, in stable declaration order.
     */
    private final Map<String, List<EnumOptionItem>> enumMap;

    public EnumOptionRegistry() {
        Map<String, List<EnumOptionItem>> map = new LinkedHashMap<>();
        put(map, ModelTypeEnum.class.getSimpleName(), ModelTypeEnum.values());
        put(map, ModelApiProtocolEnum.class.getSimpleName(), ModelApiProtocolEnum.values());
        put(map, BillingModeEnum.class.getSimpleName(), BillingModeEnum.values());
        put(map, BillingUnitEnum.class.getSimpleName(), BillingUnitEnum.values());
        put(map, CurrencyCodeEnum.class.getSimpleName(), CurrencyCodeEnum.values());
        put(map, QuotaWindowEnum.class.getSimpleName(), QuotaWindowEnum.values());
        put(map, PricingPlanEnum.class.getSimpleName(), PricingPlanEnum.values());
        // 供应商账户类型：列表展示与新建/编辑表单下拉共用同一份 label
        put(map, ProviderAccountTypeEnum.class.getSimpleName(), ProviderAccountTypeEnum.values());
        putNumeric(map, EnabledStatusEnum.class.getSimpleName(), EnabledStatusEnum.values());
        put(map, RouteTargetTypeEnum.class.getSimpleName(), RouteTargetTypeEnum.values());
        put(map, ModelPoolSelectionStrategyEnum.class.getSimpleName(), ModelPoolSelectionStrategyEnum.values());
        put(map, PluginExtensionPoint.class.getSimpleName(), PluginExtensionPoint.values());
        put(map, PluginStageCode.class.getSimpleName(), PluginStageCode.values());
        put(map, PluginTypeEnum.class.getSimpleName(), PluginTypeEnum.values());
        putNumeric(map, OperationLogStatusEnum.class.getSimpleName(), OperationLogStatusEnum.values());
        putNumeric(map, ScheduledTaskRunStatusEnum.class.getSimpleName(), ScheduledTaskRunStatusEnum.values());
        // 管理端「异步任务」列表要展示 待处理/轮询中/成功… 的文案，故与运行记录同样下发
        putNumeric(map, AsyncTaskStatusEnum.class.getSimpleName(), AsyncTaskStatusEnum.values());
        // 详情抽屉的「回调交付」段要单独展示交付维度（待回调/回调成功/回调失败）。
        // ⚠ 与上面那个是两套码：合成一个枚举后「生成成功 + 回调失败」会无状态可表达
        putNumeric(map, AsyncTaskDeliveryStatusEnum.class.getSimpleName(), AsyncTaskDeliveryStatusEnum.values());
        put(map, RoutingTestStatusEnum.class.getSimpleName(), RoutingTestStatusEnum.values());
        // 多维验证的失败归因三态：前端按 code 着色与展示「参数问题 / 非参数问题 / 无法判定」
        put(map, RoutingDiagnosisCauseEnum.class.getSimpleName(), RoutingDiagnosisCauseEnum.values());
        put(map, LogicalModelVisibilityEnum.class.getSimpleName(), LogicalModelVisibilityEnum.values());
        putNumeric(map, LogicalModelPublishStatusEnum.class.getSimpleName(), LogicalModelPublishStatusEnum.values());
        putNumeric(map, ModerationSeverityEnum.class.getSimpleName(), ModerationSeverityEnum.values());
        // 峰谷相位：PEAK/OFF_PEAK 二值，前端列表/预览/方案配置共用同一份 label
        put(map, PricingPhase.class.getSimpleName(), PricingPhase.values());
        // 计费自检八项：项名随枚举下发，前端不再自建第二份
        put(map, BillingCheckCode.class.getSimpleName(), BillingCheckCode.values());
        put(map, ModerationActionEnum.class.getSimpleName(), ModerationActionEnum.values());
        put(map, ModerationScopeEnum.class.getSimpleName(), ModerationScopeEnum.values());
        this.enumMap = Collections.unmodifiableMap(map);
    }

    /**
     * Returns all exposed enums as {@code enumKey -> [{code, label}, ...]}.
     */
    public Map<String, List<EnumOptionItem>> enumMap() {
        return enumMap;
    }

    /**
     * 字符串 code 枚举。形参取 {@code E[]} 而非 {@code EnumOption[]}：调用点传
     * {@code ModelTypeEnum.values()} 时 E 推断为该枚举，无需构造泛型数组
     * （{@code EnumOption<C>[]} 在 Java 中无法安全创建）。
     */
    private static <E extends Enum<E> & EnumOption> void put(
            Map<String, List<EnumOptionItem>> target, String key, E[] values) {
        List<EnumOptionItem> options = Arrays.stream(values)
                .map(item -> EnumOptionItem.of((EnumOption) item))
                .toList();
        target.put(key, Collections.unmodifiableList(options));
    }

    /**
     * 数值 code 枚举。与 {@link #put} 必须异名——擦除后两者签名相同，同名构成重复方法。
     */
    private static <E extends Enum<E> & NumericEnumOption> void putNumeric(
            Map<String, List<EnumOptionItem>> target, String key, E[] values) {
        List<EnumOptionItem> options = Arrays.stream(values)
                .map(item -> EnumOptionItem.of((NumericEnumOption) item))
                .toList();
        target.put(key, Collections.unmodifiableList(options));
    }
}

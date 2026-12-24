package org.chobit.knot.svc.converter;

import org.chobit.knot.svc.dto.model.ModelDto;
import org.chobit.knot.svc.dto.provider.DiscountPolicyDto;
import org.chobit.knot.dal.entity.ModelEntity;
import org.chobit.knot.svc.vo.model.ModelItem;
import org.chobit.knot.svc.vo.provider.DiscountPolicy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

@Mapper(componentModel = "spring", uses = SharedMappings.class)
public interface ModelConverter {

    // ==================== Entity ↔ DTO ====================

    @Mapping(source = "status", target = "enabled", qualifiedByName = "statusToEnabled")
    @Mapping(source = "isDeleted", target = "deleted", qualifiedByName = "deletedFlag")
    @Mapping(target = "rateLimitPolicy", ignore = true)
    @Mapping(target = "quotaPolicies", ignore = true)
    @Mapping(target = "apiBindings", ignore = true)
    @Mapping(target = "accounts", ignore = true)
    @Mapping(target = "accountCount", ignore = true)
    ModelDto toDto(ModelEntity entity);

    @Mapping(source = "enabled", target = "status", qualifiedByName = "enabledToStatus")
    @Mapping(target = "providerName", ignore = true)
    @Mapping(target = "providerCode", ignore = true)
    // 账户绑定列表是只读派生展示字段（主展示账户），不写回实体
    @Mapping(target = "providerAccountCode", ignore = true)
    // modelType 派生自绑定的统一模型，不允许从请求写回；logicalModelCode 来自请求，
    // 但只经 kb_provider_model_mappings 落库，不写 kb_models 列；billingRuleCode 来自请求（按业务码绑定）
    @Mapping(target = "modelType", ignore = true)
    @Mapping(target = "logicalModelCode", ignore = true)
    // modelFamilyCode 也是派生字段（取自 kb_logical_models.model_family），不落 kb_models 列
    @Mapping(target = "modelFamilyCode", ignore = true)
    // is_deleted 只能通过删除 / 恢复接口翻转，不接受请求写回
    @Mapping(target = "isDeleted", ignore = true)
    // 时间列由库侧维护（created_at 默认值 / updated_at ON UPDATE），请求体写入无效
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    ModelEntity toEntity(ModelDto dto);

    List<ModelDto> toDtoList(List<ModelEntity> entities);

    // ==================== DTO ↔ VO ====================

    ModelItem toVO(ModelDto dto);

    @Mapping(target = "providerName", ignore = true)
    @Mapping(target = "accounts", ignore = true)
    @Mapping(target = "accountCount", ignore = true)
    ModelDto toDto(ModelItem vo);

    List<ModelItem> toVOList(List<ModelDto> dtos);

    // ==================== 折扣策略（model_code 子资源） ====================

    /**
     * 折扣策略视图 → DTO。归属由路径变量 {@code model_code} 决定，{@code id} 显式忽略。
     */
    @Mapping(target = "id", ignore = true)
    DiscountPolicyDto toDiscountPolicyDto(DiscountPolicy vo);

    DiscountPolicy toDiscountPolicyVO(DiscountPolicyDto dto);
}

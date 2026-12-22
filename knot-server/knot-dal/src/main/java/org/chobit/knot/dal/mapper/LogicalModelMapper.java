package org.chobit.knot.dal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.chobit.knot.dal.entity.LogicalModelEntity;
import org.chobit.knot.dal.entity.ProviderModelMappingEntity;

import java.util.List;

@Mapper
public interface LogicalModelMapper {

    List<LogicalModelEntity> list(@Param("keyword") String keyword,
                                  @Param("modelTypes") List<String> modelTypes,
                                  @Param("includeDeleted") Boolean includeDeleted);

    LogicalModelEntity getById(Long id);

    LogicalModelEntity getByIdIncludingDeleted(Long id);

    LogicalModelEntity getByCode(String modelCode);

    int insert(LogicalModelEntity entity);

    int update(LogicalModelEntity entity);

    int updateStatus(@Param("id") Long id, @Param("status") Integer status);

    int deleteById(Long id);

    Long countByModelCode(@Param("modelCode") String modelCode, @Param("excludeId") Long excludeId);

    List<ProviderModelMappingEntity> listMappings(String logicalModelCode);

    List<ProviderModelMappingEntity> listMappingsByModelId(Long modelId);

    ProviderModelMappingEntity getMappingById(Long id);

    int insertMapping(ProviderModelMappingEntity entity);

    int updateMapping(ProviderModelMappingEntity entity);

    int deleteMappingsByLogicalModelCode(String logicalModelCode);

    int deleteMappingsByModelId(Long modelId);

    int deleteMapping(@Param("logicalModelCode") String logicalModelCode, @Param("mappingId") Long mappingId);

    int logicalDelete(@Param("id") Long id);

    int restore(@Param("id") Long id);

    Long countMappingsByLogicalModelCode(@Param("logicalModelCode") String logicalModelCode);

    /**
     * 改码守卫：统计统一模型编码被外部按业务码引用的总处数。四类引用：模型池归属、
     * 供应商模型映射、路由规则关联、统一模型兼容关系；前两类表可逻辑删除且可恢复，故不过滤 {@code is_deleted}。
     */
    Long countBindingsByModelCode(@Param("modelCode") String modelCode);

    /** 统一模型兼容关系：按来源查出全部承接统一模型 code（含停用行，按 id 升序）。 */
    List<String> listCompatibleModelCodes(@Param("logicalModelCode") String logicalModelCode);

    /** 统一模型兼容关系：按来源查出启用中的承接统一模型 code（网关运行时用，按 id 升序）。 */
    List<String> listEnabledCompatibleModelCodes(@Param("logicalModelCode") String logicalModelCode);

    int insertCompatibility(@Param("logicalModelCode") String logicalModelCode,
                            @Param("compatibleLogicalModelCode") String compatibleLogicalModelCode);

    int deleteCompatibilitiesByLogicalModelCode(@Param("logicalModelCode") String logicalModelCode);

    Long countCompatibilityPair(@Param("logicalModelCode") String logicalModelCode,
                                @Param("compatibleLogicalModelCode") String compatibleLogicalModelCode);

    Long countCompatibilitiesByModelCode(@Param("modelCode") String modelCode);
}

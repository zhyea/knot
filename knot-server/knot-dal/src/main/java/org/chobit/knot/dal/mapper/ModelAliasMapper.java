package org.chobit.knot.dal.mapper;

import org.apache.ibatis.annotations.Param;
import org.chobit.knot.dal.entity.ModelAliasEntity;

import java.util.Collection;
import java.util.List;

/**
 * 供应商模型别名读写。别名随模型业务码走：模型改码时先删旧码再按新码写入。
 */
public interface ModelAliasMapper {

    List<ModelAliasEntity> listByModelCode(@Param("modelCode") String modelCode);

    List<ModelAliasEntity> listByModelCodes(@Param("modelCodes") Collection<String> modelCodes);

    int insertBatch(@Param("entities") Collection<ModelAliasEntity> entities);

    int deleteByModelCode(@Param("modelCode") String modelCode);
}

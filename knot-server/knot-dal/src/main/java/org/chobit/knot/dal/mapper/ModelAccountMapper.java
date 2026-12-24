package org.chobit.knot.dal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.chobit.knot.dal.entity.ModelAccountEntity;

import java.util.List;

@Mapper
public interface ModelAccountMapper {

    List<ModelAccountEntity> listByModelCode(@Param("modelCode") String modelCode);

    List<ModelAccountEntity> listByModelCodes(@Param("modelCodes") List<String> modelCodes);

    int deleteByModelCode(@Param("modelCode") String modelCode);

    int insert(ModelAccountEntity entity);

    int updateModelCode(@Param("oldModelCode") String oldModelCode,
                        @Param("newModelCode") String newModelCode);
}

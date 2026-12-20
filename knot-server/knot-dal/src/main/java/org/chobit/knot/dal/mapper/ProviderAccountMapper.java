package org.chobit.knot.dal.mapper;

import org.chobit.knot.dal.entity.ProviderAccountEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface ProviderAccountMapper {

    List<ProviderAccountEntity> list(@Param("keyword") String keyword,
                                     @Param("status") Integer status,
                                     @Param("accountType") String accountType);

    ProviderAccountEntity getById(Long id);

    /** 按账户业务码查询（ kb_provider_accounts.code 唯一） */
    ProviderAccountEntity getByCode(String code);

    Long countByCode(@Param("code") String code,
                     @Param("excludeId") Long excludeId);

    /**
     * 按账户业务码统计绑定的供应商模型数（改码守卫用）。{@code kb_models} 逻辑删除后可恢复，
     * 被删行仍持有 {@code provider_account_code} 引用，故不按 {@code is_deleted} 过滤。
     */
    Long countModelsByAccountCode(@Param("accountCode") String accountCode);

    int insert(ProviderAccountEntity entity);

    int update(ProviderAccountEntity entity);

    int updateStatus(@Param("id") Long id,
                     @Param("status") Integer status);
}

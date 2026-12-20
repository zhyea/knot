package org.chobit.knot.dal.mapper;

import org.chobit.knot.dal.entity.RoutingRuleEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface RoutingRuleMapper {

    List<RoutingRuleEntity> list(@Param("keyword") String keyword,
                                 @Param("mineUsername") String mineUsername);

    /** 按主键取规则：不含已逻辑删除的行（编辑 / 详情 / 审计口径） */
    RoutingRuleEntity getById(Long id);

    /**
     * 按主键取规则，<b>含已逻辑删除的行</b>：仅删除与恢复入口使用，
     * 是查询侧唯一的「越过 is_deleted」入口。
     */
    RoutingRuleEntity getByIdIncludingDeleted(Long id);

    RoutingRuleEntity getEnabledByConsumerCodeAndRuleCode(@org.apache.ibatis.annotations.Param("consumerCode") String consumerCode,
                                                          @org.apache.ibatis.annotations.Param("ruleCode") String ruleCode);

    /**
     * 按规则业务码取规则（含 status）。供裁判链路校验「裁判规则存在且启用」；
     * 返回 {@code null} 表示规则不存在。
     */
    RoutingRuleEntity getByRuleCode(@org.apache.ibatis.annotations.Param("ruleCode") String ruleCode);

    Long countByRuleCode(@org.apache.ibatis.annotations.Param("ruleCode") String ruleCode,
                         @org.apache.ibatis.annotations.Param("excludeId") Long excludeId);

    /**
     * 改码守卫：统计按应用业务码绑定该应用的路由规则数。
     * 不含已逻辑删除的行 —— 删除的规则不再参与运行时，不该再把应用锁在「有引用」状态。
     */
    Long countByAppCode(@Param("appCode") String appCode);

    /**
     * 删除守卫：统计按应用业务码绑定、且处于启用态的路由规则数。
     * 与改码守卫的 {@link #countByAppCode} 不同，这里只统计启用态规则。
     */
    Long countEnabledByAppCode(@Param("appCode") String appCode);

    /**
     * 改码守卫：统计按归属用户登录名绑定该用户的路由规则数（不含已逻辑删除的行）。
     */
    Long countByUsername(@Param("username") String username);

    /**
     * 改码守卫：统计按统一模型编码关联该统一模型的路由规则数（不含已逻辑删除的行）。
     */
    Long countByLogicalModelCode(@Param("logicalModelCode") String logicalModelCode);

    /**
     * 改码守卫：统计按规则业务码绑定的路由目标行数（kb_routing_rule_targets.rule_code）。
     */
    Long countTargetsByRuleCode(@Param("ruleCode") String ruleCode);

    int insert(RoutingRuleEntity entity);

    int update(RoutingRuleEntity entity);

    int updateStatus(@Param("id") Long id,
                     @Param("status") Integer status);

    /**
     * 逻辑删除：{@code is_deleted = 1} 且 {@code status = 0}（删时强制停用）。
     * 条件更新（{@code where is_deleted = 0}）保证并发下只有一个请求真正生效。
     */
    int logicalDelete(@Param("id") Long id);

    /**
     * 恢复：{@code is_deleted = 0}，{@code status} 保持 0（是否启用由调用方显式决定）。
     */
    int restore(@Param("id") Long id);
}

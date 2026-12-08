package org.chobit.knot.svc.service;

import org.chobit.knot.common.error.BusinessException;
import org.chobit.knot.common.error.ErrorCode;
import org.chobit.knot.dal.entity.RoutingRuleEntity;
import org.chobit.knot.dal.mapper.AppMapper;
import org.chobit.knot.dal.mapper.LogicalModelMapper;
import org.chobit.knot.dal.mapper.ModelMapper;
import org.chobit.knot.dal.mapper.ModelPoolMapper;
import org.chobit.knot.dal.mapper.RoutingConsumerMapper;
import org.chobit.knot.dal.mapper.RoutingRuleMapper;
import org.chobit.knot.dal.mapper.RoutingRuleTargetMapper;
import org.chobit.knot.svc.dto.routing.RoutingRuleDto;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.chobit.knot.svc.service.support.ResourceTrafficPolicySupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 路由规则「逻辑删除 / 恢复」的守门测试。
 *
 * <p>三条被判死的语义：</p>
 * <ul>
 *   <li>删除是逻辑删除（{@code is_deleted = 1} 且 {@code status = 0}），不物理删除，行仍留在列表；</li>
 *   <li>重复删除、重复恢复都返回 409，不静默成功；</li>
 *   <li>恢复只清删除标记，<b>不自动启用</b> —— 否则一条误删的规则会在没人盯着的时候重新上线。</li>
 * </ul>
 *
 * <p>依赖里只有 Mapper 接口用 Mockito（JDK 25 不能 mock 具体类）；
 * {@link ResourceTrafficPolicySupport} 是具体类，用子类覆写只读方法当替身。</p>
 */
class RoutingRuleServiceLogicalDeleteTest {

    private static final Long RULE_ID = 21L;
    private static final String RULE_CODE = "r-del-1";

    private final RoutingRuleMapper ruleMapper = mock(RoutingRuleMapper.class);
    private final RoutingRuleTargetMapper targetMapper = mock(RoutingRuleTargetMapper.class);
    private final RoutingConsumerMapper consumerMapper = mock(RoutingConsumerMapper.class);
    private final ModelMapper modelMapper = mock(ModelMapper.class);
    private final ModelPoolMapper poolMapper = mock(ModelPoolMapper.class);
    private final AppMapper appMapper = mock(AppMapper.class);
    private final LogicalModelMapper logicalMapper = mock(LogicalModelMapper.class);
    private final ResourceTrafficPolicySupport traffic = new NoopTrafficPolicySupport();

    private RoutingRuleService service() {
        return new RoutingRuleService(ruleMapper, targetMapper, consumerMapper, modelMapper,
                poolMapper, appMapper, logicalMapper, traffic);
    }

    @BeforeEach
    void baseline() {
        when(targetMapper.listByRuleCodes(any())).thenReturn(List.of());
    }

    @Test
    void deleteMarksRuleDeletedInsteadOfRemovingIt() {
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(rule(0));
        when(ruleMapper.logicalDelete(RULE_ID)).thenReturn(1);

        service().deleteRule(RULE_ID);

        verify(ruleMapper).logicalDelete(RULE_ID);
    }

    @Test
    void deleteRejectsMissingRule() {
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(null);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service().deleteRule(RULE_ID));

        assertEquals(ErrorCode.NOT_FOUND.code(), error.getCode());
        verify(ruleMapper, never()).logicalDelete(any());
    }

    @Test
    void deleteRejectsAlreadyDeletedRule() {
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(rule(1));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service().deleteRule(RULE_ID));

        assertEquals(ErrorCode.CONFLICT.code(), error.getCode());
        verify(ruleMapper, never()).logicalDelete(any());
    }

    @Test
    void deleteReportsConflictWhenConditionalUpdateHitsNoRow() {
        // 条件更新（where is_deleted = 0）影响 0 行 = 并发下已被别人删掉，不能当成成功
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(rule(0));
        when(ruleMapper.logicalDelete(RULE_ID)).thenReturn(0);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service().deleteRule(RULE_ID));

        assertEquals(ErrorCode.CONFLICT.code(), error.getCode());
    }

    @Test
    void restoreClearsDeleteFlagAndKeepsRuleDisabled() {
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(rule(1));
        when(ruleMapper.restore(RULE_ID)).thenReturn(1);
        // 恢复后按 id 重读详情（列表 / 编辑口径不带已删除行）
        when(ruleMapper.getById(RULE_ID)).thenReturn(rule(0));

        RoutingRuleDto restored = service().restoreRule(RULE_ID);

        verify(ruleMapper).restore(RULE_ID);
        assertEquals(RULE_ID, restored.id());
        // 恢复不自动启用：status 仍是 0，要不要上线由人再点一次开关
        assertFalse(restored.enabled());
    }

    @Test
    void restoreRejectsRuleThatIsNotDeleted() {
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(rule(0));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service().restoreRule(RULE_ID));

        assertEquals(ErrorCode.CONFLICT.code(), error.getCode());
        verify(ruleMapper, never()).restore(any());
    }

    @Test
    void restoreReportsConflictWhenConditionalUpdateHitsNoRow() {
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(rule(1));
        when(ruleMapper.restore(RULE_ID)).thenReturn(0);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service().restoreRule(RULE_ID));

        assertEquals(ErrorCode.CONFLICT.code(), error.getCode());
        verify(ruleMapper, never()).getById(any());
    }

    @Test
    void restoreRejectsMissingRule() {
        when(ruleMapper.getByIdIncludingDeleted(RULE_ID)).thenReturn(null);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service().restoreRule(RULE_ID));

        assertEquals(ErrorCode.NOT_FOUND.code(), error.getCode());
    }

    private static RoutingRuleEntity rule(int isDeleted) {
        RoutingRuleEntity entity = new RoutingRuleEntity();
        entity.setId(RULE_ID);
        entity.setRuleCode(RULE_CODE);
        entity.setName("待删规则");
        entity.setSelectionStrategy("PRIORITY");
        // 删除时会强制停用；恢复后仍保持 0，故两个态都用停用
        entity.setStatus(0);
        entity.setIsDeleted(isDeleted);
        return entity;
    }

    /** 只读协作组件替身：本测试不触碰频控落库，覆写掉会打 Mapper 的读取方法。 */
    private static final class NoopTrafficPolicySupport extends ResourceTrafficPolicySupport {

        NoopTrafficPolicySupport() {
            super(null, null, null, null);
        }

        @Override
        public TrafficPolicies load(String resourceType, Long resourceId) {
            return null;
        }

        @Override
        public Map<Long, TrafficPolicies> loadBatch(String resourceType, List<Long> resourceIds) {
            return Map.of();
        }
    }
}

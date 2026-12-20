package org.chobit.knot.svc.service;

import org.chobit.knot.common.model.PageRequest;
import org.chobit.knot.common.model.PageResult;
import org.chobit.knot.dal.mapper.RoutingRuleMapper;
import org.chobit.knot.svc.vo.routing.RoutingRuleItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 路由规则列表作用域：「我创建的」按归属用户名过滤，用户名缺失时返回空页而不是降级成全部。
 */
class RoutingRuleServiceListScopeTest {

    private final RoutingRuleMapper ruleMapper = mock(RoutingRuleMapper.class);

    private RoutingRuleService service() {
        return new RoutingRuleService(ruleMapper, null, null, null, null, null, null, null);
    }

    @Test
    void mineOnlyFiltersByCurrentUsername() {
        when(ruleMapper.list("kw", "alice")).thenReturn(List.of());

        PageResult<RoutingRuleItem> result = service().list(PageRequest.of(1, 20), "kw", true, "alice");

        assertTrue(result.list().isEmpty());
        verify(ruleMapper).list("kw", "alice");
    }

    @Test
    void allScopeLeavesOwnerFilterUnset() {
        when(ruleMapper.list("kw", null)).thenReturn(List.of());

        service().list(PageRequest.of(1, 20), "kw", false, "alice");

        verify(ruleMapper).list("kw", null);
    }

    @Test
    void mineOnlyWithoutUsernameReturnsEmptyPageAndSkipsQuery() {
        PageResult<RoutingRuleItem> result = service().list(PageRequest.of(1, 20), "kw", true, " ");

        assertTrue(result.list().isEmpty());
        assertEquals(0L, result.total());
        verify(ruleMapper, never()).list(any(), any());
    }
}

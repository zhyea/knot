package org.chobit.knot.gateway.async;

import org.chobit.knot.gateway.service.GatewayConfigCacheService;
import org.chobit.knot.svc.service.GatewayConfigQueryService;
import org.chobit.knot.svc.vo.gateway.ModelConfigVo;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 异步任务查询必须带提交时的实际账户 code，缺字段显式失败，不得回落主展示账户。
 */
class AsyncTaskQueryClientProviderAccountTest {

    @Test
    void missingProviderAccountCodeFailsExplicitlyBeforeResolvingProvider() {
        GatewayConfigQueryService query = new GatewayConfigQueryService(
                null, null, null, null, null, null, null, null, null, null, null, null, null) {
            @Override
            public ModelConfigVo getModelByCode(String modelCode) {
                return new ModelConfigVo(1L, null, null, null, modelCode, "upstream", null, "CHAT", null,
                        "v1", null, null, "br-1", "WEIGHTED", 1, 0, null, null);
            }
        };
        GatewayConfigCacheService cache = new GatewayConfigCacheService(query, null, Runnable::run);
        AsyncTaskQueryClient client = new AsyncTaskQueryClient(null, null, cache, null, null, null);
        AsyncTaskContext context = new AsyncTaskContext("task-1", "rule-a", null, null, "req-1",
                "CHAT_COMPLETIONS", "m-1", "upstream-model", "  ", "pool-1", null, 1L, 1L, 1L, 7L, false);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> client.query(context, null, "upstream-task"));

        assertEquals("async task providerAccountCode missing: m-1", ex.getMessage());
    }
}

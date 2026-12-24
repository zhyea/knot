package org.chobit.knot.gateway.routing;

import org.chobit.knot.gateway.service.GatewayConfigCacheService;
import org.chobit.knot.svc.service.GatewayConfigQueryService;
import org.chobit.knot.svc.vo.gateway.ModelAccountConfigVo;
import org.chobit.knot.svc.vo.gateway.ModelConfigVo;
import org.chobit.knot.svc.vo.gateway.ProviderAccountConfigVo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 号池第一层（模型内账户选择）：可用性过滤、策略顺序与运行时兜底。
 */
class ModelAccountResolverTest {

    @Test
    void filtersDisabledBindingsAndUnavailableAccountsThenOrdersByStrategy() {
        ModelAccountConfigVo a = binding(1L, "acct-a", 100, 20, 1);
        ModelAccountConfigVo b = binding(2L, "acct-b", 100, 20, 1);
        ModelAccountConfigVo disabledBinding = binding(3L, "acct-c", 100, 99, 0);
        ModelAccountConfigVo disabledAccount = binding(4L, "acct-d", 100, 90, 1);
        ModelAccountConfigVo missingAccount = binding(5L, "acct-missing", 100, 90, 1);

        StubQuery query = new StubQuery();
        query.models.put("m-1", model("m-1", "PRIORITY"));
        query.bindings = List.of(a, b, disabledBinding, disabledAccount, missingAccount);
        query.providers.put("acct-a", account("acct-a", 1));
        query.providers.put("acct-b", account("acct-b", 1));
        query.providers.put("acct-c", account("acct-c", 1));
        query.providers.put("acct-d", account("acct-d", 0));

        ModelAccountResolver resolver = resolver(query);
        List<ModelAccountConfigVo> resolved = resolver.resolve(model("m-1", "PRIORITY"));

        assertEquals(List.of("acct-a", "acct-b"),
                resolved.stream().map(ModelAccountConfigVo::providerAccountCode).toList(),
                "禁用绑定 / 禁用或缺失账户应过滤，PRIORITY 同级按 id 升序");
    }

    @Test
    void leastLoadAtRuntimeIsAllowedAndFallsBackToWeightDescThenIdAscWhenLoadIsZero() {
        StubQuery query = new StubQuery();
        query.bindings = List.of(
                binding(1L, "acct-a", 10, 100, 1),
                binding(2L, "acct-b", 50, 0, 1),
                binding(3L, "acct-c", 50, 0, 1));
        query.providers.put("acct-a", account("acct-a", 1));
        query.providers.put("acct-b", account("acct-b", 1));
        query.providers.put("acct-c", account("acct-c", 1));

        List<ModelAccountConfigVo> resolved = resolver(query).resolve(model("m-1", "LEAST_LOAD"));

        assertEquals(List.of("acct-b", "acct-c", "acct-a"),
                resolved.stream().map(ModelAccountConfigVo::providerAccountCode).toList(),
                "运行时 LEAST_LOAD 不抛错；在途全 0 退化为权重降序 + id 升序，不依赖主展示账户");
    }

    @Test
    void blankStrategyDefaultsToWeighted() {
        StubQuery query = new StubQuery();
        query.bindings = List.of(
                binding(1L, "acct-a", 100, 0, 1),
                binding(2L, "acct-b", 0, 99, 1));
        query.providers.put("acct-a", account("acct-a", 1));
        query.providers.put("acct-b", account("acct-b", 1));

        List<ModelAccountConfigVo> resolved = resolver(query).resolve(model("m-1", null));

        assertEquals(2, resolved.size());
        assertEquals("acct-a", resolved.get(0).providerAccountCode(),
                "空策略按 WEIGHTED 处理；权重 100 的排在权重 0 之前");
    }

    @Test
    void noAvailableAccountsReturnsEmptyList() {
        StubQuery query = new StubQuery();
        query.bindings = List.of(binding(1L, "acct-a", 100, 100, 0));

        assertTrue(resolver(query).resolve(model("m-1", "WEIGHTED")).isEmpty());
    }

    // ---------- 夹具 ----------

    private ModelAccountResolver resolver(StubQuery query) {
        GatewayConfigCacheService cache = new GatewayConfigCacheService(query, null, Runnable::run);
        return new ModelAccountResolver(cache, new ModelPoolSelection(new Random(1)));
    }

    private static ModelConfigVo model(String code, String strategy) {
        return new ModelConfigVo(1L, null, null, null, code, "upstream", null, "CHAT", null,
                "v1", null, null, "br-1", strategy, 1, 0, null, null);
    }

    private static ModelAccountConfigVo binding(Long id, String accountCode, int weight, int priority, int status) {
        return new ModelAccountConfigVo(id, "m-1", accountCode, weight, priority, status, null, null);
    }

    private static ProviderAccountConfigVo account(String code, int status) {
        return new ProviderAccountConfigVo(1L, "prov-1", "OpenAI", code, "OFFICIAL",
                "https://api.openai.com/v1", status, null, null);
    }

    private static final class StubQuery extends GatewayConfigQueryService {
        final Map<String, ModelConfigVo> models = new LinkedHashMap<>();
        List<ModelAccountConfigVo> bindings = new ArrayList<>();
        final Map<String, ProviderAccountConfigVo> providers = new LinkedHashMap<>();

        StubQuery() {
            super(null, null, null, null, null, null, null, null, null, null, null, null, null);
        }

        @Override
        public ModelConfigVo getModelByCode(String modelCode) {
            return models.get(modelCode);
        }

        @Override
        public List<ModelAccountConfigVo> listModelAccountsByModelCode(String modelCode) {
            return bindings;
        }

        @Override
        public ProviderAccountConfigVo getProviderByCode(String code) {
            return providers.get(code);
        }
    }
}

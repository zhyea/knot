package org.chobit.knot.gateway.runtime;

import org.chobit.knot.adapter.upstream.UpstreamRequestContext;
import org.chobit.knot.common.constants.enums.ModelApiProtocolEnum;
import org.chobit.knot.common.model.EjectionPolicy;
import org.chobit.knot.common.model.RateLimitPolicy;
import org.chobit.knot.common.model.RetryPolicy;
import org.chobit.knot.gateway.exception.GatewayUpstreamException;
import org.chobit.knot.gateway.load.ModelLoadKeys;
import org.chobit.knot.gateway.load.ModelLoadStore;
import org.chobit.knot.gateway.model.ProxyResult;
import org.chobit.knot.gateway.model.ResolvedRouting;
import org.chobit.knot.gateway.outage.CaffeineTargetOutageStore;
import org.chobit.knot.gateway.outage.OutageKeys;
import org.chobit.knot.gateway.outage.OutageTracker;
import org.chobit.knot.gateway.routing.ModelAccountResolver;
import org.chobit.knot.gateway.traffic.CaffeineTrafficCounterStore;
import org.chobit.knot.gateway.traffic.GatewayTrafficGuard;
import org.chobit.knot.gateway.traffic.GatewayTrafficGuard.TrafficCheckContext;
import org.chobit.knot.gateway.traffic.TrafficCounterKeys;
import org.chobit.knot.gateway.traffic.TrafficDecision;
import org.chobit.knot.gateway.traffic.TrafficPolicySource;
import org.chobit.knot.gateway.traffic.TrafficRejectReason;
import org.chobit.knot.gateway.traffic.TrafficUsage;
import org.chobit.knot.gateway.upstream.UpstreamProxyClient;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.chobit.knot.svc.vo.gateway.ModelAccountConfigVo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 号池第二层（候选内多账户尝试）：账户失败换账户、无可用账户跳过候选、模型级频控每候选只查一次。
 */
class GatewayRequestHandlerAccountPoolTest {

    private static final String MODEL = "MODEL";
    private static final long MODEL_ID = 7L;

    @Test
    @DisplayName("同候选多账户：首个账户上游失败后尝试下一账户成功，模型在途只 enter/leave 一次")
    void failsOverAcrossAccountsWithinCandidateAndLoadScopeCoversAllAccounts() {
        CountingLoadStore loadStore = new CountingLoadStore();
        List<String> called = new ArrayList<>();
        GatewayRequestHandler handler = handler(loadStore, new GatewayTrafficGuardStub(),
                new UpstreamProxyStub(called, true), Map.of("model-a", List.of("acct-1", "acct-2")));
        GatewayRequestContext context = context(List.of(target("model-a")));

        assertNotNull(handler.proxy(context, new GatewayExchange(Map.of("model", MODEL))).block());

        assertEquals(List.of(MODEL_ID + ":acct-1", MODEL_ID + ":acct-2"), called,
                "同一候选内按账户顺序尝试，失败账户切到下一个账户");
        assertEquals(1, loadStore.enters.get(), "在途 enter 作用域覆盖整个候选（含全部账户）");
        assertEquals(1, loadStore.leaves.get(), "成功路径只释放一次，不能每换一个账户就释放");
    }

    @Test
    @DisplayName("模型无可用账户时跳过该候选，不登记在途也不消耗调用")
    void skipsCandidateWithoutAvailableAccounts() {
        CountingLoadStore loadStore = new CountingLoadStore();
        List<String> called = new ArrayList<>();
        GatewayRequestHandler handler = handler(loadStore, new GatewayTrafficGuardStub(),
                new UpstreamProxyStub(called, false),
                Map.of("model-a", List.of(), "model-b", List.of("acct-b")));
        GatewayRequestContext context = context(List.of(target("model-a"), target("model-b")));

        assertNotNull(handler.proxy(context, new GatewayExchange(Map.of("model", MODEL))).block());

        assertEquals(List.of(MODEL_ID + ":acct-b"), called, "无可用账户的模型直接跳过");
        assertEquals(1, loadStore.enters.get());
        assertEquals(1, loadStore.leaves.get());
    }

    @Test
    @DisplayName("账户额度被拒换下一账户；模型级频控每候选仅检查一次")
    void providerQuotaCheckedPerAccountAndModelRateLimitOncePerCandidate() {
        CountingLoadStore loadStore = new CountingLoadStore();
        List<String> called = new ArrayList<>();
        List<String> quotaChecks = new ArrayList<>();
        AtomicInteger modelChecks = new AtomicInteger();
        GatewayTrafficGuardStub guard = new GatewayTrafficGuardStub() {
            @Override
            public TrafficDecision checkProviderQuota(RoutingRuleTargetDto target, TrafficCheckContext ctx) {
                quotaChecks.add(target.providerAccountCode());
                if ("acct-1".equals(target.providerAccountCode())) {
                    return TrafficDecision.reject(TrafficRejectReason.QUOTA_TOKENS, "PROVIDER", "acct-1", 1, 1, 0, null);
                }
                return super.checkProviderQuota(target, ctx);
            }

            @Override
            public TrafficDecision checkModelRateLimit(RoutingRuleTargetDto target, TrafficCheckContext ctx) {
                modelChecks.incrementAndGet();
                return super.checkModelRateLimit(target, ctx);
            }
        };
        GatewayRequestHandler handler = handler(loadStore, guard,
                new UpstreamProxyStub(called, false), Map.of("model-a", List.of("acct-1", "acct-2")));

        assertNotNull(handler.proxy(context(List.of(target("model-a"))),
                new GatewayExchange(Map.of("model", MODEL))).block());

        assertEquals(List.of("acct-1", "acct-2"), quotaChecks, "每个账户尝试前各自检查账户额度");
        assertEquals(1, modelChecks.get(), "模型级 RPM 每候选只计一次，换账户不重复扣减");
        assertEquals(List.of(MODEL_ID + ":acct-2"), called, "账户额度被拒的账户不调用上游");
        assertEquals(1, loadStore.enters.get());
        assertEquals(1, loadStore.leaves.get());
    }

    // ---------- 夹具 ----------

    private GatewayRequestHandler handler(ModelLoadStore loadStore,
                                          GatewayTrafficGuard guard,
                                          UpstreamProxyClient proxy,
                                          Map<String, List<String>> accountsByModel) {
        ModelAccountResolver resolver = new ModelAccountResolver(null, null) {
            @Override
            public List<ModelAccountConfigVo> resolve(RoutingRuleTargetDto candidate) {
                List<String> codes = accountsByModel.getOrDefault(candidate.targetCode(), List.of());
                List<ModelAccountConfigVo> list = new ArrayList<>();
                for (int i = 0; i < codes.size(); i++) {
                    list.add(new ModelAccountConfigVo((long) (i + 1), candidate.targetCode(),
                            codes.get(i), 100, 100, 1, null, null));
                }
                return list;
            }
        };
        return new GatewayRequestHandler(proxy, null, guard, null, null, loadStore,
                loadKeys(), null,
                new OutageTracker(new CaffeineTargetOutageStore(100L, 60_000L), new OutageKeys("test")),
                new OutageKeys("test"),
                null, "traffic-topic", null, Schedulers.immediate(), null, resolver, null);
    }

    private static final class UpstreamProxyStub extends UpstreamProxyClient {
        private final List<String> called;
        private final boolean failFirst;
        private final AtomicInteger calls = new AtomicInteger();

        private UpstreamProxyStub(List<String> called, boolean failFirst) {
            super(null, null, null, null, null, null);
            this.called = called;
            this.failFirst = failFirst;
        }

        @Override
        public UpstreamRequestContext buildModelRequestContext(Map<String, Object> requestBody,
                                                               MediaType contentType,
                                                               Long modelId,
                                                               ModelApiProtocolEnum protocol,
                                                               String traceparent, String requestId,
                                                               String providerAccountCode) {
            called.add(modelId + ":" + providerAccountCode);
            return null;
        }

        @Override
        public ProxyResult proxy(UpstreamRequestContext upstreamContext) {
            if (failFirst && calls.getAndIncrement() == 0) {
                throw new GatewayUpstreamException("upstream failed", "UPSTREAM_ERROR", 503, null);
            }
            return new ProxyResult("{\"id\":\"ok\"}", 1L, 2L, null);
        }
    }

    private static class GatewayTrafficGuardStub extends GatewayTrafficGuard {
        private GatewayTrafficGuardStub() {
            super(policySource(), new CaffeineTrafficCounterStore(1_000L),
                    new TrafficCounterKeys("test", ZoneId.of("Asia/Shanghai")));
        }

        @Override
        public void record(ResolvedRouting routing, RoutingRuleTargetDto target,
                           TrafficUsage usage, TrafficCheckContext context) {
            // 本用例不关心事后的 RPM/TPM 记账
        }
    }

    private static TrafficPolicySource policySource() {
        return new TrafficPolicySource() {
            @Override
            public TrafficPolicies policiesOf(String resourceType, Long resourceId) {
                return new TrafficPolicies(new RateLimitPolicy(0, 1000), List.of());
            }

            @Override
            public Long providerAccountIdOf(String providerAccountCode) {
                return 99L;
            }
        };
    }

    private static final class CountingLoadStore implements ModelLoadStore {
        private final AtomicInteger enters = new AtomicInteger();
        private final AtomicInteger leaves = new AtomicInteger();

        @Override
        public String id() {
            return "counting";
        }

        @Override
        public long enter(String key) {
            enters.incrementAndGet();
            return 1L;
        }

        @Override
        public long leave(String key) {
            leaves.incrementAndGet();
            return 0L;
        }

        @Override
        public long inflight(String key) {
            return 0L;
        }

        @Override
        public Map<String, Long> inflightBatch(List<String> keys) {
            return Map.of();
        }
    }

    private static GatewayRequestContext context(List<RoutingRuleTargetDto> candidates) {
        GatewayRequestContext context = new GatewayRequestContext("Bearer sk", "rule-a",
                GatewayTraceContext.fromTraceparent(null), ModelApiProtocolEnum.CHAT_COMPLETIONS, null);
        context.routing(new ResolvedRouting(1L, "rule-a", 10L, "sk-routing-key", false,
                candidates, null, singleAttemptPolicy(), EjectionPolicy.DEFAULT));
        return context;
    }

    private static ModelLoadKeys loadKeys() {
        return new ModelLoadKeys("test");
    }

    private static RoutingRuleTargetDto target(String modelCode) {
        return new RoutingRuleTargetDto(modelCode, MODEL_ID, modelCode, "upstream-model",
                "模型", "CHAT", null, 1, true, null);
    }

    private static RetryPolicy singleAttemptPolicy() {
        return new RetryPolicy(Boolean.TRUE, 1, 0, 0, 1.0, Boolean.FALSE, Boolean.FALSE,
                RetryPolicy.MODE_ALLOWLIST, List.of("5xx"), RetryPolicy.MODE_SIMPLE);
    }
}

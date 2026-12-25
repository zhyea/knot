package org.chobit.knot.gateway.runtime;

import org.chobit.knot.adapter.model.ref.ProviderAccountRef;
import org.chobit.knot.adapter.upstream.UpstreamRequestContext;
import org.chobit.knot.common.constants.enums.ModelApiProtocolEnum;
import org.chobit.knot.common.model.RateLimitPolicy;
import org.chobit.knot.common.model.RetryPolicy;
import org.chobit.knot.gateway.kafka.msg.GatewayTrafficMsgDto;
import org.chobit.knot.gateway.load.CaffeineModelLoadStore;
import org.chobit.knot.gateway.load.ModelLoadKeys;
import org.chobit.knot.gateway.model.ProxyResult;
import org.chobit.knot.gateway.model.ResolvedRouting;
import org.chobit.knot.gateway.outage.OutageKeys;
import org.chobit.knot.gateway.outage.OutageTracker;
import org.chobit.knot.gateway.traffic.CaffeineTrafficCounterStore;
import org.chobit.knot.gateway.traffic.GatewayTrafficGuard;
import org.chobit.knot.gateway.traffic.TrafficCounterKeys;
import org.chobit.knot.gateway.traffic.TrafficPolicySource;
import org.chobit.knot.gateway.upstream.UpstreamProxyClient;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import reactor.core.scheduler.Schedulers;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 命中目标账户类型的<b>接线</b>：同步成功路径写入 {@code hitTargetAccountType} 属性，
 * 由流量事件 {@code hit.provider_account_type} 带出（GatewayTrafficMsgDtoTest 直接压 DTO，不经过真实代理链，
 * 单测 DTO 组装测不到「谁写这个属性」）。
 */
class GatewayTrafficHitAccountTypeTest {

    private static final String MODEL = "MODEL";
    private static final long MODEL_ID = 7L;

    @Test
    void successHitCarriesAccountTypeFromUpstreamProvider() {
        GatewayRequestHandler handler = handler(new StubProxyClient("POOL"));
        GatewayRequestContext context = context();

        handler.proxy(context, new GatewayExchange(Map.of("model", MODEL))).block();

        assertEquals("POOL", context.<String>attribute(GatewayRequestHandler.HIT_TARGET_ACCOUNT_TYPE_ATTRIBUTE),
                "候选成功后把本次上游账户投影里的类型写进请求上下文");
        GatewayTrafficMsgDto message = GatewayTrafficMsgDto.of(context, null, null, null, null);
        assertEquals("POOL", message.hit().providerAccountType());
    }

    @Test
    void missingAccountTypeLeavesHitFieldNull() {
        GatewayRequestHandler handler = handler(new StubProxyClient(null));
        GatewayRequestContext context = context();

        handler.proxy(context, new GatewayExchange(Map.of("model", MODEL))).block();

        GatewayTrafficMsgDto message = GatewayTrafficMsgDto.of(context, null, null, null, null);
        assertNull(message.hit().providerAccountType());
    }

    private static GatewayRequestHandler handler(UpstreamProxyClient proxy) {
        return new GatewayRequestHandler(proxy, null,
                new GatewayTrafficGuard(policySource(), new CaffeineTrafficCounterStore(1_000L),
                        new TrafficCounterKeys("test", ZoneId.of("Asia/Shanghai"))),
                null, null, new CaffeineModelLoadStore(100L, 60L), new ModelLoadKeys("test"), null,
                new OutageTracker(null, new OutageKeys("test")), new OutageKeys("test"),
                null, "traffic-topic", null, Schedulers.immediate(), null, RuntimeTestAccounts.single(), null);
    }

    private static GatewayRequestContext context() {
        GatewayRequestContext context = new GatewayRequestContext("Bearer sk", "rule-a",
                GatewayTraceContext.fromTraceparent(null), ModelApiProtocolEnum.CHAT_COMPLETIONS, null);
        context.routing(new ResolvedRouting(1L, "rule-a", 10L, "sk-routing-key", false,
                List.of(target()), null, singleAttemptPolicy(), null));
        return context;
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

    private static RoutingRuleTargetDto target() {
        return new RoutingRuleTargetDto(MODEL, MODEL_ID, "model-a", "upstream-model",
                "模型", "CHAT", null, 1, true, null);
    }

    private static RetryPolicy singleAttemptPolicy() {
        return new RetryPolicy(Boolean.TRUE, 1, 0, 0, 1.0, Boolean.FALSE, Boolean.FALSE,
                RetryPolicy.MODE_ALLOWLIST, List.of("5xx"), RetryPolicy.MODE_SIMPLE);
    }

    /**
     * 上游代理桩：只提供带账户投影的请求上下文与成功结果，不发起真实上游调用。
     */
    private static final class StubProxyClient extends UpstreamProxyClient {

        private final String accountType;

        private StubProxyClient(String accountType) {
            super(null, null, null, null, null, null);
            this.accountType = accountType;
        }

        @Override
        public UpstreamRequestContext buildModelRequestContext(Map<String, Object> requestBody,
                                                               MediaType contentType,
                                                               Long modelId,
                                                               ModelApiProtocolEnum protocol,
                                                               String traceparent, String requestId,
                                                               String providerAccountCode) {
            return new UpstreamRequestContext(protocol, requestBody, contentType, null,
                    new ProviderAccountRef(1L, "acc-1", "https://openai.example", "OPENAI", accountType),
                    Map.of(), null, traceparent, "trace-1", null, requestId);
        }

        @Override
        public ProxyResult proxy(UpstreamRequestContext upstreamContext) {
            return new ProxyResult("{\"id\":\"resp-1\"}", 1L, 2L, null);
        }
    }
}

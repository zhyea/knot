package org.chobit.knot.gateway.async;

import org.chobit.knot.adapter.model.usage.NormalizedUsage;
import org.chobit.knot.adapter.model.usage.UsageAccounting;
import org.chobit.knot.common.constants.enums.ModelApiProtocolEnum;
import org.chobit.knot.gateway.billing.BillingStatsStore;
import org.chobit.knot.gateway.billing.BillingStatsStore.BucketSnapshot;
import org.chobit.knot.gateway.kafka.KafkaPublisher;
import org.chobit.knot.gateway.kafka.msg.GatewayTrafficMsgDto;
import org.chobit.knot.gateway.kafka.msg.Msg;
import org.chobit.knot.gateway.service.GatewayConfigCacheService;
import org.chobit.knot.gateway.traffic.CaffeineTrafficCounterStore;
import org.chobit.knot.gateway.traffic.GatewayTrafficGuard;
import org.chobit.knot.gateway.traffic.TrafficCounterKeys;
import org.chobit.knot.gateway.traffic.TrafficPolicySource;
import org.chobit.knot.svc.dto.async.AsyncTaskDto;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.chobit.knot.svc.service.GatewayConfigQueryService;
import org.chobit.knot.svc.vo.gateway.ModelConfigVo;
import org.chobit.knot.svc.vo.gateway.ProviderAccountConfigVo;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 异步任务查询出口的计费聚合接线：Kafka 事件与内存聚合至少开一个才构建消息；
 * 只开计费聚合（Kafka 关闭）时终态计费视图必须入桶，且路由维度带 {@code rule_code}（不能落到空串）。
 */
class AsyncTaskCompletionBillingLedgerTest {

    @Test
    void terminalBillingIsRecordedWhenKafkaOutputDisabled() {
        BillingStatsStore store = new BillingStatsStore("node-a-boot1", 24);
        AsyncTaskCompletion completion = new AsyncTaskCompletion(null, null, new StubDataService(),
                null, "knot.gateway.traffic", null, store);

        completion.publishTerminal(taskOf(), context(), 1, usage(), null, null);

        assertEquals(1L, store.recorded());
        BucketSnapshot snapshot = store.dirtySnapshots().get(0);
        assertEquals("rule-a", snapshot.stat().ruleCode(), "异步事件路由维度带规则 code，聚合按规则归集");
        assertEquals("pa-1", snapshot.stat().providerAccountCode());
        assertEquals("model-a", snapshot.stat().modelCode());
        assertEquals("USD", snapshot.stat().currency());
        assertEquals(1L, snapshot.stat().requestCount());
        assertEquals(new BigDecimal("0.8"), snapshot.stat().totalCost());
    }

    @Test
    void intermediateQueryWithoutUsageDoesNotRecordIntoStore() {
        BillingStatsStore store = new BillingStatsStore("node-a-boot1", 24);
        AsyncTaskCompletion completion = new AsyncTaskCompletion(null, null, new StubDataService(),
                null, "knot.gateway.traffic", null, store);

        completion.publishQuery(taskOf(), context(), 1, null);

        assertEquals(0L, store.recorded(), "中间查询没有计费视图，不入账");
    }

    @Test
    void kafkaOnlyPublishesTerminalEventWithRoutingRuleCode() {
        RecordingPublisher publisher = new RecordingPublisher();
        AsyncTaskCompletion completion = new AsyncTaskCompletion(null, null, new StubDataService(),
                publisher, "knot.gateway.traffic", null, null);

        completion.publishTerminal(taskOf(), context(), 1, usage(), null, null);

        assertEquals(1, publisher.messages.size());
        GatewayTrafficMsgDto msg = publisher.messages.get(0);
        assertNotNull(msg.billing());
        assertEquals("rule-a", msg.routing().ruleCode(), "路由维度带规则身份");
        assertEquals("pa-1", msg.hit().providerAccountCode());
    }

    @Test
    void bothChannelsDisabledSkipsWithoutError() {
        AsyncTaskCompletion completion = new AsyncTaskCompletion(null, null, null,
                null, "knot.gateway.traffic", null, null);

        completion.publishTerminal(taskOf(), context(), 1, usage(), null, null);

        // 两个下游都关闭：不查配置、不构建消息、不抛异常
        assertTrue(true);
    }

    private static AsyncTaskContext context() {
        return new AsyncTaskContext("tk", "rule-a", "sticky-1", null, "req",
                "VIDEO_GENERATIONS", "model-a", "upstream-a", "pa-1", "pool-1", "https://x",
                1L, 2L, 3L, 4L, false);
    }

    private static AsyncTaskDto taskOf() {
        return new AsyncTaskDto(null, "tk", null, null, null,
                null, null, null, null, null,
                "{\"model\":\"model-a\"}", null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    private static UsageAccounting usage() {
        return UsageAccounting.of(null, null, null, null,
                new NormalizedUsage(0L, "0.8", "USD", "v1", List.of()));
    }

    private static final class RecordingPublisher extends KafkaPublisher {

        private final List<GatewayTrafficMsgDto> messages = new ArrayList<>();

        private RecordingPublisher() {
            super(null, null);
        }

        @Override
        public void publish(String topic, Msg msg) {
            messages.add((GatewayTrafficMsgDto) msg);
        }
    }

    /** 配置缓存桩：只回答模型与账户读取，其余读路径本用例不触达。 */
    private static final class StubDataService extends GatewayConfigCacheService {

        private StubDataService() {
            super(new GatewayConfigQueryService(null, null, null, null, null, null,
                    null, null, null, null, null, null, null), null, Runnable::run);
        }

        @Override
        public ModelConfigVo getModelByCode(String modelCode) {
            return new ModelConfigVo(9L, null, null, null, modelCode, "upstream-a", null, null,
                    null, null, null, null, null, null, null, null, null, null);
        }

        @Override
        public ProviderAccountConfigVo getProviderAccountByCode(String providerAccountCode) {
            return null;
        }
    }
}

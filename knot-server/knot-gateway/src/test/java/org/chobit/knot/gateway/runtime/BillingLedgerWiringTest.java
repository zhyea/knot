package org.chobit.knot.gateway.runtime;

import org.chobit.knot.adapter.model.usage.NormalizedUsage;
import org.chobit.knot.adapter.model.usage.NormalizedUsageDetail;
import org.chobit.knot.adapter.model.usage.UsageAccounting;
import org.chobit.knot.common.constants.enums.ModelApiProtocolEnum;
import org.chobit.knot.gateway.billing.BillingStatsStore;
import org.chobit.knot.gateway.billing.BillingStatsStore.BucketSnapshot;
import org.chobit.knot.gateway.kafka.KafkaPublisher;
import org.chobit.knot.gateway.kafka.msg.GatewayTrafficMsgDto;
import org.chobit.knot.gateway.kafka.msg.Msg;
import org.chobit.knot.gateway.model.GatewayRoutingContext;
import org.chobit.knot.gateway.model.ProxyResult;
import org.chobit.knot.gateway.model.ResolvedRouting;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模板层流量事件出口的两个下游接线：Kafka 事件与计费小时聚合至少开一个才构建消息，
 * 同一份事件快照分别送两路；<b>Kafka 关闭但聚合开启</b>时不得被旧的早退分支整条跳过。
 */
class BillingLedgerWiringTest {

    @Test
    void bothChannelsDisabledSkipsQuietly() {
        StubTemplate template = new StubTemplate(null, null);

        template.emit(context(), usage());

        // 无 publisher / 无 store：不构造消息也不抛异常
        assertTrue(template != null);
    }

    @Test
    void ledgerOnlyRecordsWhenKafkaOutputDisabled() {
        BillingStatsStore store = new BillingStatsStore("node-a-boot1", 24);
        StubTemplate template = new StubTemplate(null, store);

        template.emit(context(), usage());

        assertEquals(1L, store.recorded());
        List<BucketSnapshot> snapshots = store.dirtySnapshots();
        assertEquals(1, snapshots.size());
        BillingStatRowDto stat = snapshots.get(0).stat();
        assertEquals("rule-a", stat.ruleCode());
        assertEquals("pa-1", stat.providerAccountCode());
        assertEquals("gpt-4o", stat.modelCode());
        assertEquals("USD", stat.currency());
        assertEquals(1L, stat.requestCount());
        assertEquals(5L, stat.totalTokens());
        assertEquals(new BigDecimal("0.5"), stat.totalCost());
        assertEquals(1, snapshots.get(0).details().size());
    }

    @Test
    void noBillingViewOnFailurePathIsNotRecordedIntoStore() {
        BillingStatsStore store = new BillingStatsStore("node-a-boot1", 24);
        StubTemplate template = new StubTemplate(null, store);

        template.emit(context(), null, new IllegalStateException("upstream failed"));

        assertEquals(0L, store.recorded(), "失败路径没有计费视图，不入账");
    }

    @Test
    void kafkaOnlyPublishesWhenLedgerDisabled() {
        RecordingPublisher publisher = new RecordingPublisher();
        StubTemplate template = new StubTemplate(publisher, null);

        template.emit(context(), usage());

        assertEquals(1, publisher.messages.size());
        GatewayTrafficMsgDto msg = publisher.messages.get(0);
        assertNotNull(msg.billing());
        assertEquals("rule-a", msg.billing().ruleCode());
        assertEquals("0.5", msg.billing().totalCost());
    }

    @Test
    void bothEnabledSendSameSnapshotToBothDownstreams() {
        RecordingPublisher publisher = new RecordingPublisher();
        BillingStatsStore store = new BillingStatsStore("node-a-boot1", 24);
        StubTemplate template = new StubTemplate(publisher, store);

        template.emit(context(), usage());

        assertEquals(1, publisher.messages.size());
        GatewayTrafficMsgDto msg = publisher.messages.get(0);
        BillingStatRowDto stat = store.dirtySnapshots().get(0).stat();
        assertEquals(msg.billing().ruleCode(), stat.ruleCode());
        assertEquals(msg.hit().providerAccountCode(), stat.providerAccountCode());
        assertEquals(msg.hit().modelCode(), stat.modelCode());
        assertEquals(msg.billing().currency(), stat.currency());
        assertEquals(msg.billing().totalTokens(), stat.totalTokens());
        assertEquals(new BigDecimal(msg.billing().totalCost()), stat.totalCost());
    }

    private static GatewayRequestContext context() {
        GatewayRequestContext context = new GatewayRequestContext("Bearer key", "rule-a",
                GatewayTraceContext.fromTraceparent(null), null, null);
        RoutingRuleTargetDto target = new RoutingRuleTargetDto("MODEL", 1L, "gpt-4o", "up-gpt", "gpt-4o",
                "CHAT", "pa-1", 1, true, null);
        GatewayRoutingContext routingContext = new GatewayRoutingContext(
                new GatewayRoutingContext.RuleSnapshot(1L, "rule-a", "Rule A", null, null),
                new GatewayRoutingContext.ConsumerSnapshot(10L, "consumer-a", null, null, false),
                new GatewayRoutingContext.AppSnapshot(20L, "app-a", null, null),
                null, null, null);
        context.routing(new ResolvedRouting(1L, "rule-a", 10L, "sk", false,
                List.of(target), routingContext, null, null));
        context.putAttribute(GatewayRequestHandler.HIT_TARGET_ATTRIBUTE, target);
        return context;
    }

    private static UsageAccounting usage() {
        NormalizedUsage normalized = new NormalizedUsage(5L, "0.5", "USD", "v1",
                List.of(new NormalizedUsageDetail("output", 2L, "1M_TOKENS", "0.5", "4.00000000")),
                "TOKEN", "PURE_TOKEN", "rule-a");
        return UsageAccounting.of(null, null, null, null, normalized);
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

    private static final class StubTemplate extends AbstractGatewayRequestTemplate {

        private StubTemplate(KafkaPublisher publisher, BillingStatsStore store) {
            super(null, null, publisher, "knot.gateway.traffic", store);
        }

        private void emit(GatewayRequestContext context, UsageAccounting usage) {
            publishTraffic(context, null, usage, null, null);
        }

        private void emit(GatewayRequestContext context, UsageAccounting usage, Throwable error) {
            publishTraffic(context, null, usage, null, error);
        }

        @Override
        protected ResolvedRouting resolveRouting(GatewayRequestContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected reactor.core.publisher.Mono<ProxyResult> proxy(GatewayRequestContext context,
                                                                 GatewayExchange exchange) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected Object applyUsageAccounting(GatewayRequestContext context, GatewayExchange exchange) {
            throw new UnsupportedOperationException();
        }
    }
}

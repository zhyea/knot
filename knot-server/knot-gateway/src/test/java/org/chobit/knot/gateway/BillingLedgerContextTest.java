package org.chobit.knot.gateway;

import org.chobit.knot.gateway.async.AsyncTaskCompletion;
import org.chobit.knot.gateway.billing.BillingStatsFlushRunner;
import org.chobit.knot.gateway.billing.BillingStatsStore;
import org.chobit.knot.gateway.kafka.msg.Msg;
import org.chobit.knot.gateway.runtime.AbstractGatewayRequestTemplate;
import org.chobit.knot.gateway.runtime.GatewayRequestHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 计费小时聚合开启时的上下文装配冒烟：{@code knot.billing.ledger.enabled=true} 时必须真正装配
 * 内存桶存储 / 死信写入器 / flusher，且两个事件出口（同步模板、异步终态）注入的是同一个 store。
 * 关闭态（默认）由 {@link GatewayContextTest} 覆盖：条件装配关闭时 {@code @Nullable} 注入为 {@code null}。
 */
@SpringBootTest(properties = {
        "knot.billing.ledger.enabled=true",
        "knot.billing.ledger.flush-interval-ms=600000",
        "knot.billing.ledger.dead-letter-path=target/billing-stats-dlq-context-test.jsonl"
})
@ActiveProfiles("local")
class BillingLedgerContextTest {

    @Test
    @DisplayName("装配：开启聚合后 store 进容器并注入同步模板与异步终态两个出口，flusher 已启动")
    void ledgerBeansAreWiredIntoBothEventExits(@Autowired ApplicationContext context) throws Exception {
        BillingStatsStore store = context.getBean(BillingStatsStore.class);
        assertNotNull(store, "BillingStatsStore 未进容器");
        assertTrue(store.instanceId().startsWith(Msg.NODE_ID + "-"),
                "实例标识必须是 <nodeId>-<bootEpoch>：" + store.instanceId());

        BillingStatsFlushRunner runner = context.getBean(BillingStatsFlushRunner.class);
        assertNotNull(runner, "BillingStatsFlushRunner 未进容器");
        assertTrue(runner.isRunning(), "SmartLifecycle 启动后 flusher 应处于运行态");

        GatewayRequestHandler handler = context.getBean(GatewayRequestHandler.class);
        Field templateStore = AbstractGatewayRequestTemplate.class.getDeclaredField("billingStatsStore");
        templateStore.setAccessible(true);
        assertSame(store, templateStore.get(handler),
                "同步模板出口注入的 store 与容器 bean 不一致或为 null（只开聚合、关 Kafka 时整条链路会静默不记账）");

        AsyncTaskCompletion completion = context.getBean(AsyncTaskCompletion.class);
        Field asyncStore = AsyncTaskCompletion.class.getDeclaredField("billingStatsStore");
        asyncStore.setAccessible(true);
        assertSame(store, asyncStore.get(completion),
                "异步终态出口注入的 store 与容器 bean 不一致或为 null");
    }
}

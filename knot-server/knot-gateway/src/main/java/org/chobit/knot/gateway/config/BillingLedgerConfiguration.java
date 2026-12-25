package org.chobit.knot.gateway.config;

import lombok.extern.slf4j.Slf4j;
import org.chobit.knot.gateway.billing.BillingStatsDeadLetterWriter;
import org.chobit.knot.gateway.billing.BillingStatsFlushRunner;
import org.chobit.knot.gateway.billing.BillingStatsStore;
import org.chobit.knot.gateway.kafka.msg.Msg;
import org.chobit.knot.svc.service.BillingStatsService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 计费小时聚合装配：只有 {@code knot.billing.ledger.enabled=true} 时才创建内存桶存储、死信写入器与 flusher；
 * 关闭时不装配任何 bean，{@code AbstractGatewayRequestTemplate} / {@code AsyncTaskCompletion} 的注入点保持 {@code null}。
 * 本开关与 {@code kafka.enabled} 相互独立，可同时开启（事件与聚合同源）或只开其中之一。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(BillingLedgerProperties.class)
@ConditionalOnProperty(name = "knot.billing.ledger.enabled", havingValue = "true")
public class BillingLedgerConfiguration {

    /**
     * 内存聚合桶存储：实例标识 {@code <nodeId>-<bootEpoch>} 进聚合行唯一键，
     * 多实例 / 重启各写各的绝对快照，互不覆盖。
     */
    @Bean
    public BillingStatsStore billingStatsStore(BillingLedgerProperties properties) {
        String bootEpoch = Long.toString(System.currentTimeMillis(), 36);
        String instanceId = Msg.NODE_ID + "-" + bootEpoch;
        log.info("Billing hourly ledger store created: instanceId={}, bucketRetentionHours={}",
                instanceId, properties.getBucketRetentionHours());
        return new BillingStatsStore(instanceId, properties.getBucketRetentionHours());
    }

    /**
     * 停机快照死信写入器（JSONL）。
     */
    @Bean
    public BillingStatsDeadLetterWriter billingStatsDeadLetterWriter(BillingLedgerProperties properties) {
        return new BillingStatsDeadLetterWriter(properties.getDeadLetterPath());
    }

    /**
     * 定时 flush 线程（SmartLifecycle）：启动后首拍重放死信，随后每拍刷 dirty 桶、清理超窗已落库桶；
     * 停机时做最终 flush，仍失败写死信。
     */
    @Bean
    public BillingStatsFlushRunner billingStatsFlushRunner(BillingStatsStore billingStatsStore,
                                                           BillingStatsService billingStatsService,
                                                           BillingStatsDeadLetterWriter billingStatsDeadLetterWriter,
                                                           BillingLedgerProperties properties) {
        return new BillingStatsFlushRunner(billingStatsStore, billingStatsService,
                billingStatsDeadLetterWriter, properties);
    }
}

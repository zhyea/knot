package org.chobit.knot.gateway.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 计费小时聚合落库配置（{@code knot.billing.ledger.*}）。
 * 开关独立于 {@code kafka.enabled}：轻量部署（无 Kafka）设 {@code enabled=true}，企业版默认关闭走 Kafka + 数仓。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "knot.billing.ledger")
public class BillingLedgerProperties {

    /**
     * 总开关；{@code false} 时不装配聚合 / flusher / 死信的任何 bean。
     */
    private boolean enabled = false;

    /**
     * flusher 拍间隔（毫秒）：决定统计延迟与崩溃丢窗上界。
     */
    private long flushIntervalMs = 30_000L;

    /**
     * 单条多行 upsert 语句最多携带的桶数（header 行数；明细行数随桶内明细数）。
     */
    private int batchSize = 500;

    /**
     * 单批写入失败后的最大重试次数（不含首次尝试），指数退避。
     */
    private int retryTimes = 3;

    /**
     * 重试退避初值（毫秒），每次翻倍，单次封顶 5000ms。
     */
    private long retryBackoffMs = 200L;

    /**
     * 已落库桶在内存中的保留时长（小时）；只影响清理，未落库的桶不清理。
     */
    private int bucketRetentionHours = 24;

    /**
     * 停机时最终 flush 的时间预算（毫秒）；仍失败则 dirty 桶快照写死信文件。
     */
    private long shutdownTimeoutMs = 10_000L;

    /**
     * 快照死信 JSONL 路径；空白表示停机失败不落盘。
     */
    private String deadLetterPath = "logs/billing-stats-dlq.jsonl";

    /**
     * 启动后是否重放死信文件（{@code true} 时 flusher 线程首拍及后续失败拍重试）。
     */
    private boolean replayEnabled = true;
}

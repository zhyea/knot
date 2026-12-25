package org.chobit.knot.gateway.billing;

import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.extern.slf4j.Slf4j;
import org.chobit.knot.common.util.JsonKit;
import org.chobit.knot.gateway.billing.BillingStatsDeadLetterWriter.Entry;
import org.chobit.knot.gateway.billing.BillingStatsStore.BucketSnapshot;
import org.chobit.knot.gateway.config.BillingLedgerProperties;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;
import org.chobit.knot.svc.service.BillingStatsService;
import org.springframework.context.SmartLifecycle;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 计费小时聚合的单线程 flusher：每 {@code flush-interval-ms} 一拍，把内存里 dirty 桶的绝对值快照分批写入
 * {@code kr_billing_hourly_stats} / {@code kr_billing_hourly_stat_details}（每批一个本地事务）。
 * <ul>
 *   <li>成功：推进对应桶的 {@code flushedVersion}，并清理超窗的已落库桶；</li>
 *   <li>失败：指数退避重试 {@code retry-times} 次，仍失败则桶保持 dirty，内存数据不丢，下一拍以更大的绝对值覆盖同一行；</li>
 *   <li>重放：开启 {@code replay-enabled} 时首拍读取死信文件，分批 upsert，成功后原子重写剔除已确认行；</li>
 *   <li>停机：{@link #stop()} 停掉定时线程后在 {@code shutdown-timeout-ms} 预算内做最终 flush，
 *       仍失败则把剩余 dirty 桶快照写 JSONL 死信；生命周期相位晚于 Web 容器停止收新请求。</li>
 * </ul>
 */
@Slf4j
public class BillingStatsFlushRunner implements SmartLifecycle {

    /** 单次重试退避封顶 */
    static final long RETRY_BACKOFF_CAP_MS = 5_000L;

    /** 摘要日志间隔 */
    private static final long SUMMARY_INTERVAL_MS = 60_000L;

    /**
     * 生命周期相位：低于 Web 服务器的优雅停机相位，确保先停止接收新请求、再做最终 flush。
     */
    private static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 2048;

    private final BillingStatsStore store;
    private final BillingStatsService billingStatsService;
    private final BillingStatsDeadLetterWriter deadLetterWriter;
    private final BillingLedgerProperties properties;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean replayPending = new AtomicBoolean(true);
    private final AtomicLong flushRows = new AtomicLong();
    private final AtomicLong flushFailed = new AtomicLong();
    private final AtomicLong replayed = new AtomicLong();
    private final AtomicLong lastFlushAtMs = new AtomicLong();
    private final AtomicLong lastSummaryAtMs = new AtomicLong();
    private ScheduledExecutorService executor;

    public BillingStatsFlushRunner(BillingStatsStore store,
                                   BillingStatsService billingStatsService,
                                   BillingStatsDeadLetterWriter deadLetterWriter,
                                   BillingLedgerProperties properties) {
        this.store = store;
        this.billingStatsService = billingStatsService;
        this.deadLetterWriter = deadLetterWriter;
        this.properties = properties;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        replayPending.set(properties.isReplayEnabled());
        log.info("Billing hourly ledger enabled: instanceId={}, flushIntervalMs={}, batchSize={}, "
                        + "retryTimes={}, bucketRetentionHours={}, deadLetterPath={}, replayEnabled={}",
                store.instanceId(), properties.getFlushIntervalMs(), properties.getBatchSize(),
                properties.getRetryTimes(), store.bucketRetentionHours(),
                properties.getDeadLetterPath(), properties.isReplayEnabled());
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "billing-stats-flusher");
            thread.setDaemon(true);
            return thread;
        });
        long interval = Math.max(1L, properties.getFlushIntervalMs());
        // 首拍立即执行（在 flusher 线程上重放死信，不阻塞应用启动）
        executor.scheduleWithFixedDelay(this::tick, 0L, interval, TimeUnit.MILLISECONDS);
    }

    @Override
    public void stop() {
        running.set(false);
        long deadline = System.currentTimeMillis() + Math.max(0L, properties.getShutdownTimeoutMs());
        if (executor != null) {
            executor.shutdownNow();
            long waitMs = Math.max(0L, deadline - System.currentTimeMillis());
            try {
                if (!executor.awaitTermination(waitMs, TimeUnit.MILLISECONDS)) {
                    log.warn("Billing stats flusher thread did not terminate within {} ms", waitMs);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        boolean drained = flushDirty(deadline);
        if (!drained) {
            writeDeadLetters(store.dirtySnapshots());
        }
        log.info("Billing stats flusher stopped: drained={}, flushRows={}, flushFailed={}, buckets={}, dirtyBuckets={}",
                drained, flushRows.get(), flushFailed.get(), store.bucketCount(), store.dirtyBucketCount());
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    /**
     * 定时拍：重放待办 → 刷 dirty 桶 → 清理超窗已落库桶；单拍异常不终止后续拍。
     */
    private void tick() {
        if (!running.get()) {
            return;
        }
        try {
            if (properties.isReplayEnabled() && replayPending.get()) {
                replayDeadLetters();
            }
            flushDirty(Long.MAX_VALUE);
            store.evictExpired(LocalDateTime.now());
            logSummaryIfDue();
        } catch (RuntimeException e) {
            log.error("Billing stats flush tick failed", e);
        }
    }

    /**
     * 把当前所有 dirty 桶快照分批写入；返回是否全部批次都成功。
     *
     * @param deadlineMs 本拍写重试截止时刻（{@link Long#MAX_VALUE} 表示不设截止）
     */
    boolean flushDirty(long deadlineMs) {
        List<BucketSnapshot> snapshots = store.dirtySnapshots();
        if (snapshots.isEmpty()) {
            lastFlushAtMs.set(System.currentTimeMillis());
            return true;
        }
        boolean allOk = true;
        int batchSize = Math.max(1, properties.getBatchSize());
        for (int from = 0; from < snapshots.size(); from += batchSize) {
            List<BucketSnapshot> chunk = snapshots.subList(from, Math.min(snapshots.size(), from + batchSize));
            List<BillingStatRowDto> stats = new ArrayList<>(chunk.size());
            List<BillingStatDetailRowDto> details = new ArrayList<>();
            for (BucketSnapshot snapshot : chunk) {
                stats.add(snapshot.stat());
                details.addAll(snapshot.details());
            }
            if (!writeBatch(stats, details, deadlineMs)) {
                allOk = false;
                break;
            }
            for (BucketSnapshot snapshot : chunk) {
                store.markFlushed(snapshot);
            }
            flushRows.addAndGet(stats.size() + details.size());
        }
        lastFlushAtMs.set(System.currentTimeMillis());
        return allOk;
    }

    /**
     * 一批快照写入（含重试）。失败只记日志返回 {@code false}，不抛异常；桶保持 dirty。
     */
    private boolean writeBatch(List<BillingStatRowDto> stats,
                               List<BillingStatDetailRowDto> details,
                               long deadlineMs) {
        int maxRetries = Math.max(0, properties.getRetryTimes());
        long backoffBase = Math.max(0L, properties.getRetryBackoffMs());
        for (int attempt = 0; ; attempt++) {
            try {
                billingStatsService.upsertBatch(stats, details);
                return true;
            } catch (RuntimeException e) {
                if (attempt >= maxRetries || System.currentTimeMillis() >= deadlineMs) {
                    long failed = flushFailed.incrementAndGet();
                    log.warn("Billing stats batch write failed after {} attempt(s): buckets={}, detailRows={}, flushFailed={}",
                            attempt + 1, stats.size(), details.size(), failed, e);
                    return false;
                }
                long backoff = Math.min(RETRY_BACKOFF_CAP_MS, backoffBase << Math.min(attempt, 10));
                if (!sleepQuietly(backoff)) {
                    long failed = flushFailed.incrementAndGet();
                    log.warn("Billing stats batch retry interrupted: buckets={}, flushFailed={}",
                            stats.size(), failed);
                    return false;
                }
            }
        }
    }

    /**
     * 重放死信文件：按 {@code batch-size} 个桶一批 upsert，成功的行从文件剔除；失败保留未确认行并等待下一拍。
     *
     * @return 是否全部重放完成（或没有待重放内容）
     */
    boolean replayDeadLetters() {
        if (!deadLetterWriter.enabled()) {
            replayPending.set(false);
            return true;
        }
        List<String> lines;
        try {
            lines = deadLetterWriter.readLines();
        } catch (RuntimeException e) {
            log.warn("Billing stats dead-letter read failed, will retry next tick", e);
            replayPending.set(true);
            return false;
        }
        if (lines.isEmpty()) {
            replayPending.set(false);
            return true;
        }
        int batchSize = Math.max(1, properties.getBatchSize());
        List<String> remaining = new ArrayList<>();
        List<Entry> batch = new ArrayList<>();
        List<String> batchLines = new ArrayList<>();
        int confirmed = 0;
        boolean failed = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Entry entry = parseEntry(line);
            if (entry == null) {
                log.error("Billing stats dead-letter line is not parsable, kept in file: {}", line);
                remaining.add(line);
                continue;
            }
            batch.add(entry);
            batchLines.add(line);
            if (batch.size() >= batchSize) {
                if (replayBatch(batch)) {
                    confirmed += batch.size();
                    batch.clear();
                    batchLines.clear();
                } else {
                    failed = true;
                    remaining.addAll(batchLines);
                    remaining.addAll(lines.subList(i + 1, lines.size()));
                    break;
                }
            }
        }
        if (!failed && !batch.isEmpty()) {
            if (replayBatch(batch)) {
                confirmed += batch.size();
                batch.clear();
                batchLines.clear();
            } else {
                failed = true;
                remaining.addAll(batchLines);
            }
        }
        if (confirmed > 0) {
            if (!deadLetterWriter.rewrite(remaining)) {
                log.error("Billing stats dead-letter confirmed {} bucket(s) but rewrite failed; "
                        + "remaining file will replay idempotently next time", confirmed);
            }
            replayed.addAndGet(confirmed);
            log.info("Replayed {} billing stats dead-letter bucket(s), remaining lines={}",
                    confirmed, remaining.size());
        }
        replayPending.set(failed);
        return !failed;
    }

    private boolean replayBatch(List<Entry> entries) {
        List<BillingStatRowDto> stats = new ArrayList<>(entries.size());
        List<BillingStatDetailRowDto> details = new ArrayList<>();
        for (Entry entry : entries) {
            stats.add(entry.stat());
            if (entry.details() != null) {
                details.addAll(entry.details());
            }
        }
        return writeBatch(stats, details, Long.MAX_VALUE);
    }

    private void writeDeadLetters(List<BucketSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return;
        }
        List<Entry> entries = new ArrayList<>(snapshots.size());
        for (BucketSnapshot snapshot : snapshots) {
            entries.add(new Entry(snapshot.stat(), snapshot.details()));
        }
        if (deadLetterWriter.append(entries)) {
            log.error("Billing stats final flush failed; wrote {} dirty bucket(s) to dead letter {}",
                    entries.size(), properties.getDeadLetterPath());
        } else {
            log.error("Billing stats final flush failed and dead-letter write failed; {} dirty bucket(s) lost",
                    entries.size());
        }
    }

    private static Entry parseEntry(String line) {
        try {
            Entry entry = JsonKit.fromJsonOrThrow(line, Entry.class);
            return entry == null || entry.stat() == null ? null : entry;
        } catch (JsonProcessingException | RuntimeException e) {
            return null;
        }
    }

    private void logSummaryIfDue() {
        long now = System.currentTimeMillis();
        long last = lastSummaryAtMs.get();
        if (now - last < SUMMARY_INTERVAL_MS) {
            return;
        }
        lastSummaryAtMs.set(now);
        log.info("Billing stats summary: buckets={}, dirtyBuckets={}, recorded={}, staleRecords={}, "
                        + "evictedBuckets={}, flushRows={}, flushFailed={}, replayed={}, lastFlushAtMs={}",
                store.bucketCount(), store.dirtyBucketCount(), store.recorded(), store.staleRecords(),
                store.evictedBuckets(), flushRows.get(), flushFailed.get(), replayed.get(), lastFlushAtMs.get());
    }

    /**
     * 可中断退避等待。
     *
     * @return {@code true} 正常等完；{@code false} 被中断（已恢复中断位）
     */
    private static boolean sleepQuietly(long millis) {
        if (millis <= 0) {
            return true;
        }
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public long flushRows() {
        return flushRows.get();
    }

    public long flushFailed() {
        return flushFailed.get();
    }

    public long replayed() {
        return replayed.get();
    }

    public long lastFlushAtMs() {
        return lastFlushAtMs.get();
    }
}

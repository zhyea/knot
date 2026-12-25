package org.chobit.knot.gateway.billing;

import org.chobit.knot.gateway.billing.BillingStatsDeadLetterWriter.Entry;
import org.chobit.knot.gateway.config.BillingLedgerProperties;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;
import org.chobit.knot.svc.service.BillingStatsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.SmartLifecycle;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.chobit.knot.gateway.billing.BillingTestFixture.detail;
import static org.chobit.knot.gateway.billing.BillingTestFixture.message;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BillingStatsFlushRunner}：只取 dirty 桶、写绝对值快照、成功后推进 flushedVersion、
 * 失败保留 dirty 并指数退避重试、下一拍以更大绝对值覆盖同一行、按 batch-size 分批、
 * 停机最终 flush 失败落死信、重放走 upsert 并剔除已确认行、不可解析行保留。
 */
class BillingStatsFlushRunnerTest {

    private static final String INSTANCE = "node-a-boot1";

    @TempDir
    Path tempDir;

    @Test
    void flushesDirtyBucketAsAbsoluteSnapshotAndMarksFlushed() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        recordCurrentHour(store, "rule-a", "gpt-4o", "0.30", 10L);
        recordCurrentHour(store, "rule-a", "gpt-4o", "0.20", 5L);
        RecordingService service = new RecordingService();
        BillingStatsFlushRunner runner = runner(store, service, new BillingLedgerProperties());

        assertTrue(runner.flushDirty(Long.MAX_VALUE));

        assertEquals(1, service.statsBatches.size());
        BillingStatRowDto stat = service.statsBatches.get(0).get(0);
        assertEquals(INSTANCE, stat.instanceId());
        assertEquals("rule-a", stat.ruleCode());
        assertEquals(2L, stat.requestCount());
        assertEquals(15L, stat.totalTokens());
        assertEquals(new BigDecimal("0.50"), stat.totalCost());
        assertEquals(1, service.detailBatches.get(0).size());
        assertEquals(0, store.dirtyBucketCount(), "成功后推进 flushedVersion");
        assertEquals(2L, runner.flushRows(), "header 1 行 + 明细 1 行");
        assertTrue(runner.lastFlushAtMs() > 0);
    }

    @Test
    void failedFlushKeepsBucketDirtyAndRetriesThenSucceeds() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        recordCurrentHour(store, "rule-a", "gpt-4o", "0.30", 10L);
        RecordingService service = new RecordingService();
        service.failNext(2);
        BillingLedgerProperties properties = new BillingLedgerProperties();
        properties.setRetryTimes(3);
        properties.setRetryBackoffMs(1);
        BillingStatsFlushRunner runner = runner(store, service, properties);

        assertTrue(runner.flushDirty(Long.MAX_VALUE));

        assertEquals(3, service.attempts, "首次 + 2 次重试后成功");
        assertEquals(0, store.dirtyBucketCount());
        assertEquals(0L, runner.flushFailed());
        assertEquals(1, service.statsBatches.size());
    }

    @Test
    void permanentFailureKeepsDirtyAndNextTickWritesLargerAbsoluteValue() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        recordCurrentHour(store, "rule-a", "gpt-4o", "0.30", 10L);
        RecordingService service = new RecordingService();
        service.failNext(100);
        BillingLedgerProperties properties = new BillingLedgerProperties();
        properties.setRetryTimes(1);
        properties.setRetryBackoffMs(1);
        BillingStatsFlushRunner runner = runner(store, service, properties);

        assertFalse(runner.flushDirty(Long.MAX_VALUE), "本拍重试用尽仍失败");
        assertEquals(2, service.attempts, "首次 + retry-times=1");
        assertEquals(1, store.dirtyBucketCount(), "失败后内存快照保留");
        assertEquals(1L, runner.flushFailed());

        // 下一拍：恢复写库，且桶内已继续累加 → 写的是更大的绝对值，不是增量
        service.failNext(0);
        recordCurrentHour(store, "rule-a", "gpt-4o", "0.20", 5L);
        assertTrue(runner.flushDirty(Long.MAX_VALUE));

        assertEquals(1, service.statsBatches.size());
        BillingStatRowDto written = service.statsBatches.get(0).get(0);
        assertEquals(2L, written.requestCount(), "覆盖的是累计值");
        assertEquals(15L, written.totalTokens());
        assertEquals(new BigDecimal("0.50"), written.totalCost());
        assertEquals(0, store.dirtyBucketCount());
    }

    @Test
    void batchSizeSplitsBucketsAcrossStatements() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        for (int i = 0; i < 5; i++) {
            recordCurrentHour(store, "rule-a", "model-" + i, "0.10", 1L);
        }
        RecordingService service = new RecordingService();
        BillingLedgerProperties properties = new BillingLedgerProperties();
        properties.setBatchSize(2);
        BillingStatsFlushRunner runner = runner(store, service, properties);

        assertTrue(runner.flushDirty(Long.MAX_VALUE));

        assertEquals(3, service.statsBatches.size(), "5 个桶按 batch-size=2 分 3 批");
        assertEquals(2, service.statsBatches.get(0).size());
        assertEquals(2, service.statsBatches.get(1).size());
        assertEquals(1, service.statsBatches.get(2).size());
        assertEquals(10L, runner.flushRows(), "5 header + 5 明细");
    }

    @Test
    void dirtyBucketNotEvictedUntilFlushed() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        recordCurrentHour(store, "rule-a", "gpt-4o", "0.30", 10L);
        LocalDateTime farFuture = LocalDateTime.now().plusHours(30);
        assertEquals(0, store.evictExpired(farFuture), "未落库桶不清理");
        assertEquals(1, store.bucketCount());
    }

    @Test
    void stopFinalFlushFailureWritesDeadLetterAndReplayRestoresOriginalInstance() throws Exception {
        Path dlq = tempDir.resolve("billing-stats-dlq.jsonl");
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        recordCurrentHour(store, "rule-a", "gpt-4o", "0.30", 10L);
        RecordingService failing = new RecordingService();
        failing.failNext(100);
        BillingLedgerProperties properties = new BillingLedgerProperties();
        properties.setRetryTimes(0);
        properties.setShutdownTimeoutMs(100);
        properties.setDeadLetterPath(dlq.toString());
        BillingStatsFlushRunner stopped = new BillingStatsFlushRunner(store, failing,
                new BillingStatsDeadLetterWriter(dlq.toString()), properties);

        stopped.stop();

        assertEquals(1, Files.readAllLines(dlq, StandardCharsets.UTF_8).size(), "最终 flush 失败落 1 条死信");
        assertEquals(1L, stopped.flushFailed());

        // 新进程启动重放：旧 instance_id 原样写回，成功后文件剔除已确认行
        RecordingService recovered = new RecordingService();
        BillingLedgerProperties replayProps = new BillingLedgerProperties();
        replayProps.setDeadLetterPath(dlq.toString());
        BillingStatsFlushRunner replayer = new BillingStatsFlushRunner(
                new BillingStatsStore("node-b-boot2", 24), recovered,
                new BillingStatsDeadLetterWriter(dlq.toString()), replayProps);

        assertTrue(replayer.replayDeadLetters());

        assertEquals(1, recovered.statsBatches.size());
        BillingStatRowDto replayed = recovered.statsBatches.get(0).get(0);
        assertEquals(INSTANCE, replayed.instanceId(), "死信保留原实例标识");
        assertEquals("rule-a", replayed.ruleCode());
        assertEquals(1L, replayed.requestCount());
        assertEquals(new BigDecimal("0.30"), replayed.totalCost());
        assertEquals(1, replayer.replayed());
        assertTrue(Files.readAllLines(dlq, StandardCharsets.UTF_8).isEmpty(), "确认行已剔除");
    }

    @Test
    void replayFailureKeepsDeadLetterLinesForNextAttempt() throws Exception {
        Path dlq = tempDir.resolve("replay-fail.jsonl");
        BillingStatsDeadLetterWriter writer = new BillingStatsDeadLetterWriter(dlq.toString());
        LocalDateTime bucket = LocalDateTime.of(2026, 12, 25, 10, 0);
        writer.append(List.of(new Entry(
                new BillingStatRowDto(bucket, INSTANCE, "rule-a", "pa-1", "gpt-4o", "USD",
                        1, 10, new BigDecimal("0.30")),
                List.of(new BillingStatDetailRowDto(bucket, INSTANCE, "rule-a", "pa-1", "gpt-4o", "USD",
                        "output", "1M_TOKENS", 10, new BigDecimal("0.30"))))));
        RecordingService failing = new RecordingService();
        failing.failNext(100);
        BillingLedgerProperties properties = new BillingLedgerProperties();
        properties.setRetryTimes(0);
        properties.setDeadLetterPath(dlq.toString());
        BillingStatsFlushRunner runner = new BillingStatsFlushRunner(
                new BillingStatsStore(INSTANCE, 24), failing, writer, properties);

        assertFalse(runner.replayDeadLetters());

        assertEquals(1, writer.readLines().size(), "重放失败保留死信行");
        assertEquals(0L, runner.replayed());
    }

    @Test
    void replayKeepsUnparsableLinesAndConfirmsValidOnes() throws Exception {
        Path dlq = tempDir.resolve("mixed.jsonl");
        BillingStatsDeadLetterWriter writer = new BillingStatsDeadLetterWriter(dlq.toString());
        LocalDateTime bucket = LocalDateTime.of(2026, 12, 25, 10, 0);
        writer.append(List.of(new Entry(
                new BillingStatRowDto(bucket, INSTANCE, "rule-a", "pa-1", "gpt-4o", "USD",
                        1, 10, new BigDecimal("0.30")),
                List.of())));
        Files.writeString(dlq, "not-json\n", StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);
        RecordingService service = new RecordingService();
        BillingStatsFlushRunner runner = new BillingStatsFlushRunner(
                new BillingStatsStore(INSTANCE, 24), service, writer, new BillingLedgerProperties());

        assertTrue(runner.replayDeadLetters());

        assertEquals(1, service.statsBatches.size(), "有效行已重放");
        List<String> remaining = writer.readLines();
        assertEquals(List.of("not-json"), remaining, "不可解析行保留在文件里，不静默丢弃");
    }

    @Test
    void lifecyclePhaseStopsAfterWebServer() {
        BillingStatsFlushRunner runner = runner(new BillingStatsStore(INSTANCE, 24), new RecordingService(),
                new BillingLedgerProperties());

        assertTrue(runner.getPhase() < SmartLifecycle.DEFAULT_PHASE);
        assertFalse(runner.isRunning());
    }

    private BillingStatsFlushRunner runner(BillingStatsStore store, RecordingService service,
                                           BillingLedgerProperties properties) {
        properties.setDeadLetterPath(tempDir.resolve("runner-dlq.jsonl").toString());
        return new BillingStatsFlushRunner(store, service,
                new BillingStatsDeadLetterWriter(properties.getDeadLetterPath()), properties);
    }

    private static void recordCurrentHour(BillingStatsStore store, String ruleCode, String modelCode,
                                          String totalCost, long totalTokens) {
        String finishedAt = ZonedDateTime.of(LocalDateTime.now().truncatedTo(ChronoUnit.HOURS),
                ZoneId.systemDefault()).toOffsetDateTime().toString();
        store.record(message(finishedAt, ruleCode, "pa-1", modelCode, "USD", totalTokens, totalCost,
                List.of(detail("output", totalTokens, "1M_TOKENS", totalCost, "1"))));
    }

    /**
     * 服务替身：继承具体类（JDK 25 下不 mock 具体类），记录每批入参并按计划失败。
     */
    private static final class RecordingService extends BillingStatsService {

        private final List<List<BillingStatRowDto>> statsBatches = new ArrayList<>();
        private final List<List<BillingStatDetailRowDto>> detailBatches = new ArrayList<>();
        private int attempts;
        private int remainingFailures;

        private RecordingService() {
            super(null, null);
        }

        private void failNext(int count) {
            this.remainingFailures = count;
        }

        @Override
        public void upsertBatch(List<BillingStatRowDto> stats, List<BillingStatDetailRowDto> details) {
            attempts++;
            if (remainingFailures > 0) {
                remainingFailures--;
                throw new IllegalStateException("db down");
            }
            statsBatches.add(List.copyOf(stats));
            detailBatches.add(details == null ? List.of() : List.copyOf(details));
        }
    }
}

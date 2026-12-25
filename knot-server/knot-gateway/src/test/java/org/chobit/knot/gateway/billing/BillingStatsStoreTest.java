package org.chobit.knot.gateway.billing;

import org.chobit.knot.gateway.billing.BillingStatsStore.BucketSnapshot;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.chobit.knot.gateway.billing.BillingTestFixture.detail;
import static org.chobit.knot.gateway.billing.BillingTestFixture.message;
import static org.chobit.knot.gateway.billing.BillingTestFixture.messageWithBilling;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BillingStatsStore}：同桶累加、分桶维度、版本与 dirty/flushed 推进、超窗清理只清已落库桶、
 * 异常时钟折叠当前小时、并发累加不丢。
 */
class BillingStatsStoreTest {

    private static final String INSTANCE = "node-a-boot1";

    @Test
    void accumulatesSameBucketAcrossRequestsIncludingDetails() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        String finishedAt = finishedAt(LocalDateTime.now().truncatedTo(ChronoUnit.HOURS));

        store.record(message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 10L, "0.30",
                List.of(detail("output", 4L, "1M_TOKENS", "0.20", "4.0"),
                        detail("image", 1L, "PER_IMAGE", "0.10", "0.1"))));
        store.record(message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 5L, "0.20",
                List.of(detail("output", 2L, "1M_TOKENS", "0.20", "4.0"))));

        assertEquals(1, store.bucketCount());
        assertEquals(1, store.dirtyBucketCount());
        assertEquals(2L, store.recorded());
        List<BucketSnapshot> snapshots = store.dirtySnapshots();
        assertEquals(1, snapshots.size());
        BillingStatRowDto stat = snapshots.get(0).stat();
        assertEquals(LocalDateTime.now().truncatedTo(ChronoUnit.HOURS), stat.bucketHour());
        assertEquals(INSTANCE, stat.instanceId());
        assertEquals("rule-a", stat.ruleCode());
        assertEquals("pa-1", stat.providerAccountCode());
        assertEquals("gpt-4o", stat.modelCode());
        assertEquals("USD", stat.currency());
        assertEquals(2L, stat.requestCount());
        assertEquals(15L, stat.totalTokens());
        assertEquals(new BigDecimal("0.50"), stat.totalCost());
        List<BillingStatDetailRowDto> details = snapshots.get(0).details();
        assertEquals(2, details.size(), "按 (type, unit) 合并明细");
        BillingStatDetailRowDto output = details.stream().filter(d -> "output".equals(d.type())).findFirst().orElseThrow();
        assertEquals("1M_TOKENS", output.unit());
        assertEquals(6L, output.quantity());
        assertEquals(new BigDecimal("0.40"), output.cost());
        assertEquals(INSTANCE, output.instanceId());
        BillingStatDetailRowDto image = details.stream().filter(d -> "image".equals(d.type())).findFirst().orElseThrow();
        assertEquals(1L, image.quantity());
        assertEquals(new BigDecimal("0.10"), image.cost());
    }

    @Test
    void separateBucketsByHourRuleAccountModelAndCurrency() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        LocalDateTime hour = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);
        String nowHour = finishedAt(hour);
        String prevHour = finishedAt(hour.minusHours(1));

        store.record(message(nowHour, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of()));
        store.record(message(nowHour, "rule-b", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of()));
        store.record(message(nowHour, "rule-a", "pa-2", "gpt-4o", "USD", 1L, "0.1", List.of()));
        store.record(message(nowHour, "rule-a", "pa-1", "gpt-4o-mini", "USD", 1L, "0.1", List.of()));
        store.record(message(nowHour, "rule-a", "pa-1", "gpt-4o", "CNY", 1L, "0.1", List.of()));
        store.record(message(prevHour, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of()));

        assertEquals(6, store.bucketCount(), "小时 / 路由 / 供应商账户 / 模型 / 币种 各维分桶");
        assertEquals(6, store.dirtySnapshots().size());
    }

    @Test
    void markFlushedOnlyAdvancesToSnapshotVersion() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        String finishedAt = finishedAt(LocalDateTime.now().truncatedTo(ChronoUnit.HOURS));
        store.record(message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of()));
        BucketSnapshot first = store.dirtySnapshots().get(0);

        store.markFlushed(first);
        assertEquals(0, store.dirtyBucketCount(), "已落库后不再 dirty");

        store.record(message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of()));
        assertEquals(1, store.dirtyBucketCount(), "新累加使桶重新 dirty");
        BucketSnapshot second = store.dirtySnapshots().get(0);
        assertEquals(second.stat().requestCount(), 2L);
        assertTrue(second.version() > first.version());

        store.markFlushed(first);
        assertEquals(1, store.dirtyBucketCount(), "旧快照不能把更新后的桶标成已落库");
        assertEquals(2L, store.dirtySnapshots().get(0).stat().requestCount());
    }

    @Test
    void evictsOnlyExpiredFlushedBuckets() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        LocalDateTime now = LocalDateTime.now();
        String finishedAt = finishedAt(now.truncatedTo(ChronoUnit.HOURS));
        store.record(message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of()));

        assertEquals(0, store.evictExpired(now.plusHours(30)), "未落库的 dirty 桶绝不清理");
        assertEquals(1, store.bucketCount());

        store.markFlushed(store.dirtySnapshots().get(0));
        assertEquals(0, store.evictExpired(now.plusHours(1)), "保留窗内不清");
        assertEquals(1, store.evictExpired(now.plusHours(30)), "已落库且超窗才清理");
        assertEquals(0, store.bucketCount());
        assertEquals(1L, store.evictedBuckets());
    }

    @Test
    void staleSampleIsFoldedIntoCurrentHourBucket() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        LocalDateTime currentHour = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);
        String twoDaysAgo = finishedAt(currentHour.minusHours(50));

        store.record(message(twoDaysAgo, "rule-a", "pa-1", "gpt-4o", "USD", 3L, "0.3", List.of()));

        assertEquals(1L, store.recorded());
        assertEquals(1L, store.staleRecords());
        assertEquals(1, store.bucketCount());
        assertEquals(currentHour, store.dirtySnapshots().get(0).stat().bucketHour(),
                "极老事件归入当前小时桶，不重建旧桶");
    }

    @Test
    void messageWithoutBillingIsNotRecorded() {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);

        store.record(messageWithBilling(null, null, null));

        assertEquals(0L, store.recorded());
        assertEquals(0, store.bucketCount());
        assertTrue(store.dirtySnapshots().isEmpty());
    }

    @Test
    void concurrentRecordsDoNotLoseAccumulation() throws Exception {
        BillingStatsStore store = new BillingStatsStore(INSTANCE, 24);
        String finishedAt = finishedAt(LocalDateTime.now().truncatedTo(ChronoUnit.HOURS));
        int threads = 8;
        int perThread = 250;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < perThread; i++) {
                    store.record(message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1",
                            List.of(detail("output", 1L, "1M_TOKENS", "0.05", "1"))));
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals((long) threads * perThread, store.recorded());
        BucketSnapshot snapshot = store.dirtySnapshots().get(0);
        assertEquals((long) threads * perThread, snapshot.stat().requestCount());
        assertEquals((long) threads * perThread, snapshot.stat().totalTokens());
        assertEquals(new BigDecimal("200.0"), snapshot.stat().totalCost());
        assertEquals(1, snapshot.details().size());
        assertEquals((long) threads * perThread, snapshot.details().get(0).quantity());
        assertFalse(snapshot.details().isEmpty());
    }

    private static String finishedAt(LocalDateTime local) {
        return ZonedDateTime.of(local, ZoneId.systemDefault()).toOffsetDateTime().toString();
    }
}

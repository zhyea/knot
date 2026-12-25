package org.chobit.knot.gateway.billing;

import lombok.extern.slf4j.Slf4j;
import org.chobit.knot.gateway.kafka.msg.GatewayTrafficMsgDto;
import org.chobit.knot.svc.dto.billing.BillingSampleDetailDto;
import org.chobit.knot.svc.dto.billing.BillingSampleDto;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 计费小时聚合的内存桶存储：{@code ConcurrentHashMap<BucketKey, BucketAccumulator>}，
 * 请求线程只做「投影 + 命中桶内 O(1) 累加」，无队列、无 IO、不等待数据库。
 * <ul>
 *   <li>桶键 = 小时桶 × 路由规则 × 供应商账户 × 模型 × 币种（{@code instanceId} 在生成快照行时带入）。</li>
 *   <li>每桶一把锁（{@code synchronized} 包住累加与快照）：粒度是桶，热点桶竞争在现实 QPS 下可忽略。</li>
 *   <li>每桶维护 {@code version}（每次累加自增）与 {@code flushedVersion}（已成功落库版本）；
 *       未落库（{@code version > flushedVersion}）的桶绝不清理。</li>
 *   <li>只清理「已成功落库且桶结束时间早于保留窗」的桶；{@code record} 与清理都经
 *       {@code ConcurrentHashMap#compute} 走键级原子操作，不会删掉刚更新的桶。</li>
 *   <li>异常时钟 / 极老事件（{@code bucketHour} 早于保留窗）：归入当前小时桶并计 {@code staleRecords} + WARN，
 *       不重建旧桶（避免以更小绝对值覆盖已落库的旧桶）。</li>
 * </ul>
 */
@Slf4j
public class BillingStatsStore {

    private static final long STALE_LOG_EVERY = 100;

    private final String instanceId;
    private final int bucketRetentionHours;
    private final ConcurrentHashMap<BucketKey, BucketAccumulator> buckets = new ConcurrentHashMap<>();
    private final AtomicLong recorded = new AtomicLong();
    private final AtomicLong staleRecords = new AtomicLong();
    private final AtomicLong evictedBuckets = new AtomicLong();

    /**
     * @param instanceId           实例标识 {@code <nodeId>-<bootEpoch>}，进聚合行唯一键
     * @param bucketRetentionHours 已落库桶的内存保留时长（小时），未落库桶不清理
     */
    public BillingStatsStore(String instanceId, int bucketRetentionHours) {
        this.instanceId = instanceId;
        this.bucketRetentionHours = Math.max(1, bucketRetentionHours);
    }

    /**
     * 记一条终态流量事件：投影无计费视图直接跳过；否则累加到对应小时桶。
     * 任何情况下不向请求链路抛异常。
     */
    public void record(GatewayTrafficMsgDto msg) {
        BillingSampleDto sample = BillingSampleConverter.convert(msg);
        if (sample == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime bucketHour = sample.bucketHour();
        if (bucketHour == null || bucketHour.plusHours(1).isBefore(now.minusHours(bucketRetentionHours))) {
            long total = staleRecords.incrementAndGet();
            if (total == 1 || total % STALE_LOG_EVERY == 0) {
                log.warn("Stale billing sample folded into current hour bucket: bucketHour={}, traceId={}, staleRecords={}",
                        bucketHour, msg.traceId(), total);
            }
            bucketHour = now.truncatedTo(ChronoUnit.HOURS);
        }
        BucketKey key = new BucketKey(bucketHour,
                nvl(sample.ruleCode()), nvl(sample.providerAccountCode()),
                nvl(sample.modelCode()), nvl(sample.currency()));
        buckets.compute(key, (k, existing) -> {
            BucketAccumulator acc = existing == null ? new BucketAccumulator() : existing;
            synchronized (acc) {
                acc.add(sample);
            }
            return acc;
        });
        recorded.incrementAndGet();
    }

    /**
     * 取所有 dirty 桶（{@code version > flushedVersion}）的绝对值快照，供 flusher 写库。
     */
    public List<BucketSnapshot> dirtySnapshots() {
        List<BucketSnapshot> snapshots = new ArrayList<>();
        buckets.forEach((key, acc) -> {
            synchronized (acc) {
                if (acc.version > acc.flushedVersion) {
                    snapshots.add(acc.snapshot(key, instanceId));
                }
            }
        });
        return snapshots;
    }

    /**
     * 标记快照已成功落库；只推进到快照版本，期间新到的累加（使版本更大）仍保持 dirty。
     */
    public void markFlushed(BucketSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        BucketAccumulator acc = buckets.get(snapshot.key());
        if (acc == null) {
            return;
        }
        synchronized (acc) {
            if (snapshot.version() > acc.flushedVersion) {
                acc.flushedVersion = snapshot.version();
            }
        }
    }

    /**
     * 清理「已成功落库且整桶早于保留窗」的桶；未落库的桶无论多久都保留。
     *
     * @return 本次清理的桶数
     */
    public int evictExpired(LocalDateTime now) {
        LocalDateTime cutoff = now.minusHours(bucketRetentionHours);
        AtomicInteger removed = new AtomicInteger();
        for (BucketKey key : buckets.keySet()) {
            if (!key.bucketHour().plusHours(1).isBefore(cutoff)) {
                continue;
            }
            buckets.computeIfPresent(key, (k, acc) -> {
                synchronized (acc) {
                    if (acc.version > acc.flushedVersion) {
                        return acc;
                    }
                }
                removed.incrementAndGet();
                return null;
            });
        }
        int count = removed.get();
        evictedBuckets.addAndGet(count);
        return count;
    }

    public String instanceId() {
        return instanceId;
    }

    public int bucketRetentionHours() {
        return bucketRetentionHours;
    }

    /** 当前内存桶数 */
    public int bucketCount() {
        return buckets.size();
    }

    /** 当前 dirty 桶数（尚未成功落库） */
    public int dirtyBucketCount() {
        int count = 0;
        for (BucketAccumulator acc : buckets.values()) {
            synchronized (acc) {
                if (acc.version > acc.flushedVersion) {
                    count++;
                }
            }
        }
        return count;
    }

    public long recorded() {
        return recorded.get();
    }

    public long staleRecords() {
        return staleRecords.get();
    }

    public long evictedBuckets() {
        return evictedBuckets.get();
    }

    /**
     * 一个桶的绝对值快照：header 行 + 明细行 + 快照时的累加版本（用于落库成功后推进 {@code flushedVersion}）。
     */
    public record BucketSnapshot(BucketKey key, BillingStatRowDto stat,
                                 List<BillingStatDetailRowDto> details, long version) {
    }

    public record BucketKey(LocalDateTime bucketHour, String ruleCode, String providerAccountCode,
                            String modelCode, String currency) {
    }

    private record DetailKey(String type, String unit) {
    }

    private static final class BucketAccumulator {

        private final Map<DetailKey, DetailAccumulator> details = new LinkedHashMap<>();
        private long requestCount;
        private long totalTokens;
        private BigDecimal totalCost = BigDecimal.ZERO;
        private long version;
        private long flushedVersion;

        private void add(BillingSampleDto sample) {
            requestCount++;
            totalTokens += sample.totalTokens();
            totalCost = totalCost.add(sample.totalCost());
            if (sample.details() != null) {
                for (BillingSampleDetailDto detail : sample.details()) {
                    DetailKey detailKey = new DetailKey(nvl(detail.type()), nvl(detail.unit()));
                    DetailAccumulator detailAcc = details.computeIfAbsent(detailKey,
                            key -> new DetailAccumulator());
                    detailAcc.quantity += detail.quantity();
                    detailAcc.cost = detailAcc.cost.add(detail.cost());
                }
            }
            version++;
        }

        private BucketSnapshot snapshot(BucketKey key, String instanceId) {
            List<BillingStatDetailRowDto> detailRows = new ArrayList<>(details.size());
            for (Map.Entry<DetailKey, DetailAccumulator> entry : details.entrySet()) {
                DetailKey detailKey = entry.getKey();
                DetailAccumulator detailAcc = entry.getValue();
                detailRows.add(new BillingStatDetailRowDto(
                        key.bucketHour(), instanceId, key.ruleCode(), key.providerAccountCode(),
                        key.modelCode(), key.currency(), detailKey.type(), detailKey.unit(),
                        detailAcc.quantity, detailAcc.cost));
            }
            BillingStatRowDto stat = new BillingStatRowDto(
                    key.bucketHour(), instanceId, key.ruleCode(), key.providerAccountCode(),
                    key.modelCode(), key.currency(), requestCount, totalTokens, totalCost);
            return new BucketSnapshot(key, stat, detailRows, version);
        }
    }

    private static final class DetailAccumulator {

        private long quantity;
        private BigDecimal cost = BigDecimal.ZERO;
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}

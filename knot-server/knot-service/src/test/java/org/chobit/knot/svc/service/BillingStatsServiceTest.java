package org.chobit.knot.svc.service;

import org.chobit.knot.dal.entity.BillingHourlyStatDetailEntity;
import org.chobit.knot.dal.entity.BillingHourlyStatsEntity;
import org.chobit.knot.dal.mapper.BillingHourlyStatDetailMapper;
import org.chobit.knot.dal.mapper.BillingHourlyStatsMapper;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BillingStatsService#upsertBatch}：同一事务内先写 header 再写明细、DTO → Entity 逐字段映射、
 * 维度 null 归一空串（唯一键要求 NOT NULL）、空列表不调 mapper、异常上抛由事务整批回滚。
 */
class BillingStatsServiceTest {

    private static final LocalDateTime BUCKET = LocalDateTime.of(2026, 12, 25, 10, 0);

    @Test
    void writesHeaderThenDetailsWithMappedFields() {
        List<String> order = new ArrayList<>();
        List<BillingHourlyStatsEntity> stats = new ArrayList<>();
        List<BillingHourlyStatDetailEntity> details = new ArrayList<>();
        BillingStatsService service = new BillingStatsService(
                rows -> {
                    order.add("stats");
                    stats.addAll(rows);
                    return rows.size();
                },
                rows -> {
                    order.add("details");
                    details.addAll(rows);
                    return rows.size();
                });

        service.upsertBatch(List.of(statRow()), List.of(detailRow()));

        assertEquals(List.of("stats", "details"), order, "先 header 后明细");
        assertEquals(1, stats.size());
        BillingHourlyStatsEntity stat = stats.get(0);
        assertEquals(BUCKET, stat.getBucketHour());
        assertEquals("node-a-boot1", stat.getInstanceId());
        assertEquals("rule-a", stat.getRuleCode());
        assertEquals("pa-1", stat.getProviderAccountCode());
        assertEquals("gpt-4o", stat.getModelCode());
        assertEquals("USD", stat.getCurrency());
        assertEquals(2L, stat.getRequestCount());
        assertEquals(150L, stat.getTotalTokens());
        assertEquals(new BigDecimal("1.230000000000000000"), stat.getTotalCost());

        assertEquals(1, details.size());
        BillingHourlyStatDetailEntity detail = details.get(0);
        assertEquals(BUCKET, detail.getBucketHour());
        assertEquals("node-a-boot1", detail.getInstanceId());
        assertEquals("rule-a", detail.getRuleCode());
        assertEquals("pa-1", detail.getProviderAccountCode());
        assertEquals("gpt-4o", detail.getModelCode());
        assertEquals("USD", detail.getCurrency());
        assertEquals("output", detail.getType());
        assertEquals("TOKEN", detail.getUnit());
        assertEquals(60L, detail.getQuantity());
        assertEquals(new BigDecimal("0.900000000000000000"), detail.getCost());
    }

    @Test
    void nullDimensionsNormalizeToEmptyString() {
        AtomicInteger detailCalls = new AtomicInteger();
        List<BillingHourlyStatsEntity> stats = new ArrayList<>();
        BillingStatsService service = new BillingStatsService(
                rows -> {
                    stats.addAll(rows);
                    return rows.size();
                },
                rows -> {
                    detailCalls.incrementAndGet();
                    return rows.size();
                });

        service.upsertBatch(
                List.of(new BillingStatRowDto(BUCKET, null, null, null, null, null, 1, 10, BigDecimal.ONE)),
                List.of(new BillingStatDetailRowDto(BUCKET, null, null, null, null, null, null, null,
                        1, BigDecimal.ONE)));

        BillingHourlyStatsEntity stat = stats.get(0);
        assertEquals("", stat.getInstanceId());
        assertEquals("", stat.getRuleCode());
        assertEquals("", stat.getProviderAccountCode());
        assertEquals("", stat.getModelCode());
        assertEquals("", stat.getCurrency());
        assertEquals(1, detailCalls.get());
    }

    @Test
    void emptyOrNullListsSkipMapperCalls() {
        AtomicInteger calls = new AtomicInteger();
        BillingStatsService service = new BillingStatsService(
                rows -> {
                    calls.incrementAndGet();
                    return rows.size();
                },
                rows -> {
                    calls.incrementAndGet();
                    return rows.size();
                });

        service.upsertBatch(List.of(), null);
        service.upsertBatch(null, List.of());

        assertEquals(0, calls.get(), "空列表不生成空 VALUES 语句");
    }

    @Test
    void failurePropagatesAndUpsertBatchIsTransactional() throws Exception {
        BillingStatsService service = new BillingStatsService(
                rows -> rows.size(),
                rows -> {
                    throw new IllegalStateException("db down");
                });

        assertThrows(IllegalStateException.class,
                () -> service.upsertBatch(List.of(statRow()), List.of(detailRow())),
                "写入异常不得被吞，由 @Transactional 整批回滚");

        Method method = BillingStatsService.class.getMethod("upsertBatch", List.class, List.class);
        assertNotNull(method.getAnnotation(Transactional.class), "upsertBatch 必须在事务边界内");
        assertTrue(BillingStatsService.class.isAnnotationPresent(org.springframework.stereotype.Service.class));
    }

    private static BillingStatRowDto statRow() {
        return new BillingStatRowDto(BUCKET, "node-a-boot1", "rule-a", "pa-1", "gpt-4o", "USD",
                2, 150, new BigDecimal("1.230000000000000000"));
    }

    private static BillingStatDetailRowDto detailRow() {
        return new BillingStatDetailRowDto(BUCKET, "node-a-boot1", "rule-a", "pa-1", "gpt-4o", "USD",
                "output", "TOKEN", 60, new BigDecimal("0.900000000000000000"));
    }
}

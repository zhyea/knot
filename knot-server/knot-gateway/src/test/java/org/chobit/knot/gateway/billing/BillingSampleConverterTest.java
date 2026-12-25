package org.chobit.knot.gateway.billing;

import org.chobit.knot.gateway.kafka.msg.BillingViewMsgDto;
import org.chobit.knot.gateway.kafka.msg.GatewayTrafficMsgDto;
import org.chobit.knot.svc.dto.billing.BillingSampleDetailDto;
import org.chobit.knot.svc.dto.billing.BillingSampleDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.chobit.knot.gateway.billing.BillingTestFixture.detail;
import static org.chobit.knot.gateway.billing.BillingTestFixture.message;
import static org.chobit.knot.gateway.billing.BillingTestFixture.messageWithBilling;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BillingSampleConverter}：投影只读事件 billing 视图，不做二次计算；
 * 空 billing 跳过、FREE（totalCost=0）非空入账、finishedAt 截断小时、维度归一空串、金额非法显式跳过。
 */
class BillingSampleConverterTest {

    @Test
    void nullMessageOrNullBillingYieldsNull() {
        assertNull(BillingSampleConverter.convert(null));
        GatewayTrafficMsgDto noBilling = messageWithBilling(null, null, null);
        assertNull(BillingSampleConverter.convert(noBilling), "无计费视图不入账");
    }

    @Test
    void freeRuleWithZeroCostIsStillRecorded() {
        GatewayTrafficMsgDto msg = message("2026-12-25T10:00:00+08:00", "rule-free", "pa-1", "gpt-4o",
                "USD", 12L, "0", List.of());

        BillingSampleDto sample = BillingSampleConverter.convert(msg);

        assertNotNull(sample, "FREE 规则（totalCost=0）必须入账");
        assertEquals(new BigDecimal("0"), sample.totalCost());
        assertEquals(12L, sample.totalTokens());
        assertTrue(sample.details().isEmpty());
    }

    @Test
    void bucketHourIsFinishedAtTruncatedToHour() {
        LocalDateTime local = LocalDateTime.of(2026, 12, 25, 10, 43, 12);
        String finishedAt = ZonedDateTime.of(local, ZoneId.systemDefault()).toOffsetDateTime().toString();
        GatewayTrafficMsgDto msg = message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of());

        BillingSampleDto sample = BillingSampleConverter.convert(msg);

        assertEquals(LocalDateTime.of(2026, 12, 25, 10, 0), sample.bucketHour());
    }

    @Test
    void bucketHourConvertsOffsetToSystemZoneBeforeTruncating() {
        // 带显式偏移的时间：先转系统时区再取小时，不是直接截断原偏移的本地时间
        String finishedAt = "2026-12-25T10:43:12+08:00";
        LocalDateTime expected = OffsetDateTime.parse(finishedAt)
                .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime().truncatedTo(ChronoUnit.HOURS);
        GatewayTrafficMsgDto msg = message(finishedAt, "rule-a", "pa-1", "gpt-4o", "USD", 1L, "0.1", List.of());

        assertEquals(expected, BillingSampleConverter.convert(msg).bucketHour());
    }

    @Test
    void invalidOrMissingFinishedAtFallsBackToCurrentHour() {
        LocalDateTime before = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);
        GatewayTrafficMsgDto invalid = message("not-a-timestamp", "rule-a", "pa-1", "gpt-4o", "USD",
                1L, "0.1", List.of());
        GatewayTrafficMsgDto missing = message(null, "rule-a", "pa-1", "gpt-4o", "USD",
                1L, "0.1", List.of());

        LocalDateTime fromInvalid = BillingSampleConverter.convert(invalid).bucketHour();
        LocalDateTime fromMissing = BillingSampleConverter.convert(missing).bucketHour();
        LocalDateTime after = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);

        assertTrue(!fromInvalid.isBefore(before) && !fromInvalid.isAfter(after), "非法 finishedAt 降级当前小时");
        assertTrue(!fromMissing.isBefore(before) && !fromMissing.isAfter(after), "缺失 finishedAt 降级当前小时");
    }

    @Test
    void nullDimensionsNormalizeToEmptyString() {
        GatewayTrafficMsgDto msg = message("2026-12-25T10:00:00+08:00", null, null,
                new BillingViewMsgDto(null, null, null, null, 3L, "0.1", null, List.of()));

        BillingSampleDto sample = BillingSampleConverter.convert(msg);

        assertEquals("", sample.ruleCode());
        assertEquals("", sample.providerAccountCode());
        assertEquals("", sample.modelCode());
        assertEquals("", sample.currency());
    }

    @Test
    void detailRowsAreMappedWithoutPrice() {
        List<BillingViewMsgDto.BillingDetailMsgDto> details = List.of(
                detail("output", 2L, "1M_TOKENS", "0.00150000", "4.00000000"),
                detail("uncached_input", null, "1M_TOKENS", "0.0005", "1.0"),
                detail("output", 3L, "1M_TOKENS", "bad-cost", "4.0"),
                detail(null, 1L, null, "0.01", "1.0"));
        GatewayTrafficMsgDto msg = message("2026-12-25T10:00:00+08:00", "rule-a", "pa-1", "gpt-4o",
                "CNY", 10L, "0.00200000", details);

        BillingSampleDto sample = BillingSampleConverter.convert(msg);

        assertEquals(new BigDecimal("0.00200000"), sample.totalCost());
        assertEquals(3, sample.details().size(), "金额非法的明细行跳过，其余保留");
        BillingSampleDetailDto first = sample.details().get(0);
        assertEquals("output", first.type());
        assertEquals("1M_TOKENS", first.unit());
        assertEquals(2L, first.quantity());
        assertEquals(new BigDecimal("0.00150000"), first.cost());
        assertEquals(0L, sample.details().get(1).quantity(), "quantity 缺失按 0");
        assertEquals("", sample.details().get(2).type(), "detail 维度 null 归一空串");
        assertEquals("", sample.details().get(2).unit());
    }

    @Test
    void invalidTotalCostSkipsWholeSample() {
        GatewayTrafficMsgDto msg = message("2026-12-25T10:00:00+08:00", "rule-a", "pa-1", "gpt-4o",
                "USD", 10L, "not-a-number", List.of());

        assertNull(BillingSampleConverter.convert(msg), "总价不可解析时整条样本不入账，不静默记零");
    }

    @Test
    void blankAmountsParseAsZero() {
        assertEquals(BigDecimal.ZERO, BillingSampleConverter.parseAmount(null));
        assertEquals(BigDecimal.ZERO, BillingSampleConverter.parseAmount("  "));
        assertNull(BillingSampleConverter.parseAmount("abc"));
        assertEquals(new BigDecimal("1.25"), BillingSampleConverter.parseAmount(" 1.25 "));
    }
}

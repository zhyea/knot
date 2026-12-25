package org.chobit.knot.gateway.billing;

import lombok.extern.slf4j.Slf4j;
import org.chobit.knot.gateway.kafka.msg.BillingViewMsgDto;
import org.chobit.knot.gateway.kafka.msg.BillingViewMsgDto.BillingDetailMsgDto;
import org.chobit.knot.gateway.kafka.msg.GatewayTrafficMsgDto;
import org.chobit.knot.svc.dto.billing.BillingSampleDetailDto;
import org.chobit.knot.svc.dto.billing.BillingSampleDto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 计费请求级投影：把同一条流量事件里的 {@code billing} 视图转成聚合输入（不二次计算用量与价格）。
 * <ul>
 *   <li>{@code billing == null}（未命中计费规则 / 无用量）→ {@code null}，不入账；FREE 规则（{@code totalCost=0}）非空照常入账。</li>
 *   <li>桶时刻 {@code bucketHour} 取事件 {@code finishedAt}（费用确认时点）转系统时区后截断到小时；缺失或解析失败降级当前小时并 WARN。</li>
 *   <li>维度 null 一律归一为空串：聚合表维度列 {@code NOT NULL}，唯一键对 NULL 不去重。</li>
 *   <li>金额非法（解析失败）→ 明细行跳过并 WARN；header 的 {@code total_cost} 非法则整条样本不入账并 WARN，不静默记零。</li>
 * </ul>
 */
@Slf4j
public final class BillingSampleConverter {

    private BillingSampleConverter() {
    }

    /**
     * 投影为聚合样本。
     *
     * @param msg 终态流量事件
     * @return 聚合样本；事件为空、无计费视图或总价不可解析时为 {@code null}
     */
    public static BillingSampleDto convert(GatewayTrafficMsgDto msg) {
        if (msg == null || msg.billing() == null) {
            return null;
        }
        BillingViewMsgDto billing = msg.billing();
        BigDecimal totalCost = parseAmount(billing.totalCost());
        if (totalCost == null) {
            log.warn("Billing sample skipped: invalid total_cost={}, trace_id={}",
                    billing.totalCost(), msg.traceId());
            return null;
        }
        List<BillingSampleDetailDto> details = new ArrayList<>();
        if (billing.detail() != null) {
            for (BillingDetailMsgDto detail : billing.detail()) {
                if (detail == null) {
                    continue;
                }
                BigDecimal cost = parseAmount(detail.cost());
                if (cost == null) {
                    log.warn("Billing detail row skipped: invalid cost={}, type={}, unit={}, trace_id={}",
                            detail.cost(), detail.type(), detail.unit(), msg.traceId());
                    continue;
                }
                details.add(new BillingSampleDetailDto(
                        nvl(detail.type()),
                        nvl(detail.unit()),
                        detail.quantity() == null ? 0L : detail.quantity(),
                        cost));
            }
        }
        String ruleCode = msg.routing() == null ? "" : nvl(msg.routing().ruleCode());
        String providerAccountCode = msg.hit() == null ? "" : nvl(msg.hit().providerAccountCode());
        String modelCode = msg.hit() == null ? "" : nvl(msg.hit().modelCode());
        return new BillingSampleDto(
                bucketHourOf(msg.finishedAt(), msg.traceId()),
                ruleCode,
                providerAccountCode,
                modelCode,
                nvl(billing.currency()),
                billing.totalTokens(),
                totalCost,
                details);
    }

    /**
     * 桶时刻 = {@code finishedAt} 解析为 {@link OffsetDateTime} 后转系统时区 {@link LocalDateTime}，截断到小时。
     * 缺失或解析失败降级当前小时（异常时钟由聚合侧再按保留窗归一）。
     */
    static LocalDateTime bucketHourOf(String finishedAt, String traceId) {
        if (finishedAt != null && !finishedAt.isBlank()) {
            try {
                return OffsetDateTime.parse(finishedAt)
                        .atZoneSameInstant(ZoneId.systemDefault())
                        .toLocalDateTime()
                        .truncatedTo(ChronoUnit.HOURS);
            } catch (DateTimeParseException e) {
                log.warn("Invalid finished_at={}, bucket falls back to current hour, trace_id={}",
                        finishedAt, traceId);
            }
        }
        return LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);
    }

    /**
     * 十进制普通串解析：空白 / null 视为 0；格式非法返回 {@code null} 由调用方决定跳过。
     */
    static BigDecimal parseAmount(String raw) {
        if (raw == null || raw.isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}

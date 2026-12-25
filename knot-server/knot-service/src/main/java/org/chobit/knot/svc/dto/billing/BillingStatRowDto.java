package org.chobit.knot.svc.dto.billing;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 计费小时聚合 header 行（写入 {@code kr_billing_hourly_stats}）：本桶本实例的绝对值快照。
 */
public record BillingStatRowDto(LocalDateTime bucketHour,
                                String instanceId,
                                String ruleCode,
                                String providerAccountCode,
                                String modelCode,
                                String currency,
                                long requestCount,
                                long totalTokens,
                                BigDecimal totalCost) {
}

package org.chobit.knot.svc.dto.billing;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 计费小时聚合明细行（写入 {@code kr_billing_hourly_stat_details}）：同桶同维度下按 type × unit 的绝对值快照。
 */
public record BillingStatDetailRowDto(LocalDateTime bucketHour,
                                      String instanceId,
                                      String ruleCode,
                                      String providerAccountCode,
                                      String modelCode,
                                      String currency,
                                      String type,
                                      String unit,
                                      long quantity,
                                      BigDecimal cost) {
}

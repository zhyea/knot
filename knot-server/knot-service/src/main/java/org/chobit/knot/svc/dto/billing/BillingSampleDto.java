package org.chobit.knot.svc.dto.billing;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 计费请求级投影（聚合输入）：只携带聚合所需的桶维度、token 总量、费用合计与明细行，不落库、不入队。
 * 单价不在其中（不可加）；桶时刻 {@code bucketHour} 由事件 {@code finishedAt} 截断到小时给出。
 */
public record BillingSampleDto(LocalDateTime bucketHour,
                               String ruleCode,
                               String providerAccountCode,
                               String modelCode,
                               String currency,
                               long totalTokens,
                               BigDecimal totalCost,
                               List<BillingSampleDetailDto> details) {
}

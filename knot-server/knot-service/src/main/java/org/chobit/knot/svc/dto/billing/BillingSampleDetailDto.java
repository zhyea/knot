package org.chobit.knot.svc.dto.billing;

import java.math.BigDecimal;

/**
 * 计费明细投影（聚合输入）：一行 = 计费量类型 × 量纲 × 数量 × 金额；单价不可加，不进聚合。
 */
public record BillingSampleDetailDto(String type,
                                     String unit,
                                     long quantity,
                                     BigDecimal cost) {
}

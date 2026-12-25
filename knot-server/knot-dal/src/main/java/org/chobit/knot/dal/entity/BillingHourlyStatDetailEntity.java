package org.chobit.knot.dal.entity;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 计费小时聚合明细行（{@code kr_billing_hourly_stat_details}）：与 header 行同桶同维度，
 * 再按计费量类型 {@code type} × 量纲 {@code unit} 拆分的绝对值快照（计费量合计 + 金额合计）。
 */
@Data
public class BillingHourlyStatDetailEntity {

    private Long id;
    private LocalDateTime bucketHour;
    private String instanceId;
    private String ruleCode;
    private String providerAccountCode;
    private String modelCode;
    private String currency;
    private String type;
    private String unit;
    private Long quantity;
    private BigDecimal cost;
    private LocalDateTime updatedAt;
}

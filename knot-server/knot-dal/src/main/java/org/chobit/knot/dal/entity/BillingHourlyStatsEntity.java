package org.chobit.knot.dal.entity;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 计费小时聚合行（{@code kr_billing_hourly_stats}）：路由规则 × 供应商账户 × 模型 × 币种 × 小时桶 × 实例，每键一行。
 * 写入的是本桶本实例的绝对值快照，更新时整行覆盖累计列；不入单价。
 */
@Data
public class BillingHourlyStatsEntity {

    private Long id;
    /** 小时桶起始时刻（事件 finished_at 截断到小时） */
    private LocalDateTime bucketHour;
    /** 实例标识 {@code <nodeId>-<bootEpoch>}，绝对快照按实例隔离 */
    private String instanceId;
    private String ruleCode;
    /** 供应商账户 code（成本归集单元） */
    private String providerAccountCode;
    private String modelCode;
    /** 币种；空值归一为空串 */
    private String currency;
    private Long requestCount;
    /** 计费口径 token 总量 */
    private Long totalTokens;
    private BigDecimal totalCost;
    private LocalDateTime updatedAt;
}

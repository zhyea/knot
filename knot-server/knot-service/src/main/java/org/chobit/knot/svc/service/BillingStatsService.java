package org.chobit.knot.svc.service;

import org.chobit.knot.dal.entity.BillingHourlyStatDetailEntity;
import org.chobit.knot.dal.entity.BillingHourlyStatsEntity;
import org.chobit.knot.dal.mapper.BillingHourlyStatDetailMapper;
import org.chobit.knot.dal.mapper.BillingHourlyStatsMapper;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 计费小时聚合写入入口：把一批绝对值快照在同一本地事务内写入两张聚合表（先 header、后明细），
 * 任一步异常整批回滚，由调用方保留内存快照并在下一拍重试。
 * 写入语义是覆盖而非累加（{@code ON DUPLICATE KEY UPDATE} 赋 {@code VALUES(col)}），重复写同一快照结果一致。
 */
@Service
public class BillingStatsService {

    private final BillingHourlyStatsMapper statsMapper;
    private final BillingHourlyStatDetailMapper detailMapper;

    public BillingStatsService(BillingHourlyStatsMapper statsMapper,
                               BillingHourlyStatDetailMapper detailMapper) {
        this.statsMapper = statsMapper;
        this.detailMapper = detailMapper;
    }

    /**
     * 写入一批聚合快照；空列表跳过对应表（不生成空 {@code VALUES} 语句）。
     *
     * @param stats    header 行，可为 {@code null} / 空
     * @param details  明细行，可为 {@code null} / 空
     */
    @Transactional
    public void upsertBatch(List<BillingStatRowDto> stats, List<BillingStatDetailRowDto> details) {
        if (stats != null && !stats.isEmpty()) {
            statsMapper.upsertBatch(toStatsEntities(stats));
        }
        if (details != null && !details.isEmpty()) {
            detailMapper.upsertBatch(toDetailEntities(details));
        }
    }

    static List<BillingHourlyStatsEntity> toStatsEntities(List<BillingStatRowDto> rows) {
        List<BillingHourlyStatsEntity> entities = new ArrayList<>(rows.size());
        for (BillingStatRowDto row : rows) {
            BillingHourlyStatsEntity entity = new BillingHourlyStatsEntity();
            entity.setBucketHour(row.bucketHour());
            entity.setInstanceId(nonNull(row.instanceId()));
            entity.setRuleCode(nonNull(row.ruleCode()));
            entity.setProviderAccountCode(nonNull(row.providerAccountCode()));
            entity.setModelCode(nonNull(row.modelCode()));
            entity.setCurrency(nonNull(row.currency()));
            entity.setRequestCount(row.requestCount());
            entity.setTotalTokens(row.totalTokens());
            entity.setTotalCost(row.totalCost());
            entities.add(entity);
        }
        return entities;
    }

    static List<BillingHourlyStatDetailEntity> toDetailEntities(List<BillingStatDetailRowDto> rows) {
        List<BillingHourlyStatDetailEntity> entities = new ArrayList<>(rows.size());
        for (BillingStatDetailRowDto row : rows) {
            BillingHourlyStatDetailEntity entity = new BillingHourlyStatDetailEntity();
            entity.setBucketHour(row.bucketHour());
            entity.setInstanceId(nonNull(row.instanceId()));
            entity.setRuleCode(nonNull(row.ruleCode()));
            entity.setProviderAccountCode(nonNull(row.providerAccountCode()));
            entity.setModelCode(nonNull(row.modelCode()));
            entity.setCurrency(nonNull(row.currency()));
            entity.setType(nonNull(row.type()));
            entity.setUnit(nonNull(row.unit()));
            entity.setQuantity(row.quantity());
            entity.setCost(row.cost());
            entities.add(entity);
        }
        return entities;
    }

    /**
     * 维度列全部 {@code NOT NULL}：唯一键对 NULL 不去重，写 NULL 会让覆盖语义失效并插出重复行。
     */
    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}

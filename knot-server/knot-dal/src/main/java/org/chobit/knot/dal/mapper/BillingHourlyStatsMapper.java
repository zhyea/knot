package org.chobit.knot.dal.mapper;

import org.apache.ibatis.annotations.Param;
import org.chobit.knot.dal.entity.BillingHourlyStatsEntity;

import java.util.List;

/**
 * 计费小时聚合行写入：多行 {@code INSERT ... ON DUPLICATE KEY UPDATE}，唯一键命中时按绝对值覆盖累计列。
 * 空集合不得调用（{@code VALUES} 列表为空会生成非法 SQL），由调用方判空并按批大小分批。
 */
public interface BillingHourlyStatsMapper {

    /**
     * 批量写入绝对值快照；唯一键命中时整行覆盖 {@code request_count} / {@code total_tokens} / {@code total_cost}。
     *
     * @param rows 同一批聚合行（非空）
     * @return 受影响行数；重复键更新按 2 行计、值未变按 0 行计，不是成功判据
     */
    int upsertBatch(@Param("rows") List<BillingHourlyStatsEntity> rows);
}

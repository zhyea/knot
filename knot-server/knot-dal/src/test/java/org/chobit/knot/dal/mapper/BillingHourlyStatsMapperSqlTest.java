package org.chobit.knot.dal.mapper;

import org.chobit.knot.dal.entity.BillingHourlyStatDetailEntity;
import org.chobit.knot.dal.entity.BillingHourlyStatsEntity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 计费小时聚合两表的多行 upsert SQL 形态：绝对值覆盖（{@code ON DUPLICATE KEY UPDATE col = VALUES(col)}），
 * 不是 {@code col = col + VALUES(col)} 的增量累加；占位符数量与行数×列数一致。
 */
class BillingHourlyStatsMapperSqlTest {

    @Test
    void headerUpsertBatchOverwritesAbsoluteSnapshot() {
        MapperDynamicSql mapper = MapperDynamicSql.of(BillingHourlyStatsMapper.class);
        String sql = mapper.sql("upsertBatch",
                MapperDynamicSql.params("rows", List.of(header(), header())));

        assertTrue(sql.startsWith("insert into kr_billing_hourly_stats"), sql);
        assertTrue(sql.contains("on duplicate key update request_count = values(request_count), "
                + "total_tokens = values(total_tokens), total_cost = values(total_cost)"), sql);
        assertFalse(sql.matches("(?s).*=\\s*\\w+\\s*\\+\\s*values\\(.*"),
                "只允许绝对值覆盖，不允许增量累加：" + sql);
        assertEquals(18, placeholders(sql), "2 行 × 9 列占位符");
        mapper.assertParsedEveryInterfaceMethod();
    }

    @Test
    void detailUpsertBatchOverwritesAbsoluteSnapshot() {
        MapperDynamicSql mapper = MapperDynamicSql.of(BillingHourlyStatDetailMapper.class);
        String sql = mapper.sql("upsertBatch",
                MapperDynamicSql.params("rows", List.of(detail(), detail())));

        assertTrue(sql.startsWith("insert into kr_billing_hourly_stat_details"), sql);
        assertTrue(sql.contains("on duplicate key update quantity = values(quantity), cost = values(cost)"), sql);
        assertFalse(sql.matches("(?s).*=\\s*\\w+\\s*\\+\\s*values\\(.*"),
                "只允许绝对值覆盖，不允许增量累加：" + sql);
        assertEquals(20, placeholders(sql), "2 行 × 10 列占位符");
        mapper.assertParsedEveryInterfaceMethod();
    }

    private static long placeholders(String sql) {
        return sql.chars().filter(ch -> ch == '?').count();
    }

    private static BillingHourlyStatsEntity header() {
        BillingHourlyStatsEntity row = new BillingHourlyStatsEntity();
        row.setBucketHour(LocalDateTime.of(2026, 12, 25, 10, 0));
        row.setInstanceId("node-a-boot1");
        row.setRuleCode("rule-a");
        row.setProviderAccountCode("pa-1");
        row.setModelCode("gpt-4o");
        row.setCurrency("USD");
        row.setRequestCount(2L);
        row.setTotalTokens(100L);
        row.setTotalCost(new BigDecimal("1.230000000000000000"));
        return row;
    }

    private static BillingHourlyStatDetailEntity detail() {
        BillingHourlyStatDetailEntity row = new BillingHourlyStatDetailEntity();
        row.setBucketHour(LocalDateTime.of(2026, 12, 25, 10, 0));
        row.setInstanceId("node-a-boot1");
        row.setRuleCode("rule-a");
        row.setProviderAccountCode("pa-1");
        row.setModelCode("gpt-4o");
        row.setCurrency("USD");
        row.setType("output");
        row.setUnit("TOKEN");
        row.setQuantity(60L);
        row.setCost(new BigDecimal("0.900000000000000000"));
        return row;
    }
}

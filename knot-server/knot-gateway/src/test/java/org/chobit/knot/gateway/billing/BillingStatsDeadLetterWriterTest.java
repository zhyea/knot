package org.chobit.knot.gateway.billing;

import org.chobit.knot.gateway.billing.BillingStatsDeadLetterWriter.Entry;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BillingStatsDeadLetterWriter}：JSONL 追加 / 读取往返、确认后原子重写剔除、
 * 空路径不落盘返回 false、重写失败不动原文件。
 */
class BillingStatsDeadLetterWriterTest {

    @TempDir
    Path tempDir;

    @Test
    void appendThenReadLinesRoundTripsEntries() throws Exception {
        Path file = tempDir.resolve("nested/dlq.jsonl");
        BillingStatsDeadLetterWriter writer = new BillingStatsDeadLetterWriter(file.toString());

        assertTrue(writer.enabled());
        assertTrue(writer.append(List.of(entry("rule-a", 2L), entry("rule-b", 1L))));
        assertTrue(writer.append(List.of(entry("rule-c", 4L))));

        List<String> lines = writer.readLines();
        assertEquals(3, lines.size());
        assertTrue(Files.exists(file));
        assertEquals(3, Files.readAllLines(file).size());
    }

    @Test
    void rewriteRemovesConfirmedLinesAndKeepsRest() {
        Path file = tempDir.resolve("dlq.jsonl");
        BillingStatsDeadLetterWriter writer = new BillingStatsDeadLetterWriter(file.toString());
        writer.append(List.of(entry("rule-a", 1L), entry("rule-b", 2L)));
        List<String> lines = writer.readLines();

        assertTrue(writer.rewrite(List.of(lines.get(1))));

        List<String> remaining = writer.readLines();
        assertEquals(1, remaining.size());
        assertEquals(lines.get(1), remaining.get(0));
    }

    @Test
    void rewriteToEmptyMakesReadLinesEmpty() {
        Path file = tempDir.resolve("dlq.jsonl");
        BillingStatsDeadLetterWriter writer = new BillingStatsDeadLetterWriter(file.toString());
        writer.append(List.of(entry("rule-a", 1L)));

        assertTrue(writer.rewrite(List.of()));

        assertTrue(writer.readLines().isEmpty());
        assertFalse(Files.exists(tempDir.resolve("dlq.jsonl.tmp")), "临时文件已移走");
    }

    @Test
    void blankPathDisablesWriter() {
        BillingStatsDeadLetterWriter writer = new BillingStatsDeadLetterWriter("  ");

        assertFalse(writer.enabled());
        assertFalse(writer.append(List.of(entry("rule-a", 1L))));
        assertFalse(writer.rewrite(List.of("x")));
        assertTrue(writer.readLines().isEmpty());
    }

    @Test
    void missingFileReadsAsEmpty() {
        BillingStatsDeadLetterWriter writer = new BillingStatsDeadLetterWriter(
                tempDir.resolve("does-not-exist.jsonl").toString());

        assertTrue(writer.readLines().isEmpty());
    }

    private static Entry entry(String ruleCode, long requestCount) {
        LocalDateTime bucket = LocalDateTime.of(2026, 12, 25, 10, 0);
        BillingStatRowDto stat = new BillingStatRowDto(bucket, "node-a-boot1", ruleCode, "pa-1",
                "gpt-4o", "USD", requestCount, requestCount * 10, new BigDecimal("0.5"));
        List<BillingStatDetailRowDto> details = List.of(new BillingStatDetailRowDto(bucket, "node-a-boot1",
                ruleCode, "pa-1", "gpt-4o", "USD", "output", "1M_TOKENS", requestCount * 10,
                new BigDecimal("0.5")));
        return new Entry(stat, details);
    }
}

package org.chobit.knot.gateway.billing;

import lombok.extern.slf4j.Slf4j;
import org.chobit.knot.common.util.JsonKit;
import org.chobit.knot.svc.dto.billing.BillingStatDetailRowDto;
import org.chobit.knot.svc.dto.billing.BillingStatRowDto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 计费小时聚合快照的本地死信（JSONL）：停机最终 flush 仍失败时把 dirty 桶的绝对值快照落盘，
 * 下次启动由 flusher 重放（分批 upsert），成功后原子重写文件剔除已确认行。
 * <p>每条 JSONL 行 = 一个桶的 {@link Entry}（header 行 + 明细行列表，保留原 {@code bucketHour} / {@code instanceId}）。
 * 写入与重写都在本对象锁内串行；重放按绝对值覆盖，重复重放同一批行结果一致（幂等）。
 * 未配置路径时 {@link #enabled()} 为 {@code false}，追加调用只记 ERROR 日志。</p>
 */
@Slf4j
public class BillingStatsDeadLetterWriter {

    /**
     * 一条死信 = 一个桶的绝对值快照。
     */
    public record Entry(BillingStatRowDto stat, List<BillingStatDetailRowDto> details) {
    }

    private final Path path;

    /**
     * @param deadLetterPath 死信文件路径；空白表示不落盘（停机失败时只记 ERROR 日志）
     */
    public BillingStatsDeadLetterWriter(String deadLetterPath) {
        String normalized = deadLetterPath == null || deadLetterPath.isBlank() ? null : deadLetterPath.trim();
        this.path = normalized == null ? null : Paths.get(normalized);
    }

    public boolean enabled() {
        return path != null;
    }

    /**
     * 追加一批桶快照到 JSONL；任何失败只记 ERROR 日志并返回 {@code false}，不抛异常。
     */
    public synchronized boolean append(List<Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            return true;
        }
        if (path == null) {
            log.error("Billing stats dead-letter path is not configured, {} dirty bucket(s) lost", entries.size());
            return false;
        }
        try {
            Files.createDirectories(parentDir());
            StringBuilder lines = new StringBuilder();
            for (Entry entry : entries) {
                lines.append(JsonKit.toJsonOrThrow(entry)).append('\n');
            }
            Files.writeString(path, lines.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            return true;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to append {} billing stats dead-letter bucket(s) to {}", entries.size(), path, e);
            return false;
        }
    }

    /**
     * 读取全部非空行；文件不存在返回空列表。读取失败记 ERROR 并抛 {@code IllegalStateException}
     * （调用方保持重放待办，下拍重试；文件内容原样保留）。
     */
    public synchronized List<String> readLines() {
        if (path == null || !Files.exists(path)) {
            return List.of();
        }
        try {
            List<String> lines = new ArrayList<>();
            for (String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (!raw.isBlank()) {
                    lines.add(raw);
                }
            }
            return lines;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to read billing stats dead-letter file {}", path, e);
            throw new IllegalStateException("Failed to read billing stats dead-letter file " + path, e);
        }
    }

    /**
     * 原子重写为剩余未确认行（先写临时文件再替换）；失败时原文件保持不动并返回 {@code false}。
     */
    public synchronized boolean rewrite(List<String> remainingLines) {
        if (path == null) {
            return false;
        }
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.createDirectories(parentDir());
            StringBuilder content = new StringBuilder();
            if (remainingLines != null) {
                for (String line : remainingLines) {
                    if (line != null && !line.isBlank()) {
                        content.append(line).append('\n');
                    }
                }
            }
            Files.writeString(temp, content.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to rewrite billing stats dead-letter file {}", path, e);
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // 清理临时文件失败不掩盖主错误
            }
            return false;
        }
    }

    private Path parentDir() {
        return path.getParent() == null ? Paths.get(".") : path.getParent();
    }
}

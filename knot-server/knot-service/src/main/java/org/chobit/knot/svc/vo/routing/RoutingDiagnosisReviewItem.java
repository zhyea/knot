package org.chobit.knot.svc.vo.routing;

import java.util.List;

/**
 * JEV 复核结论（归因链路的语义区）。
 *
 * <p>与计费裁判同一套降级纪律：复核不可用（未配置 / 规则或消费者缺失 / 网关拒绝 / 限流）
 * 一律 {@code available=false + reason}，**不抛异常、不影响规则归因照常返回**。</p>
 *
 * @param available 复核是否可用
 * @param reason    不可用原因（available=false 时非空）
 * @param summary   复核摘要（可用时给出「指向哪个参数 / 未指向参数」）
 * @param answers   逐用例答案（choice 题；与 {@link JevAnswerItem} 同构，含置信度与释义）
 */
public record RoutingDiagnosisReviewItem(boolean available,
                                         String reason,
                                         String summary,
                                         List<JevAnswerItem> answers) {

    public static RoutingDiagnosisReviewItem unavailable(String reason) {
        return new RoutingDiagnosisReviewItem(false, reason, null, List.of());
    }

    public static RoutingDiagnosisReviewItem available(String summary, List<JevAnswerItem> answers) {
        return new RoutingDiagnosisReviewItem(true, null, summary, answers == null ? List.of() : answers);
    }
}

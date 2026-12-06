package org.chobit.knot.svc.vo.routing;

import java.util.List;

/**
 * 一条用例的归因结论：分类 + 一句话结论 + 疑似参数 + 校验证据 + 复核结论。
 *
 * <p>前端只按 {@code cause} 着色，不自行推断「有没有参数问题」——三态是后端的判定，
 * 界面若按「suspects 是否为空」自己再判一次，就会在「无证据」时凭空造出结论。</p>
 *
 * @param presetId 预设用例主键（回填到前端行）
 * @param cause    归因分类 code（{@code RoutingDiagnosisCauseEnum}）
 * @param summary  一句话结论（可直接展示）
 * @param suspects 疑似参数（{@code PARAMETER} 时非空；其余两态为空）
 * @param checks   协议级校验明细（PASS / FAIL / SKIP，证明查过哪些字段）
 * @param review   语义复核结论（可能不可用，见 {@link RoutingDiagnosisReviewItem}）
 */
public record RoutingDiagnosisResultItem(Long presetId,
                                         String cause,
                                         String summary,
                                         List<RoutingDiagnosisSuspectItem> suspects,
                                         List<RoutingDiagnosisCheckItem> checks,
                                         RoutingDiagnosisReviewItem review) {
}

package org.chobit.knot.svc.vo.routing;

/**
 * 一条协议级确定性校验的结果（证据：证明「查过哪些字段」）。
 *
 * @param path   请求体字段路径
 * @param rule   校验口径（如「必填且非空」「取值需在 0~2」）
 * @param status {@code PASS} / {@code FAIL} / {@code SKIP}（字段未提供且非必填 → SKIP，不充 PASS）
 * @param detail 失败原因或跳过原因；PASS 为 null
 */
public record RoutingDiagnosisCheckItem(String path,
                                        String rule,
                                        String status,
                                        String detail) {

    public static final String PASS = "PASS";
    public static final String FAIL = "FAIL";
    public static final String SKIP = "SKIP";

    public boolean failed() {
        return FAIL.equals(status);
    }
}

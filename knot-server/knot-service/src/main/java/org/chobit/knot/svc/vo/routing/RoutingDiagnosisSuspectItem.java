package org.chobit.knot.svc.vo.routing;

/**
 * 一个被怀疑导致失败的请求体参数。
 *
 * @param path   请求体字段路径（如 {@code messages[0].content} / {@code size}）
 * @param value  该字段的实际取值摘要（超长已截断；字段缺失为 null）
 * @param reason 判定依据（给人看的一句话，须说清怀疑它的理由）
 * @param source 依据来源：{@code ERROR_TEXT}（错误信息点名字段）/ {@code PROTOCOL_RULE}（协议必填或取值不满足）
 *               / {@code LLM}（复核模型指向）
 */
public record RoutingDiagnosisSuspectItem(String path,
                                          String value,
                                          String reason,
                                          String source) {
}

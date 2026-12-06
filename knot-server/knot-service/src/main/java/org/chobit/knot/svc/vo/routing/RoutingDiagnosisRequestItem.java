package org.chobit.knot.svc.vo.routing;

import java.util.Map;

/**
 * 一条失败用例的归因输入：请求侧原文 + 失败响应原文。
 *
 * @param presetId    预设用例主键（归因结果按它回填到前端行）
 * @param presetName  预设名（提示词里用于区分用例；可空）
 * @param protocol    接口协议 code（canonical）
 * @param httpStatus  网关/上游返回的 HTTP 状态；网络层失败为 null
 * @param requestBody 实际发出的请求体（已剔除 model，与调试抽屉口径一致）
 * @param responseBody 失败响应原文（网关错误体或上游错误原文；可空）
 * @param errorMessage 前端归一的错误摘要（网络错误时为中文提示；可空）
 */
public record RoutingDiagnosisRequestItem(Long presetId,
                                          String presetName,
                                          String protocol,
                                          Integer httpStatus,
                                          Map<String, Object> requestBody,
                                          String responseBody,
                                          String errorMessage) {
}

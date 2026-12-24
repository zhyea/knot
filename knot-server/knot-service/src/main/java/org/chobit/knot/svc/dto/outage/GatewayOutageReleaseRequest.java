package org.chobit.knot.svc.dto.outage;

import jakarta.validation.constraints.NotBlank;

/**
 * 手动恢复请求：解除「规则 × 模型 × 账户」的摘除状态，目标立即重新参与候选链。
 *
 * @param ruleCode    路由规则业务码
 * @param modelCode   供应商模型业务码
 * @param accountCode 供应商账户业务码
 */
public record GatewayOutageReleaseRequest(
        @NotBlank String ruleCode,
        @NotBlank String modelCode,
        @NotBlank String accountCode
) {
}

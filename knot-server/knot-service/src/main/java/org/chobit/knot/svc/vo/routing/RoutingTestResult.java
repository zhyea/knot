package org.chobit.knot.svc.vo.routing;

/**
 * 路由规则调试结果。
 *
 * @param targetProviderAccountCode 主展示账户码（绑定表派生的展示值；模型池目标为 null），
 *                                 与网关运行时实际选择的账户不承诺一致
 */
public record RoutingTestResult(
        Long matchedRuleId,
        String targetProviderAccountCode,
        Long targetModelId,
        String modelCode,
        String protocol,
        String status,
        String curl,
        Integer httpStatus,
        String responseBody,
        String errorMessage
) {
}

package org.chobit.knot.svc.vo.routing;

import java.util.List;

/**
 * 多维验证失败归因请求：一次提交一批**已失败**的用例。
 *
 * <p>前端在并发执行全部用例后，只把失败的用例送进来——成功用例不需要归因，
 * 也就不占归因通道的延迟与 token。</p>
 */
public record RoutingDiagnosisRequest(List<RoutingDiagnosisRequestItem> cases) {
}

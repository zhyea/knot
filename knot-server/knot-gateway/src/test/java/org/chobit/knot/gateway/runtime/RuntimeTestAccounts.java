package org.chobit.knot.gateway.runtime;

import org.chobit.knot.gateway.routing.ModelAccountResolver;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.chobit.knot.svc.vo.gateway.ModelAccountConfigVo;

import java.util.List;

/**
 * 测试用的账户解析替身：返回一个可用账户绑定，账户编码优先取候选上的 providerAccountCode。
 */
final class RuntimeTestAccounts {

    static final String DEFAULT_ACCOUNT = "acct-1";

    private RuntimeTestAccounts() {
    }

    static ModelAccountResolver single() {
        return single(DEFAULT_ACCOUNT);
    }

    static ModelAccountResolver single(String fallbackAccountCode) {
        return new ModelAccountResolver(null, null) {
            @Override
            public List<ModelAccountConfigVo> resolve(RoutingRuleTargetDto candidate) {
                String code = candidate != null && candidate.providerAccountCode() != null
                        ? candidate.providerAccountCode() : fallbackAccountCode;
                String modelCode = candidate == null ? null : candidate.targetCode();
                return List.of(new ModelAccountConfigVo(1L, modelCode, code, 100, 100, 1, null, null));
            }
        };
    }
}

package org.chobit.knot.gateway.routing;

import org.chobit.knot.common.constants.enums.EnabledStatusEnum;
import org.chobit.knot.gateway.service.GatewayConfigCacheService;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.chobit.knot.svc.vo.gateway.ModelAccountConfigVo;
import org.chobit.knot.svc.vo.gateway.ModelConfigVo;
import org.chobit.knot.svc.vo.gateway.ProviderAccountConfigVo;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 模型内账户选择：过滤出可用账户（绑定启用且账户启用），并按模型的账户选择策略给出尝试顺序。
 * 无状态、每请求独立抽样；无可用账户时返回空列表，由调用方跳过该模型候选。
 */
@Component
public class ModelAccountResolver {

    private final GatewayConfigCacheService dataService;
    private final ModelPoolSelection selection;

    public ModelAccountResolver(GatewayConfigCacheService dataService, ModelPoolSelection selection) {
        this.dataService = dataService;
        this.selection = selection;
    }

    public List<ModelAccountConfigVo> resolve(RoutingRuleTargetDto candidate) {
        if (candidate == null) {
            return List.of();
        }
        ModelConfigVo model = candidate.targetId() == null
                ? dataService.getModelByCode(candidate.targetCode())
                : dataService.getModelById(candidate.targetId());
        return resolve(model);
    }

    public List<ModelAccountConfigVo> resolve(ModelConfigVo model) {
        if (model == null || model.modelCode() == null) {
            return List.of();
        }
        List<ModelAccountConfigVo> available = new ArrayList<>();
        for (ModelAccountConfigVo binding : dataService.listModelAccountsByModelCode(model.modelCode())) {
            if (!EnabledStatusEnum.isEnabled(binding.status())) {
                continue;
            }
            ProviderAccountConfigVo account = dataService.getProviderAccountByCode(binding.providerAccountCode());
            if (account == null || !EnabledStatusEnum.isEnabled(account.status())) {
                continue;
            }
            available.add(binding);
        }
        String strategy = model.accountSelectionStrategy() == null || model.accountSelectionStrategy().isBlank()
                ? "WEIGHTED" : model.accountSelectionStrategy();
        return selection.order(available, strategy,
                b -> b.priority() == null ? 0 : b.priority(),
                b -> b.weight() == null ? 0 : b.weight(),
                b -> b.id() == null ? 0L : b.id(),
                b -> 0L);
    }
}

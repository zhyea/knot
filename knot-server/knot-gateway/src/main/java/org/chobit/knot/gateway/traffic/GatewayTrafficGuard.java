package org.chobit.knot.gateway.traffic;

import lombok.RequiredArgsConstructor;
import org.chobit.knot.common.constants.enums.QuotaWindowEnum;
import org.chobit.knot.common.constants.enums.TrafficResourceTypeEnum;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.chobit.knot.gateway.model.GatewayRoutingContext;
import org.chobit.knot.common.model.QuotaPolicy;
import org.chobit.knot.common.model.RateLimitPolicy;
import org.chobit.knot.gateway.model.ResolvedRouting;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 网关流量守卫：限流 + 限额。本类只做业务判定，策略来源 {@link TrafficPolicySource} 与计数存储 {@link TrafficCounterStore} 是可替换依赖。
 * 限流（模型 / 路由规则）：RPM 请求进入即 +1，超出即拒；TPM 事后累加，超限在后续请求上拦住。
 * 限额（应用 / 供应商账户 / 消费者）：窗口内 token 与成本上限，窗口由策略指定（分钟 / 小时 / 天 / 周 / 月），请求成功后才记账，上游失败与 failover 重试不消耗额度。
 */
@Component
@RequiredArgsConstructor
public class GatewayTrafficGuard {

    private final TrafficPolicySource policySource;
    private final TrafficCounterStore counterStore;
    private final TrafficCounterKeys counterKeys;

    /**
     * 创建一次请求的检查上下文：缓存同一请求内重复解析出来的供应商账户主键。
     */
    public TrafficCheckContext newContext() {
        return new TrafficCheckContext();
    }

    /**
     * 检查一次网关请求中固定不变的资源：应用、路由规则、消费者。
     *
     * @return 放行或首个被拒原因
     */
    public TrafficDecision checkRouting(ResolvedRouting routing) {
        return checkResources(routingResources(routing), Instant.now());
    }

    /**
     * 检查模型级限流（MODEL 资源）：RPM 计数 + TPM 只读判断，每模型候选只应调用一次。
     *
     * @return 放行或拒绝原因
     */
    public TrafficDecision checkModelRateLimit(RoutingRuleTargetDto target, TrafficCheckContext context) {
        if (target == null || target.targetId() == null) {
            return TrafficDecision.allow();
        }
        ResourceRef ref = new ResourceRef(TrafficResourceTypeEnum.MODEL.code(), target.targetId(), target.targetCode());
        TrafficPolicies policies = policySource.policiesOf(ref.type(), ref.id());
        RateLimitPolicy rateLimit = policies == null ? null : policies.rateLimitPolicy();
        return checkRateLimit(ref, rateLimit, Instant.now().toEpochMilli());
    }

    /**
     * 检查供应商账户额度（PROVIDER 资源，只读判断）：每个账户尝试前调用，拒绝时换同模型下一账户。
     *
     * @return 放行或拒绝原因
     */
    public TrafficDecision checkProviderQuota(RoutingRuleTargetDto target, TrafficCheckContext context) {
        if (target == null) {
            return TrafficDecision.allow();
        }
        Long providerId = resolveProviderId(target.providerAccountCode(), context);
        if (providerId == null) {
            return TrafficDecision.allow();
        }
        ResourceRef ref = new ResourceRef(TrafficResourceTypeEnum.PROVIDER.code(), providerId, target.providerAccountCode());
        TrafficPolicies policies = policySource.policiesOf(ref.type(), ref.id());
        List<QuotaPolicy> quotas = policies == null ? List.of() : policies.quotaPolicies();
        Instant now = Instant.now();
        for (QuotaPolicy quota : quotas) {
            TrafficDecision decision = checkQuota(ref, quota, now);
            if (!decision.allowed()) {
                return decision;
            }
        }
        return TrafficDecision.allow();
    }

    /**
     * 上游调用成功后记账：把本次用量累加到本请求命中的全部资源上。
     *
     * @param routing 已解析的路由（应用 / 规则 / 消费者）
     * @param target 实际调用成功的路由目标（模型 / 供应商）
     * @param usage  本次用量（token 与成本）
     * @param context 与频控检查共用的请求上下文
     */
    public void record(ResolvedRouting routing,
                       RoutingRuleTargetDto target,
                       TrafficUsage usage,
                       TrafficCheckContext context) {
        List<ResourceRef> refs = new ArrayList<>(routingResources(routing));
        refs.addAll(targetResources(target, context));
        Instant now = Instant.now();
        for (ResourceRef ref : refs) {
            TrafficPolicies policies = policySource.policiesOf(ref.type(), ref.id());
            if (policies != null) {
                accumulate(ref, policies, usage, now);
            }
        }
    }

    private TrafficDecision checkResources(List<ResourceRef> refs, Instant now) {
        long nowMillis = now.toEpochMilli();
        for (ResourceRef ref : refs) {
            TrafficResourceTypeEnum type = TrafficResourceTypeEnum.ofCode(ref.type());
            if (type == null) {
                continue;
            }
            TrafficPolicies policies = policySource.policiesOf(ref.type(), ref.id());
            RateLimitPolicy rateLimit = policies == null ? null : policies.rateLimitPolicy();
            if (type.supportsRateLimit()) {
                TrafficDecision decision = checkRateLimit(ref, rateLimit, nowMillis);
                if (!decision.allowed()) {
                    return decision;
                }
            }
            if (type.supportsQuota()) {
                List<QuotaPolicy> quotas = policies == null ? List.of() : policies.quotaPolicies();
                for (QuotaPolicy quota : quotas) {
                    TrafficDecision decision = checkQuota(ref, quota, now);
                    if (!decision.allowed()) {
                        return decision;
                    }
                }
            }
        }
        return TrafficDecision.allow();
    }

    /**
     * 限流：RPM 事前计数、TPM 只读判断（TPM 的用量在 {@link #record} 里累加）。
     */
    private TrafficDecision checkRateLimit(ResourceRef ref, RateLimitPolicy policy, long nowMillis) {
        if (policy == null) {
            return TrafficDecision.allow();
        }
        for (RateLimitDimension dimension : RateLimitDimension.ALL) {
            int limit = dimension.limitOf(policy);
            if (limit <= 0) {
                continue;
            }
            TrafficCounterKey key = counterKeys.rateLimit(ref.type(), ref.id(), dimension, nowMillis);
            long used = dimension.requestBased()
                    ? counterStore.addAndGet(key.key(), 1L, key.expireAtMillis())
                    : counterStore.get(key.key());
            boolean exceeded = dimension.requestBased() ? used > limit : used >= limit;
            if (exceeded) {
                // 用窗口结束时刻而非键的 TTL 告知重置时间：TTL 多留了一个窗口余量
                return reject(dimension.rejectReason(), ref, limit, used,
                        dimension.windowEndMillis(nowMillis), null);
            }
        }
        return TrafficDecision.allow();
    }

    /**
     * 限额：窗口内累计量，只读判断——上游失败的请求不消耗额度。
     */
    private TrafficDecision checkQuota(ResourceRef ref, QuotaPolicy policy, Instant now) {
        if (policy == null) {
            return TrafficDecision.allow();
        }
        QuotaWindowEnum window = QuotaWindowEnum.fromCode(policy.window());
        for (QuotaDimension dimension : QuotaDimension.ALL) {
            long limit = dimension.limitOf(policy);
            if (limit <= 0L) {
                continue;
            }
            TrafficCounterKey key = counterKeys.quota(ref.type(), ref.id(), dimension, window, policy.currency(), now);
            long used = counterStore.get(key.key());
            if (used >= limit) {
                String currency = dimension == QuotaDimension.COST ? policy.currency() : null;
                return reject(dimension.rejectReason(), ref, limit, used, key.expireAtMillis(), currency);
            }
        }
        return TrafficDecision.allow();
    }

    /**
     * 按资源所属层累加：限流层只累加 TPM，限额层累加 token 与成本。
     */
    private void accumulate(ResourceRef ref, TrafficPolicies policies, TrafficUsage usage, Instant now) {
        TrafficResourceTypeEnum type = TrafficResourceTypeEnum.ofCode(ref.type());
        if (type == null) {
            return;
        }
        if (type.supportsRateLimit()) {
            RateLimitPolicy rateLimit = policies.rateLimitPolicy();
            if (rateLimit != null && rateLimit.tpm() > 0 && usage.tokens() > 0L) {
                TrafficCounterKey key = counterKeys.rateLimit(ref.type(), ref.id(),
                        RateLimitDimension.TPM, now.toEpochMilli());
                counterStore.addAndGet(key.key(), usage.tokens(), key.expireAtMillis());
            }
        }
        if (!type.supportsQuota()) {
            return;
        }
        for (QuotaPolicy quota : policies.quotaPolicies()) {
            QuotaWindowEnum window = QuotaWindowEnum.fromCode(quota.window());
            if (quota.maxTokens() > 0L && usage.tokens() > 0L) {
                TrafficCounterKey key = counterKeys.quota(ref.type(), ref.id(),
                        QuotaDimension.TOKENS, window, null, now);
                counterStore.addAndGet(key.key(), usage.tokens(), key.expireAtMillis());
            }
            if (QuotaDimension.COST.limitOf(quota) > 0L
                    && usage.hasCost()
                    && usage.currency().equalsIgnoreCase(quota.currency())) {
                TrafficCounterKey key = counterKeys.quota(ref.type(), ref.id(),
                        QuotaDimension.COST, window, quota.currency(), now);
                counterStore.addAndGet(key.key(), QuotaDimension.toScaledAmount(usage.cost()), key.expireAtMillis());
            }
        }
    }

    private List<ResourceRef> routingResources(ResolvedRouting routing) {
        List<ResourceRef> refs = new ArrayList<>(3);
        if (routing == null) {
            return refs;
        }
        GatewayRoutingContext info = routing.routingContext();
        if (info != null && info.app() != null && info.app().id() != null) {
            // AppSnapshot.appId 装的是业务码 app_code（见 RoutingResolver 构造处），不是主键
            refs.add(new ResourceRef(TrafficResourceTypeEnum.APP.code(), info.app().id(), info.app().appId()));
        }
        if (routing.ruleId() != null) {
            refs.add(new ResourceRef(TrafficResourceTypeEnum.ROUTING_RULE.code(), routing.ruleId(), routing.ruleCode()));
        }
        GatewayRoutingContext.ConsumerSnapshot consumer = info == null ? null : info.consumer();
        if (routing.consumerId() != null) {
            refs.add(new ResourceRef(TrafficResourceTypeEnum.ROUTING_CONSUMER.code(),
                    routing.consumerId(), consumer == null ? null : consumer.code()));
        }
        return refs;
    }

    private List<ResourceRef> targetResources(RoutingRuleTargetDto target, TrafficCheckContext context) {
        List<ResourceRef> refs = new ArrayList<>(2);
        if (target == null) {
            return refs;
        }
        if (target.targetId() != null) {
            refs.add(new ResourceRef(TrafficResourceTypeEnum.MODEL.code(), target.targetId(), target.targetCode()));
        }
        Long providerId = resolveProviderId(target.providerAccountCode(), context);
        if (providerId != null) {
            refs.add(new ResourceRef(TrafficResourceTypeEnum.PROVIDER.code(), providerId, target.providerAccountCode()));
        }
        return refs;
    }

    /**
     * 供应商账户按 code 绑定策略，但受控资源列仍是账户主键 id，故这里解析成 id。
     */
    private Long resolveProviderId(String providerAccountCode, TrafficCheckContext context) {
        if (providerAccountCode == null) {
            return null;
        }
        return context.providerIds.computeIfAbsent(providerAccountCode, policySource::providerAccountIdOf);
    }

    private static TrafficDecision reject(TrafficRejectReason reason,
                                          ResourceRef ref,
                                          long limit,
                                          long used,
                                          long resetAtMillis,
                                          String currency) {
        return TrafficDecision.reject(reason, ref.type(), ref.code(), limit, used, resetAtMillis, currency);
    }

    /**
     * 受控资源引用：{@code id} 用于计数键，{@code code} 用于对外拒绝明细。
     */
    private record ResourceRef(String type, Long id, String code) {
    }

    /**
     * 单次请求的检查上下文：缓存供应商 code → id 的解析结果。
     */
    public static final class TrafficCheckContext {

        private final Map<String, Long> providerIds = new HashMap<>();
    }
}

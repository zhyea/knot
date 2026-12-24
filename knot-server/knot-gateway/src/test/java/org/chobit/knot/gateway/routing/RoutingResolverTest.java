package org.chobit.knot.gateway.routing;

import org.chobit.knot.common.constants.enums.ModelApiProtocolEnum;
import org.chobit.knot.common.constants.enums.ProxyErrorCodeEnum;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.chobit.knot.dal.entity.AppEntity;
import org.chobit.knot.dal.entity.ModelApiBindingEntity;
import org.chobit.knot.dal.entity.ModelEntity;
import org.chobit.knot.dal.entity.ModelPoolEntity;
import org.chobit.knot.dal.entity.ModelPoolItemEntity;
import org.chobit.knot.dal.entity.RoutingConsumerEntity;
import org.chobit.knot.dal.entity.RoutingRuleEntity;
import org.chobit.knot.dal.entity.RoutingRuleTargetEntity;
import org.mapstruct.factory.Mappers;
import org.chobit.knot.svc.converter.GatewayConfigConverter;
import org.chobit.knot.svc.service.GatewayConfigQueryService;
import org.chobit.knot.svc.vo.gateway.AppConfigVo;
import org.chobit.knot.svc.vo.gateway.ModelApiBindingConfigVo;
import org.chobit.knot.svc.vo.gateway.ModelConfigVo;
import org.chobit.knot.svc.vo.gateway.ModelPoolConfigVo;
import org.chobit.knot.svc.vo.gateway.ModelPoolItemConfigVo;
import org.chobit.knot.svc.vo.gateway.RoutingConsumerConfigVo;
import org.chobit.knot.svc.vo.gateway.RoutingRuleConfigVo;
import org.chobit.knot.svc.vo.gateway.RoutingRuleTargetConfigVo;
import org.chobit.knot.gateway.exception.GatewayAuthException;
import org.chobit.knot.gateway.exception.GatewayInvalidRequestException;
import org.chobit.knot.gateway.exception.GatewayUpstreamException;
import org.chobit.knot.gateway.load.ModelLoadKeys;
import org.chobit.knot.gateway.load.ModelLoadStore;
import org.chobit.knot.gateway.model.GatewayRoutingContext;
import org.chobit.knot.gateway.model.ResolvedRouting;
import org.chobit.knot.common.model.StickyPolicy;
import org.chobit.knot.gateway.service.GatewayConfigCacheService;
import org.chobit.knot.svc.service.support.ResourceTrafficPolicySupport;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 路由解析核心 {@link RoutingResolver} 的单测：候选解析、目标排序（PRIORITY / LEAST_LOAD）、
 * 模型池展开、池内粘性、协议过滤与各类拒绝路径。
 *
 * <p>替身全部手写（JDK25 + Mockito inline 不能 mock 具体类，项目亦不引 Mockito）：
 * {@link StubEntityCache} 继承 {@link GatewayConfigCacheService} 只覆写被调用的读取方法
 * （构造器的 mapper 形参经 JDK 动态代理占位——javac 对绑定方法引用接收者有显式空值检查，
 * 详见 {@link StubEntityCache} 注释）；{@link StubLoadStore} 实现 {@link ModelLoadStore}；
 * {@link FixedStickyRouting} 覆写粘性首选，免去对一致性 hash 内部结果的依赖；
 * {@link ModelPoolSelection} / {@link StickyRouting} / {@link ModelLoadKeys} 用真实实例。</p>
 */
class RoutingResolverTest {

    private static final String SECRET_KEY = "sk-0123456789abcdef0123456789abcdef";
    private static final String CONSUMER_CODE = "consumer-a";
    private static final String RULE_CODE = "rule-a";
    private static final String LOAD_KEY_PREFIX = "knot:test:MODEL:";

    private final StubEntityCache cache = new StubEntityCache();

    private RoutingResolver resolver() {
        return resolver(new StickyRouting(), Map.of());
    }

    private RoutingResolver resolver(StickyRouting stickyRouting, Map<String, Long> inflight) {
        return new RoutingResolver(cache, new ModelPoolSelection(new Random(42)),
                new StubLoadStore(inflight), new ModelLoadKeys("knot:test"), stickyRouting);
    }

    // ---------- 拒绝路径 ----------

    @Test
    void rejectsNonRoutingSecretKeyFormat() {
        baselineConsumerAndRule();

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().resolveByRule("bad-key", RULE_CODE, null, null, null));

        assertEquals("Invalid consumer API key", error.getMessage());
    }

    @Test
    void rejectsBlankRuleCode() {
        baselineConsumerAndRule();

        GatewayInvalidRequestException error = assertThrows(GatewayInvalidRequestException.class,
                () -> resolver().resolveByRule(SECRET_KEY, "  ", null, null, null));

        assertEquals("Rule header must not be blank", error.getMessage());
    }

    @Test
    void rejectsUnknownConsumer() {
        baselineConsumerAndRule();
        cache.consumer = null;

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals("Consumer API key not found", error.getMessage());
    }

    @Test
    void rejectsDisabledConsumer() {
        baselineConsumerAndRule();
        cache.consumer = CONVERTER.toConsumerVo(consumerEntity(0));

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals("Consumer is disabled", error.getMessage());
    }

    @Test
    void rejectsRuleNotAvailableForConsumer() {
        baselineConsumerAndRule();
        cache.rule = null;

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals("Routing rule is not available for this consumer", error.getMessage());
    }

    @Test
    void rejectsMissingBoundApp() {
        baselineConsumerAndRule();
        cache.app = null;

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals("Bound app not found", error.getMessage());
    }

    @Test
    void rejectsDisabledBoundApp() {
        baselineConsumerAndRule();
        cache.app = CONVERTER.toAppVo(appEntity(0));

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals("Bound app is disabled", error.getMessage());
    }

    @Test
    void rejectsRuleWithoutBoundApp() {
        baselineConsumerAndRule();
        RoutingRuleEntity unbound = ruleEntity(1, null, null);
        unbound.setAppId(null);
        unbound.setAppCode(null);
        cache.rule = CONVERTER.toRuleVo(unbound);
        cache.app = null;

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        // 种子 / 直写 SQL 绕过管理端校验时的兜底：可读鉴权失败，而不是 null key 进缓存抛 NPE
        assertEquals("Routing rule has no bound app", error.getMessage());
    }

    // ---------- requireRuleAccess：不解析候选、只做「key × 规则」鉴权 ----------

    @Test
    void requireRuleAccessRejectsRuleWithoutBoundApp() {
        baselineConsumerAndRule();
        RoutingRuleEntity unbound = ruleEntity(1, null, null);
        unbound.setAppId(null);
        unbound.setAppCode(null);
        cache.rule = CONVERTER.toRuleVo(unbound);
        cache.app = null;

        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().requireRuleAccess(SECRET_KEY, RULE_CODE));

        // 异步任务查询端点与正常请求共用 resolveAccess，两条路径必须同口径
        assertEquals("Routing rule has no bound app", error.getMessage());
    }

    @Test
    void requireRuleAccessPassesForUsablePair() {
        baselineConsumerAndRule();
        // 探针：鉴权不解析候选模型，故「没有任何可用目标」不影响它放行
        resolver().requireRuleAccess(SECRET_KEY, RULE_CODE);
    }

    @Test
    void requireRuleAccessSharesEveryRejectionWithResolveByRule() {
        baselineConsumerAndRule();
        assertThrows(GatewayAuthException.class, () -> resolver().requireRuleAccess("bad-key", RULE_CODE));
        assertThrows(GatewayInvalidRequestException.class, () -> resolver().requireRuleAccess(SECRET_KEY, "  "));

        baselineConsumerAndRule();
        cache.consumer = null;
        assertThrows(GatewayAuthException.class, () -> resolver().requireRuleAccess(SECRET_KEY, RULE_CODE));

        baselineConsumerAndRule();
        cache.consumer = CONVERTER.toConsumerVo(consumerEntity(0));
        assertThrows(GatewayAuthException.class, () -> resolver().requireRuleAccess(SECRET_KEY, RULE_CODE));

        baselineConsumerAndRule();
        cache.rule = null;
        assertThrows(GatewayAuthException.class, () -> resolver().requireRuleAccess(SECRET_KEY, RULE_CODE));

        baselineConsumerAndRule();
        cache.app = null;
        assertThrows(GatewayAuthException.class, () -> resolver().requireRuleAccess(SECRET_KEY, RULE_CODE));

        baselineConsumerAndRule();
        cache.app = CONVERTER.toAppVo(appEntity(0));
        GatewayAuthException error = assertThrows(GatewayAuthException.class,
                () -> resolver().requireRuleAccess(SECRET_KEY, RULE_CODE));
        assertEquals("Bound app is disabled", error.getMessage());
    }

    @Test
    void rejectsWhenNoEnabledTargetAvailable() {
        baselineConsumerAndRule();
        cache.targets = List.of();

        GatewayUpstreamException error = assertThrows(GatewayUpstreamException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals(ProxyErrorCodeEnum.NO_ROUTING_TARGET.code(), error.code());
    }

    @Test
    void rejectsWhenNoCandidateSupportsProtocol() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL", "m1", 100, true));
        cache.models.put("m1", model(11L, "m1"));

        GatewayUpstreamException error = assertThrows(GatewayUpstreamException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, ModelApiProtocolEnum.MESSAGES, null));

        assertEquals(ProxyErrorCodeEnum.NO_ROUTING_TARGET.code(), error.code());
        assertTrue(error.getMessage().contains("MESSAGES"), "错误信息应指出不被支持的协议");
    }

    // ---------- 目标排序 ----------

    @Test
    void pinsPrimaryTargetFirstAndOrdersRestByPriorityThenCode() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "b-model", 10, true),
                targetRow("MODEL", "c-model", 50, false),
                targetRow("MODEL", "a-model", 50, false));
        cache.models.put("b-model", model(1L, "b-model"));
        cache.models.put("c-model", model(2L, "c-model"));
        cache.models.put("a-model", model(3L, "a-model"));

        List<String> order = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals(List.of("b-model", "a-model", "c-model"), order,
                "主目标恒钉首位；其余优先级降序，同优先级按 targetCode 升序");
    }

    @Test
    void fallsBackToFirstTargetRowWhenNoneMarkedPrimary() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "x-model", 10, false),
                targetRow("MODEL", "y-model", 90, false));
        cache.models.put("x-model", model(1L, "x-model"));
        cache.models.put("y-model", model(2L, "y-model"));

        List<String> order = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals(List.of("x-model", "y-model"), order,
                "无主目标标记时首行钉首位，其余按策略排——主目标运维契约不依赖 priority 数值");
    }

    @Test
    void collapsesDuplicateRowsOfTheSameTarget() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "dup-model", 50, true),
                targetRow("MODEL", "dup-model", 50, true),
                targetRow("MODEL", "other-model", 10, false));
        cache.models.put("dup-model", model(1L, "dup-model"));
        cache.models.put("other-model", model(2L, "other-model"));

        List<String> order = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals(List.of("dup-model", "other-model"), order,
                "同一路由目标（targetCode + 类型）只保留一条");
    }

    @Test
    void leastLoadReordersRestByInflightButKeepsPrimaryFirst() {
        baselineConsumerAndRule();
        cache.rule = CONVERTER.toRuleVo(ruleEntity(1, "LEAST_LOAD", null));
        cache.targets = List.of(
                targetRow("MODEL", "primary-model", 10, true),
                targetRow("MODEL", "busy-model", 90, false),
                targetRow("MODEL", "idle-model", 20, false));
        cache.models.put("primary-model", model(1L, "primary-model"));
        cache.models.put("busy-model", model(2L, "busy-model"));
        cache.models.put("idle-model", model(3L, "idle-model"));

        Map<String, Long> inflight = new LinkedHashMap<>();
        inflight.put(LOAD_KEY_PREFIX + "primary-model", 7L);
        inflight.put(LOAD_KEY_PREFIX + "busy-model", 5L);
        inflight.put(LOAD_KEY_PREFIX + "idle-model", 0L);
        StubLoadStore store = new StubLoadStore(inflight);
        RoutingResolver leastLoadResolver = new RoutingResolver(cache,
                new ModelPoolSelection(new Random(42)), store, new ModelLoadKeys("knot:test"), new StickyRouting());

        List<String> order = codes(leastLoadResolver.resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals(List.of("primary-model", "idle-model", "busy-model"), order,
                "LEAST_LOAD：主目标不参与负载重排，其余按在途升序");
        assertEquals(List.of(LOAD_KEY_PREFIX + "busy-model", LOAD_KEY_PREFIX + "idle-model"), store.lastBatchKeys,
                "在途值批量预取只覆盖参与重排的非主目标");
    }

    // ---------- 模型池展开 ----------

    @Test
    void expandsPoolTargetIntoEnabledModelCandidatesWithPoolCode() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", null));
        cache.poolItems.put("pool-a", List.of(poolItem("m1", 20, 1), poolItem("m2", 10, 1)));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));

        ResolvedRouting resolved = resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null);

        assertEquals(List.of("m1", "m2"), codes(resolved), "池内按 PRIORITY 展开：优先级高者先行");
        RoutingRuleTargetDto first = resolved.candidateModels().get(0);
        assertEquals("pool-a", first.poolCode(), "池内展开的候选必须带出池 code（数仓归因用）");
        assertEquals("upstream-m1", first.upstreamModelCode(), "上游模型标识取自模型实体");
        assertEquals(11L, first.targetId(), "候选携带模型主键（下游取凭据/协议绑定用）");
    }

    @Test
    void skipsDisabledPoolItemsAndDisabledModels() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", null));
        cache.poolItems.put("pool-a", List.of(
                poolItem("m1", 10, 0),
                poolItem("m2", 20, 1),
                poolItem("m3", 30, 1)));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));
        cache.models.put("m3", model(13L, "m3", 0));

        assertEquals(List.of("m2"), codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null)),
                "停用条目与停用模型都不进候选链");
    }

    @Test
    void skipsDisabledPool() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", null, 0));

        GatewayUpstreamException error = assertThrows(GatewayUpstreamException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals(ProxyErrorCodeEnum.NO_ROUTING_TARGET.code(), error.code(), "停用的池整体不可用");
    }

    // ---------- 池内粘性 ----------

    @Test
    void stickyMovesPreferredCandidateToFrontOnly() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", stickyJson(true)));
        cache.poolItems.put("pool-a", List.of(poolItem("m1", 30, 1), poolItem("m2", 20, 1), poolItem("m3", 10, 1)));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));
        cache.models.put("m3", model(13L, "m3"));

        ResolvedRouting resolved = resolver(new FixedStickyRouting("m3"), Map.of())
                .resolveByRule(SECRET_KEY, RULE_CODE, "sticky-key", null, null);

        assertEquals(List.of("m3", "m1", "m2"), codes(resolved),
                "粘性只把命中候选置顶为首选，其余保持池策略原序作 failover 链");
    }

    @Test
    void stickyDisabledKeepsPoolStrategyOrder() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", null));
        cache.poolItems.put("pool-a", List.of(poolItem("m1", 30, 1), poolItem("m2", 20, 1), poolItem("m3", 10, 1)));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));
        cache.models.put("m3", model(13L, "m3"));

        ResolvedRouting resolved = resolver().resolveByRule(SECRET_KEY, RULE_CODE, "sticky-key", null, null);

        assertEquals(List.of("m1", "m2", "m3"), codes(resolved),
                "粘性未配置（默认关闭）时，即使传了粘性键也按池策略原序");
    }

    // ---------- 协议过滤 ----------

    @Test
    void filtersCandidatesByDeclaredProtocolBinding() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 10, true),
                targetRow("MODEL", "m2", 20, false),
                targetRow("MODEL", "m3", 30, false));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));
        cache.models.put("m3", model(13L, "m3"));
        cache.bindings.put(11L, List.of(binding("MESSAGES", 1)));
        cache.bindings.put(12L, List.of(binding("CHAT_COMPLETIONS", 1)));
        cache.bindings.put(13L, List.of(binding("MESSAGES", 0)));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, ModelApiProtocolEnum.MESSAGES, null));

        assertEquals(List.of("m1"), kept, "只保留显式声明且启用该协议绑定的模型；停用绑定不构成声明");
    }

    @Test
    void unrecognizedProtocolKeepsWholeCandidateChain() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 50, true),
                targetRow("MODEL", "m2", 50, false),
                targetRow("MODEL", "m3", 50, false));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));
        cache.models.put("m3", model(13L, "m3"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null));

        assertEquals(List.of("m1", "m2", "m3"), kept, "未识别协议不过滤，保持既有候选链");
    }

    // ---------- model_code 过滤 ----------

    @Test
    void filtersDirectModelTargetsByModelCode() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 50, true),
                targetRow("MODEL", "m2", 40, false),
                targetRow("MODEL", "m3", 30, false));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));
        cache.models.put("m3", model(13L, "m3"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "m2"));

        assertEquals(List.of("m2"), kept, "只保留 model_code 匹配的直挂目标，其余目标跳过");
    }

    @Test
    void filtersPoolCandidatesByModelCodeBeforeSelection() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", null));
        cache.poolItems.put("pool-a", List.of(poolItem("m1", 30, 1), poolItem("m2", 20, 1), poolItem("m3", 10, 1)));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));
        cache.models.put("m3", model(13L, "m3"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "m2"));

        assertEquals(List.of("m2"), kept, "池内模型同样按 model_code 过滤，过滤后仍按池策略排序");
    }

    @Test
    void stickyPreferredModelIsIgnoredWhenFilteredOutByModelCode() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", stickyJson(true)));
        cache.poolItems.put("pool-a", List.of(poolItem("m1", 30, 1), poolItem("m2", 20, 1)));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));

        List<String> kept = codes(resolver(new FixedStickyRouting("m1"), Map.of())
                .resolveByRule(SECRET_KEY, RULE_CODE, "sticky-key", null, "m2"));

        assertEquals(List.of("m2"), kept, "粘性首选被 model 过滤后不参与候选，仅剩匹配模型");
    }

    @Test
    void rejectsWhenNoCandidateMatchesModelCode() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL", "m1", 100, true));
        cache.models.put("m1", model(11L, "m1"));

        GatewayUpstreamException error = assertThrows(GatewayUpstreamException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "not-exist"));

        assertEquals(ProxyErrorCodeEnum.NO_ROUTING_TARGET.code(), error.code());
        assertTrue(error.getMessage().contains("not-exist"), "错误信息应指出未命中的 model");
    }

    @Test
    void blankModelKeepsWholeCandidateChain() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 50, true),
                targetRow("MODEL", "m2", 40, false));
        cache.models.put("m1", model(11L, "m1"));
        cache.models.put("m2", model(12L, "m2"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "  "));

        assertEquals(List.of("m1", "m2"), kept, "空白 model 视为未传，不过滤候选");
    }

    @Test
    void matchesUnifiedLogicalModelCodeOnDirectTargets() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 60, true),
                targetRow("MODEL", "m2", 50, false));
        cache.models.put("m1", model(11L, "m1", 1, "gpt-6-luna"));
        cache.models.put("m2", model(12L, "m2", 1, "other-model"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "gpt-6-luna"));

        assertEquals(List.of("m1"), kept, "请求统一模型 code 命中候选的 logicalModelCode");
    }

    @Test
    void filtersPoolCandidatesByUnifiedLogicalModelCode() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL_POOL", "pool-a", 50, true));
        cache.pools.put("pool-a", pool("pool-a", "PRIORITY", null));
        cache.poolItems.put("pool-a", List.of(poolItem("m1", 30, 1), poolItem("m2", 20, 1)));
        cache.models.put("m1", model(11L, "m1", 1, "gpt-5.2"));
        cache.models.put("m2", model(12L, "m2", 1, "gpt-6-luna"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "gpt-5.2"));

        assertEquals(List.of("m1"), kept, "池内模型同样按统一模型归属过滤");
    }

    @Test
    void compatibilityAllowsReplacementUnifiedModelCandidates() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 60, true),
                targetRow("MODEL", "m2", 50, false),
                targetRow("MODEL", "m3", 40, false));
        cache.models.put("m1", model(11L, "m1", 1, "gpt-5.2"));
        cache.models.put("m2", model(12L, "m2", 1, "gpt-6-luna"));
        cache.models.put("m3", model(13L, "m3", 1, "gpt-4o"));
        cache.compatibilities.put("gpt-5.2", List.of("gpt-6-luna"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "gpt-5.2"));

        assertEquals(List.of("m1", "m2"), kept, "请求兼容来源统一模型时命中自身与承接统一模型候选");
    }

    @Test
    void compatibilityIsDirectionalAndDoesNotApplyReverse() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 60, true),
                targetRow("MODEL", "m2", 50, false));
        cache.models.put("m1", model(11L, "m1", 1, "gpt-5.2"));
        cache.models.put("m2", model(12L, "m2", 1, "gpt-6-luna"));
        cache.compatibilities.put("gpt-5.2", List.of("gpt-6-luna"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "gpt-6-luna"));

        assertEquals(List.of("m2"), kept, "兼容关系单向：请求承接模型不接受来源模型候选");
    }

    @Test
    void rejectsWhenCompatibilityIsAbsentOrDisabled() {
        baselineConsumerAndRule();
        cache.targets = List.of(targetRow("MODEL", "m1", 100, true));
        cache.models.put("m1", model(11L, "m1", 1, "gpt-5.2"));

        GatewayUpstreamException error = assertThrows(GatewayUpstreamException.class,
                () -> resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "gpt-6-luna"));

        assertEquals(ProxyErrorCodeEnum.NO_ROUTING_TARGET.code(), error.code());
        assertTrue(error.getMessage().contains("gpt-6-luna"));
    }

    @Test
    void exactSupplierModelCodeTakesPrecedenceOverUnifiedCompatibility() {
        baselineConsumerAndRule();
        cache.targets = List.of(
                targetRow("MODEL", "m1", 60, true),
                targetRow("MODEL", "m2", 50, false));
        cache.models.put("m1", model(11L, "m1", 1, "gpt-5.2"));
        cache.models.put("m2", model(12L, "m2", 1, "gpt-6-luna"));
        cache.compatibilities.put("m1", List.of("gpt-6-luna"));

        List<String> kept = codes(resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, "m1"));

        assertEquals(List.of("m1"), kept, "请求命中供应商模型精确码时不按统一模型兼容扩散");
    }

    // ---------- 上下文与策略 ----------

    @Test
    void buildsRoutingContextAndPoliciesFromRuleConsumerApp() {
        baselineConsumerAndRule();
        cache.rule = CONVERTER.toRuleVo(ruleEntity(1, null, "{\"enabled\":true,\"maxAttempts\":3}"));
        cache.targets = List.of(targetRow("MODEL", "m1", 100, true));
        cache.models.put("m1", model(11L, "m1"));

        ResolvedRouting resolved = resolver().resolveByRule(SECRET_KEY, RULE_CODE, null, null, null);

        assertEquals(200L, resolved.ruleId());
        assertEquals(RULE_CODE, resolved.ruleCode());
        assertEquals(100L, resolved.consumerId());
        assertEquals(SECRET_KEY, resolved.secretKey());
        assertTrue(resolved.returnUsageDetail(), "消费者开启用量明细");
        GatewayRoutingContext context = resolved.routingContext();
        assertEquals("规则A", context.rule().name());
        assertEquals("chat", context.rule().appScenario());
        assertEquals("alice", context.rule().username());
        assertEquals(CONSUMER_CODE, context.consumer().code());
        assertEquals("app-a", context.app().appId());
        assertEquals("dept-a", context.app().deptCode());
        assertEquals("alice", context.consumerUser().username());
        assertEquals("bob", context.appOwner().username());
        assertEquals(3, resolved.retryPolicy().maxAttempts(), "规则级重试策略按 JSON 解析");
        assertFalse(resolved.effectiveEjectionPolicy().enabled(), "未配置摘除策略时走默认（关闭）");
    }

    // ---------- 夹具 ----------

    /**
     * 夹具一律「构造实体 → 过一遍真 Converter」，而不是直接 new record。
     *
     * <p>理由有两条，都不是图省事：①{@code RoutingRuleConfigVo} 有 19 个位置参数，
     * 手写全参构造器必然错位，且读代码时看不出「第 11 个 null 是哪个字段」；
     * 实体有 setter，意图一眼可读。②顺带把 {@link GatewayConfigConverter} 也覆盖到——
     * 它漏映射一个字段的表现正是「新字段读出来恒为 null」，只有走真 Converter 的夹具才能暴露。</p>
     *
     * <p>⚠ 测试源码<b>不在</b> {@code LayeringGuardTest} 的扫描范围（它只扫 {@code src/main/java}），
     * 所以这里 import {@code dal.entity} 是允许的：红线约束的是生产代码的边界，
     * 而不是禁止测试知道「数据长什么样」。</p>
     */
    private static final GatewayConfigConverter CONVERTER =
            Mappers.getMapper(GatewayConfigConverter.class);

    private void baselineConsumerAndRule() {
        cache.consumer = CONVERTER.toConsumerVo(consumerEntity(1));
        cache.rule = CONVERTER.toRuleVo(ruleEntity(1, null, null));
        cache.app = CONVERTER.toAppVo(appEntity(1));
    }

    /**
     * 基线实体：需要「只改一个字段」的用例从它出发改副本再转换。
     *
     * <p>⚠ 载体是 record 之后，{@code cache.consumer.setStatus(0)} 这种「基线 + 就地改一个字段」
     * 的写法不再成立：record 不可变。改为「取实体 → 改 → 重新投影」，
     * 语义反而更清楚——每个用例都拿到一份独立快照，不存在测试之间互相污染的可能。</p>
     */
    private static RoutingConsumerEntity consumerEntity(int status) {
        RoutingConsumerEntity consumer = new RoutingConsumerEntity();
        consumer.setId(100L);
        consumer.setConsumerCode(CONSUMER_CODE);
        consumer.setName("消费者A");
        consumer.setSecretKey(SECRET_KEY);
        consumer.setUserUsername("alice");
        consumer.setUserRealName("Alice");
        consumer.setReturnUsageDetail(Boolean.TRUE);
        consumer.setStatus(status);
        return consumer;
    }

    private static RoutingRuleEntity ruleEntity(int status, String selectionStrategy, String retryPolicy) {
        RoutingRuleEntity rule = new RoutingRuleEntity();
        rule.setId(200L);
        rule.setRuleCode(RULE_CODE);
        rule.setName("规则A");
        rule.setAppScenario("chat");
        rule.setUsername("alice");
        rule.setAppId(300L);
        rule.setAppCode("app-a");
        rule.setStatus(status);
        rule.setSelectionStrategy(selectionStrategy);
        rule.setRetryPolicy(retryPolicy);
        return rule;
    }

    private static AppEntity appEntity(int status) {
        AppEntity app = new AppEntity();
        app.setId(300L);
        app.setAppCode("app-a");
        app.setName("应用A");
        app.setDeptCode("dept-a");
        app.setOwnerUsername("bob");
        app.setOwnerRealName("Bob");
        app.setStatus(status);
        return app;
    }

    private static RoutingRuleTargetConfigVo targetRow(String type, String code, int priority, boolean primary) {
        RoutingRuleTargetEntity entity = new RoutingRuleTargetEntity();
        entity.setTargetType(type);
        entity.setTargetCode(code);
        entity.setTargetId(900L + priority);
        entity.setPriority(priority);
        entity.setPrimary(primary);
        entity.setTargetName("目标-" + code);
        entity.setModelType("CHAT");
        return CONVERTER.toTargetVo(entity);
    }

    private static ModelConfigVo model(long id, String code) {
        return model(id, code, 1);
    }

    private static ModelConfigVo model(long id, String code, int status) {
        return model(id, code, status, null);
    }

    private static ModelConfigVo model(long id, String code, int status, String logicalModelCode) {
        ModelEntity entity = new ModelEntity();
        entity.setId(id);
        entity.setModelCode(code);
        entity.setUpstreamModel("upstream-" + code);
        entity.setLogicalModelCode(logicalModelCode);
        entity.setModelType("CHAT");
        entity.setProviderAccountCode("pa-" + code);
        entity.setStatus(status);
        return CONVERTER.toModelVo(entity);
    }

    private static ModelPoolConfigVo pool(String poolCode, String strategy, String stickyPolicyJson) {
        return pool(poolCode, strategy, stickyPolicyJson, 1);
    }

    private static ModelPoolConfigVo pool(String poolCode, String strategy, String stickyPolicyJson, int status) {
        ModelPoolEntity pool = new ModelPoolEntity();
        pool.setId(400L);
        pool.setPoolCode(poolCode);
        pool.setSelectionStrategy(strategy);
        pool.setStickyPolicy(stickyPolicyJson);
        pool.setStatus(status);
        return CONVERTER.toModelPoolVo(pool);
    }

    private static ModelPoolItemConfigVo poolItem(String modelCode, int priority, int status) {
        ModelPoolItemEntity item = new ModelPoolItemEntity();
        item.setId(1000L + priority);
        item.setPoolCode("pool-a");
        item.setModelCode(modelCode);
        item.setPriority(priority);
        item.setWeight(100);
        item.setStatus(status);
        item.setModelName("模型-" + modelCode);
        return CONVERTER.toModelPoolItemVo(item);
    }

    private static ModelApiBindingConfigVo binding(String protocol, int status) {
        ModelApiBindingEntity entity = new ModelApiBindingEntity();
        entity.setProtocol(protocol);
        entity.setStatus(status);
        return CONVERTER.toApiBindingVo(entity);
    }

    private static String stickyJson(boolean enabled) {
        return "{\"enabled\":" + enabled + ",\"headerName\":\"X-Knot-Sticky-Key\"}";
    }

    private static List<String> codes(ResolvedRouting resolved) {
        return resolved.candidateModels().stream()
                .map(RoutingRuleTargetDto::targetCode)
                .toList();
    }

    /**
     * 数据桩：只覆写 {@link RoutingResolver} 实际调用的缓存读取方法。
     *
     * <p>2026-10-31 之后本类不再注入 Mapper：数据来源是 {@code GatewayConfigQueryService}，
     * 本替身覆写了全部读取方法，缓存 loader 永不触发。</p>
     */
    static final class StubEntityCache extends GatewayConfigCacheService {

        private RoutingConsumerConfigVo consumer;
        private RoutingRuleConfigVo rule;
        private AppConfigVo app;
        private List<RoutingRuleTargetConfigVo> targets = List.of();
        private final Map<String, ModelConfigVo> models = new LinkedHashMap<>();
        private final Map<String, ModelPoolConfigVo> pools = new LinkedHashMap<>();
        private final Map<String, List<ModelPoolItemConfigVo>> poolItems = new LinkedHashMap<>();
        private final Map<Long, List<ModelApiBindingConfigVo>> bindings = new LinkedHashMap<>();
        private final Map<String, List<String>> compatibilities = new LinkedHashMap<>();

        StubEntityCache() {
            // 本替身覆写了全部读取方法，缓存 loader 永不触发；但 GatewayConfigQueryService 的
            // 构造器参数在 super(...) 里要建方法引用（configQuery::getAppById），javac 会插入
            // Objects.requireNonNull，所以 configQuery 本身不能为 null，只能给一个"字段全空"的实例。
            super(new GatewayConfigQueryService(null, null, null, null, null, null, null, null, null,
                            null, null, null, CONVERTER),
                    new ResourceTrafficPolicySupport(null, null, null, null),
                    // 刷新执行器：本替身覆写了全部读取方法，refreshAfterWrite 永不触发
                    Runnable::run);
        }

        @Override
        public RoutingConsumerConfigVo getConsumerBySecretKey(String secretKey) {
            return consumer;
        }

        @Override
        public RoutingRuleConfigVo getEnabledRuleByConsumerCodeAndCode(String consumerCode, String ruleCode) {
            return rule;
        }

        @Override
        public AppConfigVo getAppById(Long id) {
            return app;
        }

        @Override
        public List<RoutingRuleTargetConfigVo> listTargetsByRuleCode(String ruleCode) {
            return targets;
        }

        @Override
        public ModelConfigVo getModelByCode(String modelCode) {
            return models.get(modelCode);
        }

        @Override
        public ModelPoolConfigVo getModelPoolByCode(String poolCode) {
            return pools.get(poolCode);
        }

        @Override
        public List<ModelPoolItemConfigVo> listModelPoolItemsByPoolCode(String poolCode) {
            return poolItems.getOrDefault(poolCode, List.of());
        }

        @Override
        public List<ModelApiBindingConfigVo> listApiBindingsByModelId(Long modelId) {
            return bindings.getOrDefault(modelId, List.of());
        }

        @Override
        public List<String> listCompatibleLogicalModelCodes(String logicalModelCode) {
            return compatibilities.getOrDefault(logicalModelCode, List.of());
        }
    }

    /** 在途计量桩：记录最近一次批量读取的键集合（保序），按配置返回在途值 */
    static final class StubLoadStore implements ModelLoadStore {

        private final Map<String, Long> inflight;
        private List<String> lastBatchKeys = List.of();

        StubLoadStore(Map<String, Long> inflight) {
            this.inflight = inflight;
        }

        @Override
        public String id() {
            return "stub";
        }

        @Override
        public long enter(String key) {
            throw new UnsupportedOperationException("选路热路径只读在途值");
        }

        @Override
        public long leave(String key) {
            throw new UnsupportedOperationException("选路热路径只读在途值");
        }

        @Override
        public long inflight(String key) {
            return inflight.getOrDefault(key, 0L);
        }

        @Override
        public Map<String, Long> inflightBatch(List<String> keys) {
            lastBatchKeys = List.copyOf(keys);
            Map<String, Long> result = new LinkedHashMap<>();
            for (String key : keys) {
                result.put(key, inflight.getOrDefault(key, 0L));
            }
            return result;
        }
    }


    /** 粘性桩：固定返回指定首选，免于测试依赖一致性 hash 的内部结果 */
    static final class FixedStickyRouting extends StickyRouting {

        private final String preferred;

        FixedStickyRouting(String preferred) {
            this.preferred = preferred;
        }

        @Override
        public String preferred(Collection<String> candidates, StickyPolicy policy, String stickyKey) {
            return preferred;
        }
    }
}

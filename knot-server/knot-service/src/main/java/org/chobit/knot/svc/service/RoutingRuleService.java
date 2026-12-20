package org.chobit.knot.svc.service;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.chobit.knot.common.constants.enums.EnabledStatusEnum;
import org.chobit.knot.common.constants.enums.ModelPoolSelectionStrategyEnum;
import org.chobit.knot.common.constants.enums.RouteTargetTypeEnum;
import org.chobit.knot.common.constants.enums.TrafficResourceTypeEnum;
import org.chobit.knot.common.util.TextSupport;
import org.chobit.knot.svc.dto.routing.RoutingRuleDto;
import org.chobit.knot.svc.dto.routing.RoutingRuleTargetDto;
import org.chobit.knot.dal.entity.AppEntity;
import org.chobit.knot.dal.entity.ModelEntity;
import org.chobit.knot.dal.entity.ModelPoolEntity;
import org.chobit.knot.dal.entity.RoutingConsumerEntity;
import org.chobit.knot.dal.entity.RoutingRuleEntity;
import org.chobit.knot.dal.entity.RoutingRuleTargetEntity;
import org.chobit.knot.common.error.BusinessException;
import org.chobit.knot.common.error.ErrorCode;
import org.chobit.knot.dal.mapper.AppMapper;
import org.chobit.knot.dal.mapper.LogicalModelMapper;
import org.chobit.knot.dal.mapper.ModelMapper;
import org.chobit.knot.dal.mapper.ModelPoolMapper;
import org.chobit.knot.dal.mapper.RoutingConsumerMapper;
import org.chobit.knot.dal.mapper.RoutingRuleMapper;
import org.chobit.knot.dal.mapper.RoutingRuleTargetMapper;
import org.chobit.knot.common.model.PageRequest;
import org.chobit.knot.common.model.PageResult;
import org.chobit.knot.common.model.QuotaPolicy;
import org.chobit.knot.common.model.RateLimitPolicy;
import org.chobit.knot.common.model.EjectionPolicy;
import org.chobit.knot.common.model.RetryPolicy;
import org.chobit.knot.svc.model.TrafficPolicies;
import org.chobit.knot.svc.vo.routing.RoutingRuleItem;
import org.chobit.knot.svc.vo.routing.RoutingRuleTargetItem;
import org.chobit.knot.svc.service.support.CodeBindingSupport;
import org.chobit.knot.svc.service.support.ResourceTrafficPolicySupport;
import org.chobit.knot.svc.service.support.AuditSnapshotSupport;
import org.chobit.knot.common.util.JsonKit;
import org.chobit.knot.common.util.tools.RoutingRuleCodeGenerator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


@Service
public class RoutingRuleService {

    private static final int RULE_CODE_MAX_LEN = 64;
    /**
     * 规则级目标选择策略白名单：复用池级枚举，但只接受路由目标排序已实现的两种。
     * 池级的 WEIGHTED / RANDOM 在规则层没有语义（会被静默当成 PRIORITY），故写入口直接拒。
     */
    private static final Set<String> RULE_LEVEL_STRATEGIES = Set.of(
        ModelPoolSelectionStrategyEnum.PRIORITY.code(),
        ModelPoolSelectionStrategyEnum.LEAST_LOAD.code()
    );

    private final RoutingRuleMapper routingRuleMapper;
    private final RoutingRuleTargetMapper routingRuleTargetMapper;
    private final RoutingConsumerMapper routingConsumerMapper;
    private final ModelMapper modelMapper;
    private final ModelPoolMapper modelPoolMapper;
    private final AppMapper appMapper;
    private final LogicalModelMapper logicalModelMapper;
    private final ResourceTrafficPolicySupport trafficPolicySupport;

    public RoutingRuleService(RoutingRuleMapper routingRuleMapper,
                              RoutingRuleTargetMapper routingRuleTargetMapper,
                              RoutingConsumerMapper routingConsumerMapper,
                              ModelMapper modelMapper,
                              ModelPoolMapper modelPoolMapper,
                              AppMapper appMapper,
                              LogicalModelMapper logicalModelMapper,
                              ResourceTrafficPolicySupport trafficPolicySupport) {
        this.routingRuleMapper = routingRuleMapper;
        this.routingRuleTargetMapper = routingRuleTargetMapper;
        this.routingConsumerMapper = routingConsumerMapper;
        this.modelMapper = modelMapper;
        this.modelPoolMapper = modelPoolMapper;
        this.appMapper = appMapper;
        this.logicalModelMapper = logicalModelMapper;
        this.trafficPolicySupport = trafficPolicySupport;
    }

    public PageResult<RoutingRuleItem> list(PageRequest pageRequest) {
        return list(pageRequest, null);
    }

    /**
     * 列表只下发列表页要渲染的字段：限流 / 额度、重试、摘除、目标选择策略一律留给
     * 详情接口（{@link #getById(Long)}），既省掉一次 {@code kb_resource_traffic_policies}
     * 批查询，也不让响应体背着用不到的配置。
     */
    public PageResult<RoutingRuleItem> list(PageRequest pageRequest, String keyword) {
        return list(pageRequest, keyword, false, null);
    }

    /**
     * 列表查询：{@code mineOnly} 为 true 时只返回归属用户名等于当前登录用户名的规则；
     * 当前登录用户名为空时返回空页，不降级成全部。
     */
    public PageResult<RoutingRuleItem> list(PageRequest pageRequest, String keyword,
                                            boolean mineOnly, String currentUsername) {
        String mineUsername = TextSupport.blankToNull(currentUsername);
        if (mineOnly && mineUsername == null) {
            return PageResult.of(List.of(), 0L, pageRequest.pageNum(), pageRequest.pageSize());
        }
        String ownerFilter = mineOnly ? mineUsername : null;
        try (Page<?> ignored = PageHelper.startPage(pageRequest.pageNum(), pageRequest.pageSize())) {
            PageInfo<RoutingRuleEntity> pageInfo = new PageInfo<>(routingRuleMapper.list(
                TextSupport.blankToNull(keyword),
                ownerFilter
            ));
            List<RoutingRuleItem> items = toItems(pageInfo.getList());
            return PageResult.of(items, pageInfo.getTotal(), pageRequest.pageNum(), pageRequest.pageSize());
        }
    }

    public RoutingRuleDto getById(Long id) {
        RoutingRuleEntity entity = routingRuleMapper.getById(id);
        if (entity == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "路由规则不存在");
        }
        return enrich(entity);
    }

    /**
     * 操作日志用的路由规则快照：{@code @OperationLog} 的 SpEL 在方法前后各取一次，
     * 规则不存在时返回 {@code null}——审计采集永远不得改变业务请求的结果。
     */
    public Map<String, Object> routingRuleAuditSnapshot(Long id) {
        return AuditSnapshotSupport.capture(id, key -> JsonKit.toMaskedMap(getById(key)));
    }

    public boolean isRuleCodeAvailable(String ruleCode, Long excludeId) {
        String normalized = normalizeRuleCode(ruleCode);
        if (normalized.isEmpty()) {
            return false;
        }
        Long count = routingRuleMapper.countByRuleCode(normalized, excludeId);
        return count == null || count == 0;
    }

    @Transactional
    public RoutingRuleDto create(RoutingRuleDto request) {
        RoutingRuleDto normalized = ensureGeneratedFieldsForCreate(request);
        validateForSave(normalized, null);
        RoutingRuleEntity entity = toEntity(normalized);
        entity.setStatus(EnabledStatusEnum.codeOf(normalized.enabled()));
        routingRuleMapper.insert(entity);
        saveTargets(entity.getId(), normalized.targets());
        trafficPolicySupport.save(TrafficResourceTypeEnum.ROUTING_RULE.code(), entity.getId(),
            normalized.rateLimitPolicy(), normalized.quotaPolicies());
        return getById(entity.getId());
    }

    @Transactional
    public RoutingRuleDto update(Long id, RoutingRuleDto request) {
        RoutingRuleDto existing = getById(id);
        // 规则编码一旦被引用（有路由目标或限流绑定）就不许改：绑定列存 code，改码后目标与限流静默掉绑
        CodeBindingSupport.requireCodeChangeAllowed(existing.ruleCode(), request.ruleCode(),
            countCodeBindings(existing.ruleCode()), "路由规则编码");
        validateForSave(request, id);
        RoutingRuleEntity entity = toEntity(request);
        entity.setId(id);
        entity.setStatus(EnabledStatusEnum.codeOf(request.enabled()));
        routingRuleMapper.update(entity);
        saveTargets(id, request.targets());
        trafficPolicySupport.save(TrafficResourceTypeEnum.ROUTING_RULE.code(), id,
            request.rateLimitPolicy(), request.quotaPolicies());
        return getById(id);
    }

    /**
     * Updates the routing rule enabled status only.
     */
    @Transactional
    public RoutingRuleDto updateStatus(Long id, boolean enabled) {
        RoutingRuleDto existing = getById(id);
        RoutingRuleDto request = new RoutingRuleDto(
            existing.id(),
            existing.ruleCode(),
            existing.name(),
            existing.appScenario(),
            existing.consumerCode(),
            existing.consumerName(),
            existing.appId(),
            existing.appName(),
            existing.username(),
            existing.userRealName(),
            existing.logicalModelCode(),
            existing.logicalModelName(),
            enabled,
            existing.targets(),
            existing.rateLimitPolicy(),
            existing.quotaPolicies(),
            existing.retryPolicy(),
            existing.ejectionPolicy(),
            existing.selectionStrategy(),
            existing.createdAt(),
            existing.updatedAt(),
            existing.boundCount()
        );
        validateForSave(request, id);
        routingRuleMapper.updateStatus(id, EnabledStatusEnum.codeOf(enabled));
        return getById(id);
    }

    /**
     * 逻辑删除：{@code is_deleted = 1} 且 {@code status = 0}，不做物理删除。
     * 行仍留在列表里（Mapper 层 order by 沉到末尾），可 {@link #restoreRule(Long)} 恢复。
     * 运行时解析 {@code getEnabledByConsumerCodeAndRuleCode} 已过滤 {@code is_deleted = 0}，删除即刻下线。
     */
    @Transactional
    public void deleteRule(Long id) {
        RoutingRuleEntity existing = routingRuleMapper.getByIdIncludingDeleted(id);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "路由规则不存在");
        }
        if (Integer.valueOf(1).equals(existing.getIsDeleted())) {
            throw new BusinessException(ErrorCode.CONFLICT, "路由规则已删除，请勿重复删除");
        }
        // 条件更新（where is_deleted = 0）：影响 0 行说明已被并发删除
        if (routingRuleMapper.logicalDelete(id) == 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "路由规则删除失败，请刷新后重试");
        }
    }

    /**
     * 恢复已逻辑删除的路由规则：只清 {@code is_deleted}，{@code status} 保持停用，需显式启用才生效。
     * {@code rule_code} 唯一性按物理行判定（{@code uk_routing_rules_code} 不区分 {@code is_deleted}），
     * 删除后同编码无法新建，只能恢复。
     */
    @Transactional
    public RoutingRuleDto restoreRule(Long id) {
        RoutingRuleEntity existing = routingRuleMapper.getByIdIncludingDeleted(id);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "路由规则不存在");
        }
        if (!Integer.valueOf(1).equals(existing.getIsDeleted())) {
            throw new BusinessException(ErrorCode.CONFLICT, "路由规则未删除，无需恢复");
        }
        if (routingRuleMapper.restore(id) == 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "路由规则恢复失败，请刷新后重试");
        }
        return getById(id);
    }

    private List<RoutingRuleItem> toItems(List<RoutingRuleEntity> entities) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }
        List<String> ruleCodes = entities.stream().map(RoutingRuleEntity::getRuleCode).toList();
        Map<String, List<RoutingRuleTargetDto>> targetsByRule = loadTargetsByRuleCodes(ruleCodes);
        List<RoutingRuleItem> result = new ArrayList<>();
        for (RoutingRuleEntity entity : entities) {
            List<RoutingRuleTargetDto> targets =
                targetsByRule.getOrDefault(entity.getRuleCode(), List.of());
            result.add(new RoutingRuleItem(
                entity.getId(),
                entity.getRuleCode(),
                entity.getName(),
                entity.getAppScenario(),
                entity.getConsumerCode(),
                entity.getConsumerName(),
                entity.getAppId(),
                entity.getAppName(),
                entity.getUsername(),
                entity.getUserRealName(),
                entity.getLogicalModelCode(),
                entity.getLogicalModelName(),
                EnabledStatusEnum.isEnabled(entity.getStatus()),
                Integer.valueOf(1).equals(entity.getIsDeleted()),
                targets.stream().map(RoutingRuleService::toTargetItem).toList(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
            ));
        }
        return result;
    }

    private static RoutingRuleTargetItem toTargetItem(RoutingRuleTargetDto dto) {
        return new RoutingRuleTargetItem(
            dto.targetType(),
            dto.targetId(),
            dto.targetCode(),
            dto.targetName(),
            dto.modelType(),
            dto.providerAccountCode(),
            dto.priority(),
            dto.primary()
        );
    }

    private RoutingRuleDto enrich(RoutingRuleEntity entity) {
        Map<String, List<RoutingRuleTargetDto>> targetsByRule =
            loadTargetsByRuleCodes(List.of(entity.getRuleCode()));
        TrafficPolicies traffic =
            trafficPolicySupport.load(TrafficResourceTypeEnum.ROUTING_RULE.code(), entity.getId());
        return toDto(entity,
            targetsByRule.getOrDefault(entity.getRuleCode(), List.of()),
            traffic);
    }

    private RoutingRuleDto toDto(RoutingRuleEntity entity,
                                 List<RoutingRuleTargetDto> targets,
                                 TrafficPolicies traffic) {
        RateLimitPolicy rate = traffic != null ? traffic.rateLimitPolicy() : null;
        List<QuotaPolicy> quotas = traffic != null ? traffic.quotaPolicies() : List.of();
        return new RoutingRuleDto(
            entity.getId(),
            entity.getRuleCode(),
            entity.getName(),
            entity.getAppScenario(),
            entity.getConsumerCode(),
            entity.getConsumerName(),
            entity.getAppId(),
            entity.getAppName(),
            entity.getUsername(),
            entity.getUserRealName(),
            entity.getLogicalModelCode(),
            entity.getLogicalModelName(),
            EnabledStatusEnum.isEnabled(entity.getStatus()),
            targets,
            rate,
            quotas,
            RetryPolicy.parse(entity.getRetryPolicy()),
            EjectionPolicy.parse(entity.getEjectionPolicy()),
            normalizeSelectionStrategy(entity.getSelectionStrategy()),
            entity.getCreatedAt(),
            entity.getUpdatedAt(),
            codeBoundCount(targets, rate)
        );
    }

    /**
     * 规则编码的绑定处数：路由目标行（kb_routing_rule_targets.rule_code）+ 限流行
     * （限流只落 kb_resource_traffic_policies 聚合行，resource_type='ROUTING_RULE'，无额度子表）。
     * 展示侧由已加载的行直接派生，不单独发 count 查询；写路径拦截以 {@link #countCodeBindings(String)} 的库内计数为准。
     */
    private static long codeBoundCount(List<RoutingRuleTargetDto> targets, RateLimitPolicy rate) {
        long targetCount = targets == null ? 0L : targets.size();
        return targetCount + (rate != null ? 1L : 0L);
    }

    /**
     * 库内真实计数：规则编码被多少行按 code 引用。改码守卫用（含已停用策略留下的聚合行）。
     */
    private long countCodeBindings(String ruleCode) {
        return CodeBindingSupport.countOf(routingRuleMapper.countTargetsByRuleCode(ruleCode))
            + trafficPolicySupport.countBindings(TrafficResourceTypeEnum.ROUTING_RULE.code(), ruleCode);
    }

    /**
     * 目标选择策略归一：未知 / 空白一律抛错，不做静默回退。
     * {@code kb_routing_rules.selection_strategy} 为 NOT NULL DEFAULT 'PRIORITY'，写入入口已强校验，库中值保证合法；与模型池的 WEIGHTED 默认由各自 schema 默认值表达。
     */
    private static String normalizeSelectionStrategy(String code) {
        return ModelPoolSelectionStrategyEnum.requireCode(code, "unsupported selection strategy: " + code);
    }

    private Map<String, List<RoutingRuleTargetDto>> loadTargetsByRuleCodes(List<String> ruleCodes) {
        if (ruleCodes == null || ruleCodes.isEmpty()) {
            return Map.of();
        }
        Map<String, List<RoutingRuleTargetDto>> result = new HashMap<>();
        for (RoutingRuleTargetEntity entity : routingRuleTargetMapper.listByRuleCodes(ruleCodes)) {
            result.computeIfAbsent(entity.getRuleCode(), k -> new ArrayList<>()).add(toTargetDto(entity));
        }
        return result;
    }

    private RoutingRuleTargetDto toTargetDto(RoutingRuleTargetEntity entity) {
        return new RoutingRuleTargetDto(
            entity.getTargetType(),
            entity.getTargetId(),
            entity.getTargetCode(),
            null,
            entity.getTargetName(),
            entity.getModelType(),
            entity.getProviderAccountCode(),
            entity.getPriority() != null ? entity.getPriority() : 100,
            Boolean.TRUE.equals(entity.getPrimary()),
            null
        );
    }

    /**
     * 路由目标整表替换：按 {@code ruleCode} 先删后插。
     */
    private void saveTargets(Long ruleId, List<RoutingRuleTargetDto> targets) {
        RoutingRuleEntity rule = routingRuleMapper.getById(ruleId);
        if (rule == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "路由规则不存在");
        }
        String ruleCode = rule.getRuleCode();
        routingRuleTargetMapper.deleteByRuleCode(ruleCode);
        if (targets == null) {
            return;
        }
        for (RoutingRuleTargetDto target : targets) {
            RoutingRuleTargetEntity entity = new RoutingRuleTargetEntity();
            entity.setRuleCode(ruleCode);
            entity.setTargetType(targetTypeCodeOf(target));
            entity.setTargetCode(resolveTargetCode(target));
            entity.setPriority(target.priority());
            entity.setPrimary(target.primary());
            routingRuleTargetMapper.insert(entity);
        }
    }

    /**
     * 解析路由目标的业务 code：只接受提交方直传的 {@code targetCode}
     * （前端 options loader 已改为返回 code）；缺失直接拒绝。
     */
    private String resolveTargetCode(RoutingRuleTargetDto target) {
        String targetCode = target.targetCode();
        if (targetCode == null || targetCode.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "routing target code is required");
        }
        return targetCode.trim();
    }

    private RoutingRuleDto ensureGeneratedFieldsForCreate(RoutingRuleDto request) {
        String ruleCode = normalizeRuleCode(request.ruleCode());
        if (!ruleCode.isEmpty()) {
            return request;
        }
        return new RoutingRuleDto(
            request.id(),
            generateUniqueRuleCode(),
            request.name(),
            request.appScenario(),
            request.consumerCode(),
            request.consumerName(),
            request.appId(),
            request.appName(),
            request.username(),
            request.userRealName(),
            request.logicalModelCode(),
            request.logicalModelName(),
            request.enabled(),
            request.targets(),
            request.rateLimitPolicy(),
            request.quotaPolicies(),
            request.retryPolicy(),
            request.ejectionPolicy(),
            request.selectionStrategy(),
            request.createdAt(),
            request.updatedAt(),
            request.boundCount()
        );
    }

    private String generateUniqueRuleCode() {
        for (int i = 0; i < 10; i++) {
            String code = RoutingRuleCodeGenerator.generate();
            if (isRuleCodeAvailable(code, null)) {
                return code;
            }
        }
        throw new BusinessException(ErrorCode.CONFLICT, "无法生成唯一规则编码，请重试");
    }

    private void validateForSave(RoutingRuleDto request, Long excludeId) {
        String ruleCode = normalizeRuleCode(request.ruleCode());
        if (ruleCode.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请填写规则编码");
        }
        if (ruleCode.length() > RULE_CODE_MAX_LEN) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                "规则编码不能超过 " + RULE_CODE_MAX_LEN + " 个字符");
        }
        if (!isRuleCodeAvailable(ruleCode, excludeId)) {
            throw new BusinessException(ErrorCode.CONFLICT,
                "规则编码「" + ruleCode + "」已存在，请更换后重试");
        }
        if (request.consumerCode() != null && !request.consumerCode().isBlank()) {
            RoutingConsumerEntity consumer = routingConsumerMapper.getByCode(request.consumerCode().trim());
            if (consumer == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "消费者不存在");
            }
            if (request.enabled() && !EnabledStatusEnum.isEnabled(consumer.getStatus())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "消费者未启用");
            }
        }
        if (request.appId() != null) {
            AppEntity app = appMapper.getById(request.appId());
            if (app == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "绑定应用不存在");
            }
            // ⭐ 启用态与消费者同口径（见上方 consumer 分支）：绑定的应用必须已启用。
            // 只判「存在」会让规则保存成功、运行时却在 RoutingResolver 被 "Bound app is disabled"
            // 挡住，属于「启用即可用」契约的静默破口（2026-11-10 补强）。
            if (request.enabled() && !EnabledStatusEnum.isEnabled(app.getStatus())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "绑定应用未启用");
            }
        }
        // 统一模型非必填；传了则必须是有效 code（与 RoutingTestPresetService 同口径）
        if (request.logicalModelCode() != null && !request.logicalModelCode().isBlank()
            && logicalModelMapper.getByCode(request.logicalModelCode().trim()) == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "统一模型不存在");
        }
        // 目标选择策略：空/缺省按 PRIORITY 落库；规则级只接受已实现的两种，
        // 池级的 WEIGHTED/RANDOM 在规则层没有对应分支（会被静默当成 PRIORITY），故直接拒绝
        if (request.selectionStrategy() != null && !request.selectionStrategy().isBlank()
            && !RULE_LEVEL_STRATEGIES.contains(request.selectionStrategy().trim().toUpperCase())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "目标选择策略不支持");
        }
        if (request.enabled()) {
            validateEnabledRule(request);
            validateTargets(request.targets(), true);
        } else if (request.targets() != null && !request.targets().isEmpty()) {
            validateTargets(request.targets(), false);
        }
    }

    private void validateEnabledRule(RoutingRuleDto request) {
        if (request.consumerCode() == null || request.consumerCode().isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "启用规则前请选择消费者");
        }
        if (request.appId() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "启用规则前请选择绑定应用");
        }
        if (request.targets() == null || request.targets().isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "启用规则前请至少绑定一个模型");
        }
    }

    private void validateTargets(List<RoutingRuleTargetDto> targets, boolean enabledRule) {
        if (targets == null || targets.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请至少绑定一个模型");
        }
        long primaryCount = targets.stream().filter(RoutingRuleTargetDto::primary).count();
        if (primaryCount != 1) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请指定且仅指定一个主模型");
        }
        long distinctTargets = targets.stream()
            .map(target -> targetTypeCodeOf(target) + ":" + resolveTargetCode(target))
            .distinct()
            .count();
        if (distinctTargets != targets.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "模型绑定不能重复");
        }
        for (RoutingRuleTargetDto target : targets) {
            validateTarget(target, enabledRule);
        }
    }

    /**
     * 目标类型 code：空白 / 未知按 {@link RouteTargetTypeEnum#MODEL} 处理。
     */
    private static String targetTypeCodeOf(RoutingRuleTargetDto target) {
        return RouteTargetTypeEnum.ofOrDefault(target.targetType(), RouteTargetTypeEnum.MODEL).code();
    }

    private void validateTarget(RoutingRuleTargetDto target, boolean enabledRule) {
        RouteTargetTypeEnum targetType =
                RouteTargetTypeEnum.ofOrDefault(target.targetType(), RouteTargetTypeEnum.MODEL);
        if (target.targetCode() == null && target.targetId() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "please select routing target");
        }
        String code = resolveTargetCode(target);
        if (targetType == RouteTargetTypeEnum.MODEL) {
            ModelEntity model = modelMapper.getByCode(code);
            if (model == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "model not found");
            }
            if (enabledRule && !EnabledStatusEnum.isEnabled(model.getStatus())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "routing target model is disabled");
            }
            return;
        }
        if (targetType == RouteTargetTypeEnum.MODEL_POOL) {
            ModelPoolEntity pool = modelPoolMapper.getByCode(code);
            if (pool == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "model pool not found");
            }
            if (enabledRule && !EnabledStatusEnum.isEnabled(pool.getStatus())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "routing target model pool is disabled");
            }
            if (enabledRule && modelPoolMapper.listItemsByPoolCode(pool.getPoolCode()).stream().noneMatch(item -> EnabledStatusEnum.isEnabled(item.getStatus()))) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "routing target model pool has no enabled model");
            }
            return;
        }
        throw new BusinessException(ErrorCode.VALIDATION_ERROR, "invalid routing target type");
    }

    private RoutingRuleEntity toEntity(RoutingRuleDto request) {
        RoutingRuleEntity entity = new RoutingRuleEntity();
        entity.setRuleCode(normalizeRuleCode(request.ruleCode()));
        entity.setName(request.name() != null ? request.name().trim() : "");
        entity.setAppScenario(TextSupport.blankToNull(request.appScenario()));
        // 路由规则按应用业务码绑定（kb_apps.app_code），跨平台可移植；VO 仍以 appId(PK) 传值，此处解析为 code
        if (request.appId() != null) {
            AppEntity app = appMapper.getById(request.appId());
            if (app == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "绑定应用不存在");
            }
            entity.setAppCode(app.getAppCode());
        } else {
            entity.setAppCode(null);
        }
        // 路由规则按 username 绑定用户（业务码，非主键 id）
        entity.setUsername(TextSupport.blankToNull(request.username()));
        // 路由规则按消费者业务码绑定（kb_routing_consumers.consumer_code），一对一，非主键 id
        entity.setConsumerCode(TextSupport.blankToNull(request.consumerCode()));
        // 统一模型非必填：未配置（null/空）落库为 NULL，仅作为目标选择器的优先排序上下文
        entity.setLogicalModelCode(TextSupport.blankToNull(request.logicalModelCode()));
        // 未配置（null）落库为 NULL，运行时按内置默认策略处理
        entity.setRetryPolicy(RetryPolicy.serialize(request.retryPolicy()));
        // 未配置（null）落库为 NULL，运行时按内置默认策略处理（默认关闭）
        entity.setEjectionPolicy(EjectionPolicy.serialize(request.ejectionPolicy()));
        // 目标选择策略：缺省 PRIORITY（保持既有固定序行为），非法值由 validateForSave 先行拒绝
        entity.setSelectionStrategy(normalizeSelectionStrategy(request.selectionStrategy()));
        return entity;
    }

    private static String normalizeRuleCode(String ruleCode) {
        return ruleCode == null ? "" : ruleCode.trim();
    }

}

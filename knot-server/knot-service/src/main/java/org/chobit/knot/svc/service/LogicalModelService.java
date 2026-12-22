package org.chobit.knot.svc.service;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import org.apache.commons.lang3.StringUtils;
import org.chobit.knot.common.constants.enums.EnabledStatusEnum;
import org.chobit.knot.common.constants.enums.LogicalModelPublishStatusEnum;
import org.chobit.knot.common.constants.enums.LogicalModelVisibilityEnum;
import org.chobit.knot.common.constants.enums.ModelTypeEnum;
import org.chobit.knot.common.util.TextSupport;
import org.chobit.knot.svc.converter.LogicalModelConverter;
import org.chobit.knot.svc.dto.model.LogicalModelDto;
import org.chobit.knot.svc.dto.model.ProviderModelMappingDto;
import org.chobit.knot.dal.entity.LogicalModelEntity;
import org.chobit.knot.dal.entity.ModelEntity;
import org.chobit.knot.dal.entity.ProviderModelMappingEntity;
import org.chobit.knot.common.error.BusinessException;
import org.chobit.knot.common.error.ErrorCode;
import org.chobit.knot.common.util.JsonKit;
import org.chobit.knot.dal.mapper.ExternalModelMapper;
import org.chobit.knot.dal.mapper.LogicalModelMapper;
import org.chobit.knot.dal.mapper.ModelMapper;
import org.chobit.knot.common.model.PageRequest;
import org.chobit.knot.common.model.PageResult;
import org.chobit.knot.svc.service.support.AuditSnapshotSupport;
import org.chobit.knot.svc.service.support.CodeBindingSupport;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class LogicalModelService {
    private final LogicalModelMapper logicalModelMapper;
    private final ModelMapper modelMapper;
    private final ExternalModelMapper externalModelMapper;
    private final LogicalModelConverter logicalModelConverter;

    public LogicalModelService(LogicalModelMapper logicalModelMapper,
                               ModelMapper modelMapper,
                               ExternalModelMapper externalModelMapper,
                               LogicalModelConverter logicalModelConverter) {
        this.logicalModelMapper = logicalModelMapper;
        this.modelMapper = modelMapper;
        this.externalModelMapper = externalModelMapper;
        this.logicalModelConverter = logicalModelConverter;
    }

    public PageResult<LogicalModelDto> list(PageRequest pageRequest) {
        return list(pageRequest, null, null, null);
    }

    public PageResult<LogicalModelDto> list(PageRequest pageRequest, String keyword) {
        return list(pageRequest, keyword, null, null);
    }

    /**
     * @param includeDeleted 管理列表传 true 以便展示已删除行（浅红底 + 恢复按钮）；
     *                       下拉/绑定类查询保持 false，已删除项不列为备选
     */
    public PageResult<LogicalModelDto> list(PageRequest pageRequest,
                                            String keyword,
                                            List<String> modelTypes,
                                            Boolean includeDeleted) {
        try (Page<?> ignored = PageHelper.startPage(pageRequest.pageNum(), pageRequest.pageSize())) {
            PageInfo<LogicalModelEntity> pageInfo = new PageInfo<>(
                    logicalModelMapper.list(StringUtils.trimToNull(keyword), normalizeModelTypes(modelTypes), includeDeleted)
            );
            List<LogicalModelDto> list = pageInfo.getList().stream()
                    .map(logicalModelConverter::toDto)
                    .toList();
            return PageResult.of(list, pageInfo.getTotal(), pageRequest.pageNum(), pageRequest.pageSize());
        }
    }

    private static List<String> normalizeModelTypes(List<String> modelTypes) {
        if (modelTypes == null || modelTypes.isEmpty()) {
            return null;
        }
        List<String> result = modelTypes.stream()
                .map(item -> item == null ? "" : item.trim())
                .filter(item -> !item.isEmpty())
                .distinct()
                .toList();
        return result.isEmpty() ? null : result;
    }

    public LogicalModelDto getById(Long id) {
        LogicalModelEntity entity = logicalModelMapper.getById(id);
        if (entity == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
        LogicalModelDto base = logicalModelConverter.toDto(entity);
        base = logicalModelConverter.withBoundCount(base, boundCount(entity.getModelCode()));
        base = logicalModelConverter.withCompatibilities(base, listCompatibleModelCodes(entity.getModelCode()));
        return logicalModelConverter.withMappings(base, listMappings(entity.getModelCode()));
    }

    /**
     * 统一模型编码的绑定数：模型池归属 + 供应商模型映射 + 路由规则关联 + 统一模型兼容关系，
     * 四类引用均按业务码绑定，改码会让存量引用整体掉绑。
     */
    private Long boundCount(String modelCode) {
        Long count = logicalModelMapper.countBindingsByModelCode(modelCode);
        return count == null ? 0L : count;
    }

    public boolean isModelCodeAvailable(String modelCode, Long excludeId) {
        String code = normalizeCode(modelCode);
        if (code.isEmpty()) {
            return false;
        }
        Long count = logicalModelMapper.countByModelCode(code, excludeId);
        return count == null || count == 0;
    }

    @Transactional
    public LogicalModelDto create(LogicalModelDto request) {
        String code = requireCode(request.modelCode());
        assertModelCodeAvailable(code, null);
        LogicalModelEntity entity = logicalModelConverter.toEntity(request);
        entity.setModelCode(code);
        entity.setModelName(TextSupport.require(request.modelName(), "model name is required"));
        entity.setModelType(ModelTypeEnum.requireCode(request.modelType(), "unsupported model type"));
        entity.setVisibility(resolveVisibility(request.visibility()));
        entity.setPublishStatus(resolvePublishStatus(request.publishStatus()));
        List<String> compatibleCodes = validateCompatibleModels(code, entity.getModelType(),
                request.compatibleLogicalModelCodes());
        logicalModelMapper.insert(entity);
        replaceCompatibilities(code, compatibleCodes);
        return getById(entity.getId());
    }

    @Transactional
    public LogicalModelDto update(Long id, LogicalModelDto request) {
        LogicalModelEntity existing = logicalModelMapper.getById(id);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
        String code = requireCode(request.modelCode());
        // 统一模型编码被模型池 / 映射 / 路由规则 / 预设引用后不可改：改了会让存量引用整体掉绑
        CodeBindingSupport.requireCodeChangeAllowed(
                existing.getModelCode(), code, boundCount(existing.getModelCode()), "统一模型编码");
        assertModelCodeAvailable(code, id);
        LogicalModelEntity entity = logicalModelConverter.toEntity(request);
        entity.setId(id);
        entity.setModelCode(code);
        entity.setModelName(TextSupport.require(request.modelName(), "model name is required"));
        entity.setModelType(ModelTypeEnum.requireCode(request.modelType(), "unsupported model type"));
        entity.setVisibility(resolveVisibility(request.visibility()));
        entity.setPublishStatus(resolvePublishStatus(request.publishStatus()));
        List<String> compatibleCodes = request.compatibleLogicalModelCodes() == null
                ? null
                : validateCompatibleModels(code, entity.getModelType(), request.compatibleLogicalModelCodes());
        logicalModelMapper.update(entity);
        if (compatibleCodes != null) {
            replaceCompatibilities(code, compatibleCodes);
        }
        return getById(id);
    }

    /**
     * Updates the logical model enabled status only.
     */
    @Transactional
    public LogicalModelDto updateStatus(Long id, boolean enabled) {
        if (logicalModelMapper.getById(id) == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
        logicalModelMapper.updateStatus(id, EnabledStatusEnum.codeOf(enabled));
        return getById(id);
    }

    @Transactional
    public void delete(Long id) {
        LogicalModelEntity entity = logicalModelMapper.getById(id);
        if (entity == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
        if (EnabledStatusEnum.isEnabled(entity.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "启用中的统一模型不能删除，请先停用");
        }
        long refCount = logicalModelMapper.countMappingsByLogicalModelCode(entity.getModelCode());
        Long itemRefCount = externalModelMapper.countByLogicalModelId(id);
        refCount += itemRefCount == null ? 0 : itemRefCount;
        Long compatRefCount = logicalModelMapper.countCompatibilitiesByModelCode(entity.getModelCode());
        refCount += compatRefCount == null ? 0 : compatRefCount;
        if (refCount > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "该统一模型已被供应商模型、外部模型或兼容关系引用，无法删除");
        }
        int affected = logicalModelMapper.logicalDelete(id);
        if (affected == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
    }

    /**
     * Restores a logically deleted logical model.
     * 编码唯一性按物理行判定（{@code uk_logical_models_code} 不区分 {@code is_deleted}），
     * 逻辑删除后同 {@code model_code} 无法新建，只能恢复。
     */
    @Transactional
    public LogicalModelDto restore(Long id) {
        LogicalModelEntity entity = logicalModelMapper.getByIdIncludingDeleted(id);
        if (entity == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
        if (!Integer.valueOf(1).equals(entity.getIsDeleted())) {
            throw new BusinessException(ErrorCode.CONFLICT, "统一模型未被删除，无需恢复");
        }
        if (logicalModelMapper.restore(id) == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
        return getById(id);
    }

    /**
     * 操作日志用的逻辑模型快照：{@code @OperationLog} 的 SpEL 在方法前后各取一次，
     * 逻辑删除也能取到删除前的完整状态；实体不存在时返回 {@code null}。
     */
    public Map<String, Object> logicalModelAuditSnapshot(Long id) {
        // 含已删除：恢复操作要取删除前快照，删除操作要取删除瞬间状态
        return AuditSnapshotSupport.capture(id, key -> {
            LogicalModelEntity entity = logicalModelMapper.getByIdIncludingDeleted(key);
            if (entity == null) {
                return null;
            }
            LogicalModelDto dto = logicalModelConverter.withCompatibilities(
                    logicalModelConverter.toDto(entity), listCompatibleModelCodes(entity.getModelCode()));
            return JsonKit.toMap(dto);
        });
    }

    public List<ProviderModelMappingDto> listMappings(String logicalModelCode) {
        ensureLogicalModel(logicalModelCode);
        return logicalModelMapper.listMappings(logicalModelCode).stream()
                .map(logicalModelConverter::toMappingDto)
                .toList();
    }

    public List<ProviderModelMappingDto> listMappingsByProviderModel(Long modelId) {
        ensureProviderModel(modelId);
        return logicalModelMapper.listMappingsByModelId(modelId).stream()
                .map(logicalModelConverter::toMappingDto)
                .toList();
    }

    @Transactional
    public ProviderModelMappingDto createMapping(String logicalModelCode, ProviderModelMappingDto request) {
        ensureLogicalModel(logicalModelCode);
        ProviderModelMappingEntity entity = logicalModelConverter.toMappingEntity(request);
        entity.setLogicalModelCode(logicalModelCode);
        enrichMappingFromModel(entity);
        logicalModelMapper.insertMapping(entity);
        return logicalModelConverter.toMappingDto(logicalModelMapper.getMappingById(entity.getId()));
    }

    @Transactional
    public ProviderModelMappingDto updateMapping(String logicalModelCode, Long mappingId, ProviderModelMappingDto request) {
        ensureLogicalModel(logicalModelCode);
        ProviderModelMappingEntity existing = logicalModelMapper.getMappingById(mappingId);
        if (existing == null || !logicalModelCode.equals(existing.getLogicalModelCode())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "model mapping not found");
        }
        ProviderModelMappingEntity entity = logicalModelConverter.toMappingEntity(request);
        entity.setId(mappingId);
        entity.setLogicalModelCode(logicalModelCode);
        enrichMappingFromModel(entity);
        logicalModelMapper.updateMapping(entity);
        return logicalModelConverter.toMappingDto(logicalModelMapper.getMappingById(mappingId));
    }

    @Transactional
    public void deleteMapping(String logicalModelCode, Long mappingId) {
        int affected = logicalModelMapper.deleteMapping(logicalModelCode, mappingId);
        if (affected == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "model mapping not found");
        }
    }

    private void enrichMappingFromModel(ProviderModelMappingEntity mapping) {
        if (mapping.getModelId() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "model is required");
        }
        ModelEntity model = modelMapper.getById(mapping.getModelId());
        if (model == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "provider model not found");
        }
        mapping.setProviderAccountCode(model.getProviderAccountCode());
        // 绑定列落业务码（非主键 id）
        mapping.setModelCode(model.getModelCode());
        if (mapping.getProviderModelName() == null || mapping.getProviderModelName().isBlank()) {
            mapping.setProviderModelName(model.getModelCode());
        }
    }

    private void ensureLogicalModel(String code) {
        if (logicalModelMapper.getByCode(code) == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "logical model not found");
        }
    }

    private void ensureProviderModel(Long id) {
        if (id == null || modelMapper.getById(id) == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "provider model not found");
        }
    }

    private static String requireCode(String value) {
        String code = normalizeCode(value);
        if (code.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "model code is required");
        }
        if (code.length() > 128) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "model code length must be <= 128");
        }
        return code;
    }

    /**
     * 可见性：空白取默认 PUBLIC，非空必须命中代码枚举，否则拒绝。
     */
    private static String resolveVisibility(String value) {
        if (value == null || value.isBlank()) {
            return LogicalModelVisibilityEnum.defaultVisibility().code();
        }
        return LogicalModelVisibilityEnum.requireCode(value, "unsupported visibility: " + value);
    }

    /**
     * 发布状态：null 取默认 DRAFT，非空必须命中代码枚举，否则拒绝。
     */
    private static Integer resolvePublishStatus(Integer value) {
        if (value == null) {
            return LogicalModelPublishStatusEnum.defaultStatus().code();
        }
        return LogicalModelPublishStatusEnum.requireCode(value, "unsupported publish status: " + value);
    }

    private static String normalizeCode(String value) {
        return value != null ? value.trim() : "";
    }

    private List<String> listCompatibleModelCodes(String logicalModelCode) {
        List<String> codes = logicalModelMapper.listCompatibleModelCodes(logicalModelCode);
        return codes == null ? List.of() : codes;
    }

    /**
     * 校验并归一兼容关系目标：去空白、去重，禁止自指、禁止互为替代，目标须存在、启用且与本模型同 model_type。
     */
    private List<String> validateCompatibleModels(String sourceCode, String sourceModelType,
                                                  List<String> rawCodes) {
        if (rawCodes == null || rawCodes.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        for (String raw : rawCodes) {
            String targetCode = TextSupport.blankToNull(raw);
            if (targetCode != null) {
                targets.add(targetCode);
            }
        }
        List<String> result = new ArrayList<>();
        for (String targetCode : targets) {
            if (sourceCode.equals(targetCode)) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "统一模型不能兼容自身");
            }
            LogicalModelEntity target = logicalModelMapper.getByCode(targetCode);
            if (target == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "compatible logical model not found: " + targetCode);
            }
            if (!EnabledStatusEnum.isEnabled(target.getStatus())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "compatible logical model is disabled: " + targetCode);
            }
            if (!Objects.equals(sourceModelType, target.getModelType())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "compatible logical model model_type mismatch: " + targetCode);
            }
            Long reverse = logicalModelMapper.countCompatibilityPair(targetCode, sourceCode);
            if (reverse != null && reverse > 0) {
                throw new BusinessException(ErrorCode.CONFLICT,
                        "互为替代的兼容关系不允许: " + sourceCode + " -> " + targetCode);
            }
            result.add(targetCode);
        }
        return List.copyOf(result);
    }

    private void replaceCompatibilities(String logicalModelCode, List<String> compatibleCodes) {
        logicalModelMapper.deleteCompatibilitiesByLogicalModelCode(logicalModelCode);
        for (String compatibleCode : compatibleCodes) {
            logicalModelMapper.insertCompatibility(logicalModelCode, compatibleCode);
        }
    }

    private void assertModelCodeAvailable(String modelCode, Long excludeId) {
        if (!isModelCodeAvailable(modelCode, excludeId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "logical model code already exists");
        }
    }
}

package org.chobit.knot.svc.vo.model;

import java.util.List;
import java.time.LocalDateTime;

public record LogicalModelItem(
        Long id,
        String modelCode,
        String modelName,
        String modelType,
        String modelFamily,
        String description,
        List<String> tags,
        List<String> useCases,
        Integer contextWindow,
        Integer maxOutputTokens,
        List<String> inputModalities,
        List<String> outputModalities,
        List<String> languages,
        String visibility,
        /** 发布状态（LogicalModelPublishStatusEnum）：1-DRAFT 2-PUBLISHED 3-ARCHIVED */
        Integer publishStatus,
        boolean enabled,
        boolean deleted,
        Integer sortOrder,
        boolean featured,
        String remark,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<ProviderModelMappingItem> mappings,
        /** 只读派生：统一模型编码的引用处数；0 表示未绑定，可改编码 */
        Long boundCount,
        /** 统一模型兼容关系：请求本统一模型时也接受的承接统一模型 code 列表；列表接口不填充 */
        List<String> compatibleLogicalModelCodes
) {
}

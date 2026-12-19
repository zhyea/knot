package org.chobit.knot.dal.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 供应商模型别名：筛选模型时 alias_code 与 model_code 等效。
 */
@Data
public class ModelAliasEntity {
    private Long id;
    /** 所属供应商模型业务码（kb_models.model_code），非主键 id */
    private String modelCode;
    /** 别名码；单模型内去重，跨模型允许重复 */
    private String aliasCode;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

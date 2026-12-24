package org.chobit.knot.dal.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 供应商模型可用账户绑定：一个模型可绑定同供应商的多个账户，按权重 / 优先级 / 随机策略选号。
 */
@Data
public class ModelAccountEntity {
    private Long id;
    /** 供应商模型业务码（kb_models.model_code） */
    private String modelCode;
    /** 供应商账户业务码（kb_provider_accounts.code） */
    private String providerAccountCode;
    /** 权重（WEIGHTED 策略） */
    private Integer weight;
    /** 优先级（PRIORITY 策略，越大越先） */
    private Integer priority;
    /** 启用状态（EnabledStatusEnum）：1-启用 0-停用 */
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

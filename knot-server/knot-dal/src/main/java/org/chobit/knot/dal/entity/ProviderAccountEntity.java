package org.chobit.knot.dal.entity;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ProviderAccountEntity {
    private Long id;
    private String providerCode;
    private String providerName;
    private String code;
    private String baseUrl;
    /** 账户类型（ProviderAccountTypeEnum）：OFFICIAL / OFFICIAL_TRANSFER / POOL / REVERSE / RELAY / SELF_HOSTED / TRIAL / OTHER */
    private String accountType;
    /** 启用状态（EnabledStatusEnum）：1-启用 0-停用 */
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

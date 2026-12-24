package org.chobit.knot.svc.dto.model;

/**
 * 模型账户绑定（管理面 DTO 载体）。
 */
public record ModelAccountBindingDto(
        String accountCode,
        String accountType,
        String providerName,
        Integer weight,
        Integer priority,
        Boolean enabled
) {
}

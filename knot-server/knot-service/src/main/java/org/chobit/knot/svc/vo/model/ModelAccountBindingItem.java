package org.chobit.knot.svc.vo.model;

/**
 * 模型账户绑定（管理面 VO 载体）。
 */
public record ModelAccountBindingItem(
        String accountCode,
        String accountType,
        String providerName,
        Integer weight,
        Integer priority,
        Boolean enabled
) {
}

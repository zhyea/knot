package org.chobit.knot.svc.vo.gateway;

import java.time.LocalDateTime;

/**
 * 网关配置快照：模型可用账户绑定。字段逐字平移 {@code ModelAccountEntity}，GATEWAY 侧按绑定选择账户。
 */
public record ModelAccountConfigVo(
        Long id,
        String modelCode,
        String providerAccountCode,
        Integer weight,
        Integer priority,
        Integer status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}

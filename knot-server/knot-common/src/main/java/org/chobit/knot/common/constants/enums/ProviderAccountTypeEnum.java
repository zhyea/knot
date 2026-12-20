package org.chobit.knot.common.constants.enums;

import java.util.Arrays;

/**
 * 供应商账户类型：标识账户的上游接入形态与账号来源，code 持久化到
 * {@code kb_provider_accounts.account_type}，经 {@code GET /api/enum-options} 下发。
 */
public enum ProviderAccountTypeEnum implements EnumOption {

    OFFICIAL("OFFICIAL", "官方直连"),
    OFFICIAL_TRANSFER("OFFICIAL_TRANSFER", "官转"),
    POOL("POOL", "号池"),
    REVERSE("REVERSE", "逆向"),
    RELAY("RELAY", "中转"),
    SELF_HOSTED("SELF_HOSTED", "自建/私有化"),
    TRIAL("TRIAL", "试用/免费"),
    OTHER("OTHER", "其他");

    private final String code;
    private final String label;

    ProviderAccountTypeEnum(String code, String label) {
        this.code = code;
        this.label = label;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String label() {
        return label;
    }

    /**
     * 按持久化 code 解析账户类型；同时接受枚举常量名，忽略大小写并去除首尾空白。
     * 空值或未声明的值直接抛错，由调用方转成校验失败。
     */
    public static ProviderAccountTypeEnum fromCode(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("account type is required");
        }
        String normalized = value.trim();
        return Arrays.stream(values())
                .filter(item -> item.code.equalsIgnoreCase(normalized)
                        || item.name().equalsIgnoreCase(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported account type: " + value));
    }
}

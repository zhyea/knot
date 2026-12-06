package org.chobit.knot.common.constants.enums;

import java.util.Arrays;

/**
 * 多维验证的失败归因分类：通过 {@code /api/enum-options} 以 {@code RoutingDiagnosisCauseEnum} 键下发前端。
 *
 * <p>三态语义（互斥，前端按 code 着色）：</p>
 * <ul>
 *   <li>{@code PARAMETER}：失败可归因到请求体参数（错误信息点名字段 / 协议必填或取值不满足 / 请求体过大）；</li>
 *   <li>{@code NON_PARAMETER}：失败与请求体参数无关（凭据、限流、额度、路由未命中、网络或网关异常）；</li>
 *   <li>{@code UNDETERMINED}：请求被判非法，但错误文本没有点名任何字段，参数归因无证据。</li>
 * </ul>
 *
 * <p>⚠ 只有 {@code PARAMETER} 才允许把「疑似参数」摆到界面上当结论；其余两态必须显式说明
 * 「不是参数问题 / 无证据」，避免把凭据错误误导成参数错误。</p>
 */
public enum RoutingDiagnosisCauseEnum implements EnumOption {
    PARAMETER("PARAMETER", "参数问题"),
    NON_PARAMETER("NON_PARAMETER", "非参数问题"),
    UNDETERMINED("UNDETERMINED", "无法判定");

    private final String code;
    private final String label;

    RoutingDiagnosisCauseEnum(String code, String label) {
        this.code = code;
        this.label = label;
    }

    @Override
    public String code() {
        return code;
    }

    /** 前端展示名 */
    @Override
    public String label() {
        return label;
    }

    public static RoutingDiagnosisCauseEnum fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim().toUpperCase();
        return Arrays.stream(values())
                .filter(item -> item.code.equals(normalized))
                .findFirst()
                .orElse(null);
    }
}

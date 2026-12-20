package org.chobit.knot.common.constants.enums;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 契约测试：ProviderAccountTypeEnum 是供应商账户类型的单一来源（account_type 落库值即 code）。
 */
class ProviderAccountTypeEnumTest {

    @Test
    void exposesEightDistinctTypesInStableOrder() {
        ProviderAccountTypeEnum[] values = ProviderAccountTypeEnum.values();
        assertEquals(8, values.length);

        Set<String> codes = new HashSet<>();
        Set<String> labels = new HashSet<>();
        for (ProviderAccountTypeEnum item : values) {
            assertFalse(item.code().isBlank(), "code 不能为空");
            assertFalse(item.label().isBlank(), "label 不能为空");
            assertTrue(codes.add(item.code()), "重复 code: " + item.code());
            assertTrue(labels.add(item.label()), "重复 label: " + item.label());
        }
        assertEquals(List.of("OFFICIAL", "OFFICIAL_TRANSFER", "POOL", "REVERSE", "RELAY",
                        "SELF_HOSTED", "TRIAL", "OTHER"),
                Arrays.stream(values).map(ProviderAccountTypeEnum::code).toList());
    }

    @Test
    void fromCodeAcceptsCodeAndNameIgnoringCaseAndWhitespace() {
        assertEquals(ProviderAccountTypeEnum.POOL, ProviderAccountTypeEnum.fromCode("POOL"));
        assertEquals(ProviderAccountTypeEnum.OFFICIAL_TRANSFER, ProviderAccountTypeEnum.fromCode(" official_transfer "));
        assertEquals(ProviderAccountTypeEnum.RELAY, ProviderAccountTypeEnum.fromCode("RELAY"));
    }

    @Test
    void fromCodeRejectsMissingOrUnknown() {
        assertThrows(IllegalArgumentException.class, () -> ProviderAccountTypeEnum.fromCode(null));
        assertThrows(IllegalArgumentException.class, () -> ProviderAccountTypeEnum.fromCode("  "));
        assertThrows(IllegalArgumentException.class, () -> ProviderAccountTypeEnum.fromCode("HOUSE"));
    }

    @Test
    void otherIsDeclaredForLegacyRows() {
        assertEquals("OTHER", ProviderAccountTypeEnum.OTHER.code());
    }
}

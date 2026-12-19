package org.chobit.knot.svc.service;

import org.chobit.knot.common.error.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 供应商模型别名的归一守卫。
 *
 * <p>别名在筛模型时与 model_code 等效，保存前统一走 {@link ModelService#normalizeAliasCodes}：
 * 去空白、丢空项、单模型内去重、限长度与数量。后端不在这里做跨模型唯一校验——
 * 不同模型允许设置相同别名，唯一键只覆盖 (model_code, alias_code)。</p>
 */
class ModelAliasServiceTest {

    @Test
    void normalizeTrimsDropsBlanksAndDeduplicates() {
        assertEquals(List.of("gpt-alias", "gpt4o"),
                ModelService.normalizeAliasCodes(
                        Arrays.asList("  gpt-alias ", "", "gpt4o", "gpt-alias", null, "   ")));
    }

    @Test
    void normalizeAcceptsNullAndEmptyList() {
        assertEquals(List.of(), ModelService.normalizeAliasCodes(null));
        assertEquals(List.of(), ModelService.normalizeAliasCodes(List.of()));
    }

    @Test
    void normalizeRejectsAliasLongerThanColumn() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> ModelService.normalizeAliasCodes(List.of("x".repeat(129))));
        assertTrue(ex.getMessage().contains("别名不能超过 128 个字符"));
    }

    @Test
    void normalizeRejectsMoreThanTwentyAliases() {
        List<String> aliases = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            aliases.add("alias-" + i);
        }
        BusinessException ex = assertThrows(BusinessException.class,
                () -> ModelService.normalizeAliasCodes(aliases));
        assertTrue(ex.getMessage().contains("别名最多 20 个"));
    }
}

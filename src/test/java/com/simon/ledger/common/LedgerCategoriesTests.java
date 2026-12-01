package com.simon.ledger.common;

import com.simon.ledger.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LedgerCategoriesTests {

    @Test
    void keepsOrderTrimsAndDeduplicates() {
        Map<String, List<String>> input = new LinkedHashMap<>();
        input.put("expense", List.of(" 门票 ", "伴手礼", "门票", ""));
        input.put("income", List.of("退款"));

        Map<String, List<String>> result = LedgerCategories.sanitize(input);

        assertEquals(List.of("门票", "伴手礼"), result.get("expense"));
        assertEquals(List.of("退款"), result.get("income"));
    }

    @Test
    void nullAndLegacyRowsReadAsEmptyLists() {
        Map<String, List<String>> result = LedgerCategories.effective(null);
        assertEquals(List.of(), result.get("expense"));
        assertEquals(List.of(), result.get("income"));
    }

    @Test
    void rejectsUnknownTypesLongNamesAndTooManyItems() {
        assertThrows(BusinessException.class, () ->
                LedgerCategories.sanitize(Map.of("unknown", List.of("门票"))));
        assertThrows(BusinessException.class, () ->
                LedgerCategories.sanitize(Map.of("expense", List.of("x".repeat(25)))));
        assertThrows(BusinessException.class, () ->
                LedgerCategories.sanitize(Map.of("income", java.util.stream.IntStream.range(0, 51)
                        .mapToObj(index -> "分类" + index).toList())));
    }
}

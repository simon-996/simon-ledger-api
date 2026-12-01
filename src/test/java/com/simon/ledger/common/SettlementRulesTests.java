package com.simon.ledger.common;

import com.simon.ledger.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SettlementRulesTests {

    @Test
    void rejectsMissingPayerMultipleRecipientsAndSelfTransfer() {
        BusinessException missing = assertThrows(BusinessException.class,
                () -> SettlementRules.validate(2, null, List.of("b")));
        assertEquals("结清流水必须填写还款人", missing.getMessage());

        BusinessException multiple = assertThrows(BusinessException.class,
                () -> SettlementRules.validate(2, "a", List.of("b", "c")));
        assertEquals("结清流水必须且只能填写一个收款人", multiple.getMessage());

        BusinessException self = assertThrows(BusinessException.class,
                () -> SettlementRules.validate(2, "a", List.of("a")));
        assertEquals("还款人和收款人不能是同一人", self.getMessage());
    }

    @Test
    void acceptsOneDifferentRecipientAndLeavesOtherTypesAlone() {
        assertDoesNotThrow(() -> SettlementRules.validate(2, " a ", List.of("b")));
        assertDoesNotThrow(() -> SettlementRules.validate(0, null, List.of("a", "b")));
        assertDoesNotThrow(() -> SettlementRules.validate(1, "a", List.of("a")));
    }
}

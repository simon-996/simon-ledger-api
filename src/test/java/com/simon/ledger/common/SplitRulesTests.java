package com.simon.ledger.common;

import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.dto.req.TransactionPersonShareReq;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SplitRulesTests {

    @Test
    void exactRejectsSumThatDoesNotEqualTotal() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> SplitRules.resolve(0, "EXACT", new BigDecimal("100.00"),
                        List.of("a", "b"), List.of(share("a", "40.00"), share("b", "59.99"))));
        assertEquals("分摊金额之和必须等于总金额", error.getMessage());
    }

    @Test
    void sharesCalculatesOneToTwoWithoutLosingCents() {
        SplitRules.SplitPlan plan = SplitRules.resolve(0, "SHARES", new BigDecimal("100.00"),
                List.of("a", "b"), List.of(ratio("a", "1"), ratio("b", "2")));
        assertEquals("33.33", plan.shares().get("a").amount().toPlainString());
        assertEquals("66.67", plan.shares().get("b").amount().toPlainString());
    }

    @Test
    void exactRejectsMoreThanTwoDecimalPlaces() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> SplitRules.resolve(0, "EXACT", new BigDecimal("100.00"),
                        List.of("a", "b"), List.of(share("a", "33.333"), share("b", "66.667"))));
        assertEquals("分摊金额最多保留两位小数", error.getMessage());
    }

    @Test
    void settlementCannotUseCustomSplit() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> SplitRules.resolve(2, "EXACT", BigDecimal.TEN, List.of("a"), List.of()));
        assertEquals("结清流水不支持自定义分摊", error.getMessage());
    }

    private TransactionPersonShareReq share(String uuid, String amount) {
        TransactionPersonShareReq req = new TransactionPersonShareReq();
        req.setPersonUuid(uuid);
        req.setShareAmount(new BigDecimal(amount));
        return req;
    }

    private TransactionPersonShareReq ratio(String uuid, String ratio) {
        TransactionPersonShareReq req = new TransactionPersonShareReq();
        req.setPersonUuid(uuid);
        req.setShareRatio(new BigDecimal(ratio));
        return req;
    }
}

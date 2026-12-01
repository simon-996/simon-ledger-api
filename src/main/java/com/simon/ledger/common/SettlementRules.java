package com.simon.ledger.common;

import com.simon.ledger.common.exception.BusinessException;

import java.util.List;

/** Contract rules for type=2 settlement/repayment rows. */
public final class SettlementRules {

    public static final int TYPE_SETTLEMENT = 2;
    public static final String CATEGORY = "结清";

    private SettlementRules() {
    }

    public static void validate(Integer type, String payerPersonUuid, List<String> personUuids) {
        if (type == null || type != TYPE_SETTLEMENT) {
            return;
        }
        if (payerPersonUuid == null || payerPersonUuid.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "结清流水必须填写还款人");
        }
        if (personUuids == null || personUuids.size() != 1) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "结清流水必须且只能填写一个收款人");
        }
        if (payerPersonUuid.trim().equals(personUuids.get(0))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "还款人和收款人不能是同一人");
        }
    }
}

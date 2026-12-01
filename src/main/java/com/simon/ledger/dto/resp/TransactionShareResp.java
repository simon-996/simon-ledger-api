package com.simon.ledger.dto.resp;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class TransactionShareResp {

    private String personUuid;

    private BigDecimal shareAmount;

    private BigDecimal shareRatio;
}

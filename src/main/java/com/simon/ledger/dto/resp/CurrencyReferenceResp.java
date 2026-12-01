package com.simon.ledger.dto.resp;

import lombok.Data;

import java.math.BigDecimal;
import java.util.Map;

@Data
public class CurrencyReferenceResp {
    private String updatedAt;
    private String source;
    private boolean stale;
    private Map<String, BigDecimal> ratesToCny;
}

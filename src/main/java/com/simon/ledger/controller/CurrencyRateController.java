package com.simon.ledger.controller;

import com.simon.ledger.common.Result;
import com.simon.ledger.dto.resp.CurrencyReferenceResp;
import com.simon.ledger.service.impl.CurrencyReferenceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Currency")
@RestController
@RequestMapping("/api/currency-rates")
@RequiredArgsConstructor
public class CurrencyRateController {

    private final CurrencyReferenceService currencyReferenceService;

    @Operation(summary = "常用货币对 CNY 的参考汇率")
    @GetMapping("/reference")
    public Result<CurrencyReferenceResp> reference() {
        return Result.ok(currencyReferenceService.reference());
    }
}

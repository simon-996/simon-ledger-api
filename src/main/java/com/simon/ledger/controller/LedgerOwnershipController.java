package com.simon.ledger.controller;

import com.simon.ledger.common.Result;
import com.simon.ledger.dto.req.TransferOwnershipReq;
import com.simon.ledger.dto.resp.MemberResp;
import com.simon.ledger.service.IdempotencyService;
import com.simon.ledger.service.MemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Member")
@RestController
@RequiredArgsConstructor
public class LedgerOwnershipController {

    private final MemberService memberService;
    private final IdempotencyService idempotencyService;

    @Operation(summary = "转让群主")
    @PostMapping("/api/ledgers/{ledgerUuid}/transfer-ownership")
    public Result<MemberResp> transfer(
            @PathVariable String ledgerUuid,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TransferOwnershipReq req
    ) {
        return Result.ok(idempotencyService.execute(
                idempotencyKey,
                "POST",
                "/api/ledgers/" + ledgerUuid + "/transfer-ownership",
                MemberResp.class,
                () -> memberService.transferOwnership(ledgerUuid, req)
        ));
    }
}

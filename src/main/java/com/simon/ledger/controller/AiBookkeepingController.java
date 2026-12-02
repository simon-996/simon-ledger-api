package com.simon.ledger.controller;

import com.simon.ledger.common.Result;
import com.simon.ledger.dto.req.AiParseReq;
import com.simon.ledger.dto.resp.AiCapabilityResp;
import com.simon.ledger.dto.resp.AiDraftResp;
import com.simon.ledger.dto.resp.AiTranscriptionResp;
import com.simon.ledger.service.impl.AiBookkeepingService;
import com.simon.ledger.service.impl.AiTranscriptionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ledgers/{ledgerUuid}/ai-bookkeeping")
@RequiredArgsConstructor
public class AiBookkeepingController {
    private final AiBookkeepingService service;
    private final AiTranscriptionService transcription;

    @GetMapping("/capability")
    public Result<AiCapabilityResp> capability(@PathVariable String ledgerUuid) {
        return Result.ok(service.capability(ledgerUuid));
    }

    @PostMapping("/parse")
    public Result<AiDraftResp> parse(@PathVariable String ledgerUuid, @Valid @RequestBody AiParseReq request) {
        return Result.ok(service.parse(ledgerUuid, request));
    }

    @PostMapping(value = "/parse-image", consumes = {"image/jpeg", "image/png", "application/octet-stream"})
    public Result<AiDraftResp> parseImage(@PathVariable String ledgerUuid,
                                          @RequestParam String zone,
                                          @RequestParam(required = false) java.util.List<String> expenseCategories,
                                          @RequestParam(required = false) java.util.List<String> incomeCategories,
                                          @RequestParam(defaultValue = "false") boolean minorityLanguages,
                                          jakarta.servlet.http.HttpServletRequest request)
            throws java.io.IOException {
        return Result.ok(service.parseImage(ledgerUuid, request.getInputStream(),
                request.getContentLengthLong(), request.getContentType(), zone,
                expenseCategories, incomeCategories, minorityLanguages));
    }

    @PostMapping(value = "/transcribe",
            consumes = {MediaType.APPLICATION_OCTET_STREAM_VALUE, "audio/mp4", "audio/m4a", "audio/aac",
                    "audio/ogg", "audio/opus", "audio/mpeg"})
    public Result<AiTranscriptionResp> transcribe(@PathVariable String ledgerUuid,
                                                  @RequestParam(required = false) Integer sampleRate,
                                                  jakarta.servlet.http.HttpServletRequest request) throws java.io.IOException {
        return Result.ok(transcription.transcribeStream(ledgerUuid, request.getInputStream(),
                request.getContentLengthLong(), request.getContentType(), sampleRate));
    }
}

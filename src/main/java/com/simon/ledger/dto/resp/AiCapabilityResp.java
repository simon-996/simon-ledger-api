package com.simon.ledger.dto.resp;

public record AiCapabilityResp(boolean textAvailable, boolean voiceAvailable, String reason,
                               int draftSchemaVersion, int remainingParse,
                               int remainingTranscribe, int dailyLimit) {
    public AiCapabilityResp(boolean textAvailable, boolean voiceAvailable, String reason) {
        this(textAvailable, voiceAvailable, reason, 2, 0, 0, 0);
    }

    public AiCapabilityResp(boolean textAvailable, boolean voiceAvailable, String reason,
                            int remainingParse, int remainingTranscribe, int dailyLimit) {
        this(textAvailable, voiceAvailable, reason, 2, remainingParse, remainingTranscribe, dailyLimit);
    }
}

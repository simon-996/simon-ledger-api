package com.simon.ledger.dto.resp;

public record AiCapabilityResp(boolean textAvailable, boolean voiceAvailable, boolean imageAvailable,
                               String reason, int draftSchemaVersion, int remainingParse,
                               int remainingTranscribe, int remainingImage, int dailyLimit,
                               int imageDailyLimit) {
    public AiCapabilityResp(boolean textAvailable, boolean voiceAvailable, String reason) {
        this(textAvailable, voiceAvailable, false, reason, 2, 0, 0, 0, 0, 0);
    }

    public AiCapabilityResp(boolean textAvailable, boolean voiceAvailable, String reason,
                            int remainingParse, int remainingTranscribe, int dailyLimit) {
        this(textAvailable, voiceAvailable, false, reason, 2, remainingParse, remainingTranscribe,
                0, dailyLimit, 0);
    }

    public AiCapabilityResp(boolean textAvailable, boolean voiceAvailable, boolean imageAvailable,
                            String reason) {
        this(textAvailable, voiceAvailable, imageAvailable, reason, 2, 0, 0, 0, 0, 0);
    }
}

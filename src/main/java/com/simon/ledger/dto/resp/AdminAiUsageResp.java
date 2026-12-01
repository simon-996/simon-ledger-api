package com.simon.ledger.dto.resp;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Data
public class AdminAiUsageResp {

    private long parseUsed;
    private long parseLimit;
    private long transcribeUsed;
    private long transcribeLimit;
    private long userDailyLimit;
    private long aiEnabledUserCount;
    private boolean killSwitchEnabled;
    private LocalDateTime generatedAt;
    private List<ActiveUser> topUsers = new ArrayList<>();

    @Data
    public static class ActiveUser {
        private String userUuid;
        private String nickname;
        private String account;
        private long parseCount;
        private long transcribeCount;
        private long totalCount;
    }
}

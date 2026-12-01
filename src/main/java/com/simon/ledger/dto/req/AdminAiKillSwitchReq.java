package com.simon.ledger.dto.req;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class AdminAiKillSwitchReq {

    @NotNull(message = "开关状态不能为空")
    private Boolean enabled;
}

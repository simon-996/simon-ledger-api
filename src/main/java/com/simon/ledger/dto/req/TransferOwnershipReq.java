package com.simon.ledger.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class TransferOwnershipReq {
    @NotBlank(message = "目标成员不能为空")
    private String targetMemberUuid;

    @NotNull(message = "版本号不能为空")
    private Integer version;
}

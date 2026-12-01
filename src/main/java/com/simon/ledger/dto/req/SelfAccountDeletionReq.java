package com.simon.ledger.dto.req;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
public class SelfAccountDeletionReq extends AdminAccountDeletionReq {

    @NotBlank(message = "请输入当前密码")
    private String password;
}

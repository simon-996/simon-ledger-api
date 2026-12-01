package com.simon.ledger.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class AuthPasswordChangeReq {

    @NotBlank(message = "原密码不能为空")
    @Size(max = 128, message = "原密码过长")
    private String oldPassword;

    @NotBlank(message = "新密码不能为空")
    @Size(min = 8, max = 128, message = "新密码长度须为 8 到 128 位")
    private String newPassword;
}

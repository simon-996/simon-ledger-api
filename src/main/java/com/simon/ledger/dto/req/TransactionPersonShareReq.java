package com.simon.ledger.dto.req;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class TransactionPersonShareReq {

    @NotBlank(message = "分摊参与人不能为空")
    @Size(max = 64, message = "参与人 UUID 不能超过 64 个字符")
    private String personUuid;

    @DecimalMin(value = "0.01", message = "分摊金额必须大于 0")
    @Digits(integer = 16, fraction = 2, message = "分摊金额最多 2 位小数")
    private BigDecimal shareAmount;

    @DecimalMin(value = "0.000001", message = "份数必须大于 0")
    @Digits(integer = 16, fraction = 6, message = "份数最多 6 位小数")
    private BigDecimal shareRatio;
}

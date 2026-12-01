package com.simon.ledger.dto.resp;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
public class TransactionResp {

    private String uuid;

    private String ledgerUuid;

    private Integer type;

    private String payerPersonUuid;

    private String splitMode;

    private List<TransactionShareResp> personShares;

    private BigDecimal amount;

    private String currencyCode;

    private String category;

    private String note;

    private String datePrecision;

    private String createdByUserUuid;

    private String createdByNickname;

    private String createdByAvatar;

    private String lastModifiedByUserUuid;

    private String lastModifiedByNickname;

    private String lastModifiedByAvatar;

    private String clientOperationId;

    private Integer version;

    private LocalDateTime happenedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    private List<String> personUuids;
}

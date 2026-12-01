package com.simon.ledger.common;

import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.dto.req.TransactionPersonShareReq;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Resolves and validates EQUAL / EXACT / SHARES splits. */
public final class SplitRules {

    public static final String EQUAL = "EQUAL";
    public static final String EXACT = "EXACT";
    public static final String SHARES = "SHARES";

    private SplitRules() {
    }

    public static SplitPlan resolve(
            Integer type,
            String requestedMode,
            BigDecimal total,
            List<String> personUuids,
            List<TransactionPersonShareReq> requestedShares
    ) {
        String mode = requestedMode == null || requestedMode.isBlank()
                ? EQUAL
                : requestedMode.trim().toUpperCase(java.util.Locale.ROOT);
        if (!EQUAL.equals(mode) && !EXACT.equals(mode) && !SHARES.equals(mode)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "分摊模式不正确");
        }
        if (SettlementRules.TYPE_SETTLEMENT == type) {
            if (!EQUAL.equals(mode)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "结清流水不支持自定义分摊");
            }
            return new SplitPlan(EQUAL, Map.of());
        }
        if (EQUAL.equals(mode)) {
            return new SplitPlan(EQUAL, Map.of());
        }
        Map<String, TransactionPersonShareReq> byUuid = new LinkedHashMap<>();
        if (requestedShares != null) {
            for (TransactionPersonShareReq share : requestedShares) {
                if (share == null || share.getPersonUuid() == null
                        || share.getPersonUuid().isBlank()) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "分摊参与人不能为空");
                }
                byUuid.put(share.getPersonUuid().trim(), share);
            }
        }
        if (byUuid.size() != personUuids.size()
                || personUuids.stream().anyMatch(uuid -> !byUuid.containsKey(uuid))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "每个参与人都必须填写分摊值");
        }

        if (EXACT.equals(mode)) {
            BigDecimal sum = BigDecimal.ZERO;
            Map<String, Share> shares = new LinkedHashMap<>();
            for (String uuid : personUuids) {
                BigDecimal amount = byUuid.get(uuid).getShareAmount();
                if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "按金额分摊时每人金额必须大于 0");
                }
                if (amount.stripTrailingZeros().scale() > 2) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "分摊金额最多保留两位小数");
                }
                sum = sum.add(amount);
                shares.put(uuid, new Share(amount, null));
            }
            if (sum.compareTo(total) != 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "分摊金额之和必须等于总金额");
            }
            return new SplitPlan(EXACT, shares);
        }

        BigDecimal ratioSum = BigDecimal.ZERO;
        Map<String, BigDecimal> ratios = new LinkedHashMap<>();
        for (String uuid : personUuids) {
            BigDecimal ratio = byUuid.get(uuid).getShareRatio();
            if (ratio == null || ratio.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "按份数分摊时每人份数必须大于 0");
            }
            ratios.put(uuid, ratio);
            ratioSum = ratioSum.add(ratio);
        }
        Map<String, Share> shares = new LinkedHashMap<>();
        BigDecimal allocated = BigDecimal.ZERO;
        int index = 0;
        for (String uuid : personUuids) {
            BigDecimal amount;
            if (index == personUuids.size() - 1) {
                amount = total.subtract(allocated).setScale(2, RoundingMode.HALF_UP);
            } else {
                amount = total.multiply(ratios.get(uuid))
                        .divide(ratioSum, 2, RoundingMode.HALF_UP);
                allocated = allocated.add(amount);
            }
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "分摊后每人金额必须大于 0");
            }
            shares.put(uuid, new Share(amount, ratios.get(uuid)));
            index++;
        }
        return new SplitPlan(SHARES, shares);
    }

    public record Share(BigDecimal amount, BigDecimal ratio) {
    }

    public record SplitPlan(String mode, Map<String, Share> shares) {
    }
}

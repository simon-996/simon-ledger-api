package com.simon.ledger.common;

import com.simon.ledger.common.exception.BusinessException;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * Transaction date precision. Existing rows and legacy clients default to
 * {@link #TIME}; only an explicit DAY choice drops the wall-clock component.
 */
public final class TransactionDatePrecisions {

    public static final String TIME = "TIME";
    public static final String DAY = "DAY";

    private TransactionDatePrecisions() {
    }

    public static String normalize(String value) {
        if (value == null || !StringUtils.hasText(value)) {
            return TIME;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (DAY.equals(normalized)) {
            return DAY;
        }
        if (TIME.equals(normalized)) {
            return TIME;
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, "日期精度只能是 TIME 或 DAY");
    }

    public static LocalDateTime happenedAt(LocalDateTime value, String precision) {
        if (value == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "发生时间不能为空");
        }
        return DAY.equals(normalize(precision)) ? value.toLocalDate().atStartOfDay() : value;
    }
}

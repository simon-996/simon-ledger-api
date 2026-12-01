package com.simon.ledger.common;

import com.simon.ledger.common.exception.BusinessException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Validation and normalization for ledger-scoped custom categories. */
public final class LedgerCategories {
    public static final String EXPENSE = "expense";
    public static final String INCOME = "income";
    public static final int MAX_PER_TYPE = 50;
    public static final int MAX_NAME_LENGTH = 24;

    private LedgerCategories() {}

    public static Map<String, List<String>> effective(Map<String, List<String>> value) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        result.put(EXPENSE, value == null ? List.of() : sanitizeList(value.get(EXPENSE), EXPENSE));
        result.put(INCOME, value == null ? List.of() : sanitizeList(value.get(INCOME), INCOME));
        return result;
    }

    public static Map<String, List<String>> sanitize(Map<String, List<String>> value) {
        if (value == null) return effective(null);
        for (String key : value.keySet()) {
            if (!EXPENSE.equals(key) && !INCOME.equals(key)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "未知的分类类型：" + key);
            }
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        result.put(EXPENSE, sanitizeList(value.get(EXPENSE), EXPENSE));
        result.put(INCOME, sanitizeList(value.get(INCOME), INCOME));
        return result;
    }

    private static List<String> sanitizeList(List<String> values, String type) {
        if (values == null) return List.of();
        if (values.size() > MAX_PER_TYPE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    ("expense".equals(type) ? "支出" : "收入") + "自定义分类最多 " + MAX_PER_TYPE + " 个");
        }
        List<String> result = new ArrayList<>();
        for (String raw : values) {
            String name = raw == null ? "" : raw.trim();
            if (name.isEmpty()) continue;
            if (name.length() > MAX_NAME_LENGTH) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "分类名称不能超过 " + MAX_NAME_LENGTH + " 个字符");
            }
            if (!result.contains(name)) result.add(name);
        }
        return List.copyOf(result);
    }
}

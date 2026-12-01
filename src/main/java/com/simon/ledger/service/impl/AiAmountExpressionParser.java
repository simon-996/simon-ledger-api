package com.simon.ledger.service.impl;

import java.math.BigDecimal;
import java.util.Map;

public class AiAmountExpressionParser {
    private static final Map<Character, Integer> DIGITS = Map.ofEntries(
            Map.entry('零', 0), Map.entry('〇', 0), Map.entry('一', 1), Map.entry('二', 2),
            Map.entry('两', 2), Map.entry('三', 3), Map.entry('四', 4), Map.entry('五', 5),
            Map.entry('六', 6), Map.entry('七', 7), Map.entry('八', 8), Map.entry('九', 9));
    private static final String CURRENCY_UNITS = "元块";

    public BigDecimal parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("Missing amount expression");
        }
        String value = expression.trim()
                .replace("，", ",")
                .replace(" ", "")
                .replace("整", "");
        if (value.isEmpty()) throw new IllegalArgumentException("Missing amount expression");

        BigDecimal parsed = parseWithCurrencyUnit(value);
        if (parsed == null) parsed = parsePlain(value);
        if (parsed.signum() <= 0) throw new IllegalArgumentException("Amount must be positive");
        return parsed;
    }

    /** Supports spoken yuan/jiao forms such as 三块五, 3块5, 50块半, 3元5角. */
    private BigDecimal parseWithCurrencyUnit(String value) {
        int unitAt = firstCurrencyUnit(value);
        if (unitAt < 0) {
            if (value.endsWith("毛") || value.endsWith("角")) {
                return new BigDecimal(parseChineseDigits(value.substring(0, value.length() - 1)))
                        .divide(BigDecimal.TEN);
            }
            return null;
        }
        String whole = value.substring(0, unitAt);
        String fraction = value.substring(unitAt + 1);
        if (whole.isEmpty()) throw new IllegalArgumentException("Missing yuan amount");
        BigDecimal integer = parsePlain(whole);
        return integer.add(parseFraction(fraction));
    }

    private static int firstCurrencyUnit(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (CURRENCY_UNITS.indexOf(value.charAt(index)) >= 0) return index;
        }
        return -1;
    }

    private BigDecimal parseFraction(String fraction) {
        String value = fraction.trim();
        if (value.isEmpty()) return BigDecimal.ZERO;
        if ("半".equals(value)) return new BigDecimal("0.5");
        boolean jiaoMarker = value.indexOf('毛') >= 0 || value.indexOf('角') >= 0;
        String digits = value.replace("毛", "").replace("角", "").replace("分", "");
        if (digits.isEmpty()) return BigDecimal.ZERO;
        if ("半".equals(digits)) return new BigDecimal("0.5");
        int zeroLead = 0;
        while (zeroLead < digits.length() && (digits.charAt(zeroLead) == '零' || digits.charAt(zeroLead) == '〇')) {
            zeroLead++;
        }
        String remaining = digits.substring(zeroLead);
        if (remaining.isEmpty()) return BigDecimal.ZERO;
        StringBuilder decimal = new StringBuilder("0.");
        if (!jiaoMarker && zeroLead > 0) decimal.append('0');
        for (char character : remaining.toCharArray()) {
            int digit;
            if (Character.isDigit(character)) {
                digit = character - '0';
            } else if (DIGITS.containsKey(character)) {
                digit = DIGITS.get(character);
            } else {
                throw new IllegalArgumentException("Invalid decimal digits");
            }
            decimal.append(digit);
            if (decimal.length() >= 4) break;
        }
        if (decimal.length() == 2) decimal.append('0');
        return new BigDecimal(decimal.toString());
    }

    private BigDecimal parsePlain(String value) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Missing amount expression");
        if (trimmed.matches("(?i)(?:\\d+(?:,\\d{3})+|\\d+)(?:\\.\\d{1,2})?k")) {
            return new BigDecimal(trimmed.substring(0, trimmed.length() - 1).replace(",", ""))
                    .multiply(BigDecimal.valueOf(1000));
        }
        if (trimmed.matches("(?:[1-9]\\d{0,2}(?:,\\d{3})+|\\d+)(?:\\.\\d{1,2})?")) {
            return new BigDecimal(trimmed.replace(",", ""));
        }
        String[] parts = trimmed.split("点", -1);
        if (parts.length > 2 || parts[0].isEmpty()) throw new IllegalArgumentException("Invalid Chinese amount");
        long integer = parseInteger(parts[0]);
        String fraction = "";
        if (parts.length == 2) {
            if (parts[1].isEmpty() || parts[1].length() > 2) {
                throw new IllegalArgumentException("Invalid decimal precision");
            }
            StringBuilder decimal = new StringBuilder();
            for (char digit : parts[1].toCharArray()) {
                if (!DIGITS.containsKey(digit)) throw new IllegalArgumentException("Invalid decimal digits");
                decimal.append(DIGITS.get(digit));
            }
            fraction = "." + decimal;
        }
        return new BigDecimal(Long.toString(integer) + fraction);
    }

    private static long parseInteger(String value) {
        if (value.chars().allMatch(codePoint -> DIGITS.containsKey((char) codePoint))) {
            return Long.parseLong(parseChineseDigits(value));
        }
        long total = 0;
        long section = 0;
        long number = 0;
        int previousUnit = 10000;
        boolean seenWan = false;
        boolean previousWasNonZeroDigit = false;
        boolean zeroAfterLastUnit = false;
        int lastUnit = 0;
        for (char character : value.toCharArray()) {
            int digit = Character.isDigit(character) ? character - '0'
                    : DIGITS.getOrDefault(character, -1);
            if (digit >= 0) {
                if (previousWasNonZeroDigit && digit != 0) {
                    throw new IllegalArgumentException("Invalid adjacent digits");
                }
                if (digit == 0 && lastUnit > 0) zeroAfterLastUnit = true;
                number = digit;
                previousWasNonZeroDigit = digit != 0;
                continue;
            }
            int unit = switch (character) {
                case '十' -> 10;
                case '百' -> 100;
                case '千' -> 1000;
                case '万' -> 10000;
                default -> 0;
            };
            if (unit == 0) throw new IllegalArgumentException("Unsupported amount expression");
            if (unit == 10000) {
                if (seenWan || section + number == 0) throw new IllegalArgumentException("Invalid ten-thousand unit");
                total += (section + number) * unit;
                section = 0;
                previousUnit = 10000;
                seenWan = true;
            } else {
                if (unit >= previousUnit || (number == 0 && !(unit == 10 && section == 0))) {
                    throw new IllegalArgumentException("Invalid Chinese unit order");
                }
                section += (number == 0 ? 1 : number) * unit;
                previousUnit = unit;
            }
            lastUnit = unit;
            zeroAfterLastUnit = false;
            number = 0;
            previousWasNonZeroDigit = false;
        }
        if (number > 0 && lastUnit >= 100 && !zeroAfterLastUnit) {
            // Spoken abbreviation: 两百五 = 250, 一千二 = 1200, 三万五 = 35000.
            return total + section + number * (lastUnit / 10);
        }
        return total + section + number;
    }

    private static String parseChineseDigits(String value) {
        if (value.isEmpty()) throw new IllegalArgumentException("Missing Chinese digits");
        StringBuilder literal = new StringBuilder();
        for (char digit : value.toCharArray()) {
            if (!DIGITS.containsKey(digit)) throw new IllegalArgumentException("Invalid Chinese digit");
            literal.append(DIGITS.get(digit));
        }
        if (literal.length() > 4) throw new IllegalArgumentException("Invalid Chinese digits");
        return literal.toString();
    }
}

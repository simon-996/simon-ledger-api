package com.simon.ledger.service.impl;

import com.simon.ledger.common.CurrencyRates;
import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.dto.req.AiParseReq;
import com.simon.ledger.entity.Ledger;
import com.simon.ledger.entity.LedgerPerson;
import com.simon.ledger.infrastructure.ai.AiCategoryContext;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Component
public class AiParsingContextFactory {
    private static final String CURRENCY_CODE_PATTERN = "[A-Z][A-Z0-9]{2,15}";

    private final Clock clock;

    public AiParsingContextFactory() {
        this(Clock.systemUTC());
    }

    public AiParsingContextFactory(Clock clock) {
        this.clock = Objects.requireNonNull(clock);
    }

    public AiParsingContext create(Ledger ledger, Long userId, ZoneId zone,
                                   AiParseReq request, List<LedgerPerson> people) {
        if (ledger == null || ledger.getId() == null || zone == null || request == null) {
            throw badRequest("账本 AI 解析上下文无效");
        }
        String currency = ledger.getBaseCurrencyCode();
        if (currency == null || currency.isBlank()) throw badRequest("账本默认币种无效");
        currency = currency.trim().toUpperCase(Locale.ROOT);
        if (!currency.matches(CURRENCY_CODE_PATTERN)) throw badRequest("账本默认币种无效");

        var active = (people == null ? List.<LedgerPerson>of() : people).stream()
                .filter(person -> person.getDeletedAt() == null
                        && ledger.getId().equals(person.getLedgerId()))
                .toList();
        if (active.size() > 100 || active.stream().anyMatch(person ->
                person.getUuid() == null || person.getUuid().isBlank()
                        || person.getName() == null || person.getName().isBlank()
                        || codePoints(person.getName().trim()) > 64)) {
            throw badRequest("账本人员信息不适合本期 AI 匹配，请使用手动记账");
        }

        var candidates = active.stream().map(person -> new AiParsingContext.PersonCandidate(
                person.getUuid().trim(), person.getName().trim(),
                userId != null && userId.equals(person.getLinkedUserId()))).toList();
        return new AiParsingContext(request.getText(),
                ledger.getName() == null || ledger.getName().isBlank() ? "当前账本" : ledger.getName().trim(),
                currency, zone, LocalDate.now(clock.withZone(zone)), candidates,
                categories(request.getExpenseCategories(), AiCategoryContext.defaults().expenseCategories()),
                categories(request.getIncomeCategories(), AiCategoryContext.defaults().incomeCategories()),
                supportedCurrencies(ledger, currency));
    }

    /**
     * Every currency configured on the ledger is supported, not only CNY plus the base
     * currency. CNY and the base currency stay first for prompt stability.
     */
    private static List<String> supportedCurrencies(Ledger ledger, String currency) {
        var codes = new LinkedHashSet<String>();
        codes.add("CNY");
        codes.add(currency);
        try {
            CurrencyRates.effective(ledger).keySet().stream().sorted().forEach(codes::add);
        } catch (BusinessException exception) {
            throw badRequest("账本币种配置无效，请先在账本设置中补充汇率");
        }
        return List.copyOf(codes);
    }

    private static List<String> categories(List<String> values, List<String> fallback) {
        if (values == null) return fallback;
        if (values.size() > 100 || values.stream().anyMatch(value ->
                value == null || value.isBlank() || codePoints(value.trim()) > 64)) {
            throw badRequest("分类候选格式无效");
        }
        return values.stream().map(String::trim).distinct().toList();
    }

    private static int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }

    private static BusinessException badRequest(String message) {
        return new BusinessException(ErrorCode.BAD_REQUEST, message);
    }
}

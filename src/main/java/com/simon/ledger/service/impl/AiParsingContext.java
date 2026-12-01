package com.simon.ledger.service.impl;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

public record AiParsingContext(
        String text,
        String ledgerName,
        String currencyCode,
        ZoneId zone,
        LocalDate referenceDate,
        List<PersonCandidate> people,
        List<String> expenseCategories,
        List<String> incomeCategories,
        List<String> supportedCurrencies) {

    public AiParsingContext {
        people = List.copyOf(people);
        expenseCategories = List.copyOf(expenseCategories);
        incomeCategories = List.copyOf(incomeCategories);
        supportedCurrencies = List.copyOf(supportedCurrencies);
    }

    /** Backward-compatible constructor: older call sites only know the ledger base currency. */
    public AiParsingContext(String text, String ledgerName, String currencyCode, ZoneId zone,
                            LocalDate referenceDate, List<PersonCandidate> people,
                            List<String> expenseCategories, List<String> incomeCategories) {
        this(text, ledgerName, currencyCode, zone, referenceDate, people, expenseCategories,
                incomeCategories, defaultCurrencies(currencyCode));
    }

    private static List<String> defaultCurrencies(String currencyCode) {
        var codes = new LinkedHashSet<String>();
        codes.add("CNY");
        if (currencyCode != null && !currencyCode.isBlank()) codes.add(currencyCode);
        return List.copyOf(codes);
    }

    public record PersonCandidate(String uuid, String name, boolean self) {}

    public Map<String, Object> providerInput() {
        return Map.of(
                "text", text,
                "ledgerName", ledgerName,
                "defaultCurrency", currencyCode,
                "supportedCurrencies", supportedCurrencies,
                "zone", zone.getId(),
                "referenceDate", referenceDate.toString(),
                "people", people.stream()
                        .map(person -> Map.of("name", person.name(), "isSelf", person.self()))
                        .toList(),
                "expenseCategories", expenseCategories,
                "incomeCategories", incomeCategories,
                "defaultSplitMode", "EQUAL");
    }
}

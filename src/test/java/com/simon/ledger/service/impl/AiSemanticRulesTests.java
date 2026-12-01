package com.simon.ledger.service.impl;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiSemanticRulesTests {
    private final AiSemanticRules rules = new AiSemanticRules();

    @Test
    void mapsExactNamesAndFuzzyCandidatesSeparately() {
        var context = new AiParsingContext("我付了住宿费", "旅行", "CNY",
                java.time.ZoneId.of("Asia/Shanghai"), LocalDate.of(2026, 10, 5),
                List.of(new AiParsingContext.PersonCandidate("self", "张三", true),
                        new AiParsingContext.PersonCandidate("other", "小张", false)),
                List.of(), List.of());
        assertEquals(List.of("self"), rules.match("我", context).stream()
                .map(AiParsingContext.PersonCandidate::uuid).toList());
        assertEquals(List.of("other"), rules.match("小张", context).stream()
                .map(AiParsingContext.PersonCandidate::uuid).toList());

        var fuzzy = rules.matchName("老张", context);
        assertEquals(List.of("other"), fuzzy.candidates().stream()
                .map(AiParsingContext.PersonCandidate::uuid).toList());
        assertTrue(fuzzy.approximate());
    }

    @Test
    void matchesHomophonesAcrossLedgerPeople() {
        var context = new AiParsingContext("张威垫付了住宿", "旅行", "CNY",
                java.time.ZoneId.of("Asia/Shanghai"), LocalDate.of(2026, 10, 5),
                List.of(new AiParsingContext.PersonCandidate("p-zhang", "张伟", false)),
                List.of(), List.of());
        var match = rules.matchName("张威", context);
        assertEquals(List.of("p-zhang"), match.candidates().stream()
                .map(AiParsingContext.PersonCandidate::uuid).toList());
        assertTrue(match.approximate());
    }

    @Test
    void mapsCategoriesAgainstTheCurrentLedgerAndResolvesRelativeDays() {
        var context = new AiParsingContext("昨天酒店400", "旅行", "CNY",
                java.time.ZoneId.of("Asia/Shanghai"), LocalDate.of(2026, 10, 5), List.of(),
                List.of("居住", "餐饮", "交通"), List.of("工资"));
        assertEquals("居住", rules.category("酒店", 0, context));
        assertEquals("餐饮", rules.category("早餐", 0, context));
        assertEquals(null, rules.category("住宿", 1, context));
        assertEquals(LocalDate.of(2026, 10, 4), rules.resolveDay("昨天", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 10, 3), rules.resolveDay("前天", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 10, 2), rules.resolveDay("大前天", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 10, 3), rules.resolveDay("上周六", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 10, 7), rules.resolveDay("这周三", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 10, 7), rules.resolveDay("本周三", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 9, 30), rules.resolveDay("礼拜三", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 3, 5), rules.resolveDay("3月5号", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 10, 5), rules.resolveDay("5号", context.referenceDate()));
        assertEquals(LocalDate.of(2026, 10, 5), rules.resolveDay("2026-10-05", context.referenceDate()));
    }

    @Test
    void findsSharedDatesInsideASentencePrefix() {
        var reference = LocalDate.of(2026, 10, 5);
        assertTrue(rules.findDay("张三昨天垫付打车30，", reference).isPresent());
        assertEquals(LocalDate.of(2026, 10, 4),
                rules.findDay("张三昨天垫付打车30，", reference).orElseThrow());
        assertFalse(rules.findDay("张三垫付打车30，", reference).isPresent());
    }

    @Test
    void recognizesRepeatedPerPersonAmountsWithoutCurrencyUnits() {
        assertTrue(rules.hasUnsupportedSplitEvidence("张三承担300李四承担100"));
        assertTrue(rules.hasUnsupportedSplitEvidence("张三承担了300李四承担了100"));
        assertTrue(rules.hasUnsupportedSplitEvidence("张三付300，李四付100"));
        assertTrue(rules.hasUnsupportedSplitEvidence("张三和李四分别垫付住宿"));
        assertFalse(rules.hasUnsupportedSplitEvidence("住宿400，张三垫付，大家使用"));
    }
}

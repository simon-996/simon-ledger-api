package com.simon.ledger.service.impl;

import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class AiSemanticRules {
    private static final Pattern ALLOCATION_AMOUNT = Pattern.compile(
            "(?:承担|分摊|付|支付)了?\\s*(?:\\d+(?:\\.\\d{1,2})?|[零〇一二两三四五六七八九十百千万]+)(?!\\d)");
    private static final Pattern NEGATED_ALL = Pattern.compile(
            "(?:不是|并非|没有|未)\\s*(?:所有人|全体|全部人|大家|所有成员)"
                    + "|(?:所有人|全体|全部人|大家|所有成员)(?:都|全)?(?:没|未|不)");
    private static final Pattern WEEK_THIS = Pattern.compile("(?:这周|本周)([一二三四五六日天])");
    private static final Pattern WEEK_LAST = Pattern.compile("上周([一二三四五六日天])");
    private static final Pattern WEEK_PLAIN = Pattern.compile("礼拜([一二三四五六日天])");
    private static final Pattern MONTH_DAY = Pattern.compile("(?<!\\d)(\\d{1,2})月(\\d{1,2})[日号]");
    private static final Pattern DAY_ONLY = Pattern.compile("(?<!\\d)(\\d{1,2})[日号]");
    private static final Map<String, List<String>> CATEGORY_ALIASES = Map.ofEntries(
            Map.entry("住宿", List.of("住宿", "居住")),
            Map.entry("酒店", List.of("住宿", "居住")),
            Map.entry("宾馆", List.of("住宿", "居住")),
            Map.entry("住店", List.of("住宿", "居住")),
            Map.entry("房费", List.of("住宿", "居住")),
            Map.entry("早餐", List.of("餐饮")),
            Map.entry("午餐", List.of("餐饮")),
            Map.entry("晚餐", List.of("餐饮")),
            Map.entry("吃饭", List.of("餐饮")),
            Map.entry("聚餐", List.of("餐饮")),
            Map.entry("打车", List.of("交通")),
            Map.entry("出租车", List.of("交通")),
            Map.entry("公交", List.of("交通")),
            Map.entry("地铁", List.of("交通")),
            Map.entry("薪资", List.of("工资")));

    public record NameMatch(List<AiParsingContext.PersonCandidate> candidates, boolean approximate) {
        public NameMatch {
            candidates = List.copyOf(candidates);
        }
    }

    public List<AiParsingContext.PersonCandidate> match(String name, AiParsingContext context) {
        return matchName(name, context).candidates();
    }

    /**
     * Exact match first, then pinyin homophones and one-edit/abbreviation candidates.
     * Fuzzy hits are always approximate so the review UI asks the user to confirm.
     */
    public NameMatch matchName(String name, AiParsingContext context) {
        if (name == null || name.isBlank()) return new NameMatch(List.of(), false);
        String normalized = AiPersonMatcher.normalize(name);
        if ("我".equals(normalized)) {
            var selves = context.people().stream().filter(AiParsingContext.PersonCandidate::self).toList();
            return new NameMatch(selves, false);
        }
        var exact = context.people().stream()
                .filter(person -> normalized.equals(AiPersonMatcher.normalize(person.name()))).toList();
        if (!exact.isEmpty()) return new NameMatch(exact, false);

        var spokenSounds = AiPersonMatcher.sounds(normalized);
        List<AiParsingContext.PersonCandidate> homophones = context.people().stream()
                .filter(person -> {
                    var candidateSounds = AiPersonMatcher.sounds(AiPersonMatcher.normalize(person.name()));
                    return AiPersonMatcher.overlaps(spokenSounds, candidateSounds)
                            && AiPersonMatcher.unambiguous(spokenSounds)
                            && AiPersonMatcher.unambiguous(candidateSounds);
                })
                .toList();
        if (!homophones.isEmpty()) return new NameMatch(homophones, true);

        List<AiParsingContext.PersonCandidate> candidates = new ArrayList<>();
        for (var person : context.people()) {
            String candidateName = AiPersonMatcher.normalize(person.name());
            if (AiPersonMatcher.oneEditApart(normalized, candidateName)
                    || AiPersonMatcher.isAbbreviation(normalized, candidateName)) {
                candidates.add(person);
            }
        }
        return new NameMatch(candidates, !candidates.isEmpty());
    }

    public LocalDate resolveDay(String expression, LocalDate reference) {
        if (expression == null || expression.isBlank()) return reference;
        String value = expression.trim();
        return switch (value) {
            case "今天" -> reference;
            case "昨天", "昨晚" -> reference.minusDays(1);
            case "前天" -> reference.minusDays(2);
            case "大前天" -> reference.minusDays(3);
            case "明天" -> reference.plusDays(1);
            case "后天" -> reference.plusDays(2);
            default -> resolveStructuredDay(value, reference);
        };
    }

    private LocalDate resolveStructuredDay(String value, LocalDate reference) {
        Matcher thisWeek = WEEK_THIS.matcher(value);
        if (thisWeek.matches()) return weekDay(reference, thisWeek.group(1), false);
        Matcher lastWeek = WEEK_LAST.matcher(value);
        if (lastWeek.matches()) return weekDay(reference, lastWeek.group(1), true);
        Matcher plainWeek = WEEK_PLAIN.matcher(value);
        if (plainWeek.matches()) {
            LocalDate day = weekDay(reference, plainWeek.group(1), false);
            return day.isAfter(reference) ? day.minusWeeks(1) : day;
        }
        Matcher monthDay = MONTH_DAY.matcher(value);
        if (monthDay.matches()) {
            int month = Integer.parseInt(monthDay.group(1));
            int dayOfMonth = Integer.parseInt(monthDay.group(2));
            LocalDate day = monthAndDay(reference, reference.getYear(), month, dayOfMonth);
            if (day.isAfter(reference)) day = monthAndDay(reference, reference.getYear() - 1, month, dayOfMonth);
            return day;
        }
        Matcher dayOnly = DAY_ONLY.matcher(value);
        if (dayOnly.matches()) {
            int dayOfMonth = Integer.parseInt(dayOnly.group(1));
            LocalDate day = monthAndDay(reference, reference.getYear(), reference.getMonthValue(), dayOfMonth);
            if (day.isAfter(reference)) {
                LocalDate previousMonth = reference.minusMonths(1);
                day = monthAndDay(previousMonth, previousMonth.getYear(), previousMonth.getMonthValue(), dayOfMonth);
            }
            return day;
        }
        return LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
    }

    private static LocalDate weekDay(LocalDate reference, String day, boolean previousWeek) {
        String weekdays = "一二三四五六日";
        char resolved = day.charAt(0) == '天' ? '日' : day.charAt(0);
        LocalDate monday = reference.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate result = monday.plusDays(weekdays.indexOf(resolved));
        return previousWeek ? result.minusWeeks(1) : result;
    }

    private static LocalDate monthAndDay(LocalDate reference, int year, int month, int dayOfMonth) {
        int maxDay = YearMonth.of(year, month).lengthOfMonth();
        if (dayOfMonth < 1 || dayOfMonth > maxDay) {
            throw new java.time.DateTimeException("Invalid month day");
        }
        return LocalDate.of(year, month, dayOfMonth);
    }

    /**
     * Finds a date expression in a sentence prefix so later clauses can share the
     * date stated once at the start (for example "昨天打车30，吃饭50").
     */
    public Optional<LocalDate> findDay(String text, LocalDate reference) {
        if (text == null || text.isBlank()) return Optional.empty();
        int earliest = Integer.MAX_VALUE;
        String chosen = null;
        for (String token : List.of("大前天", "前天", "昨天", "昨晚", "今天", "明天", "后天")) {
            int at = text.lastIndexOf(token);
            if (at >= 0 && at < earliest) {
                earliest = at;
                chosen = token;
            }
        }
        for (Pattern pattern : List.of(WEEK_THIS, WEEK_LAST, WEEK_PLAIN, MONTH_DAY, DAY_ONLY)) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                if (matcher.start() < earliest) {
                    earliest = matcher.start();
                    chosen = matcher.group();
                }
            }
        }
        if (chosen == null) return Optional.empty();
        try {
            return Optional.of(resolveDay(chosen, reference));
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }

    public String category(String suggestion, int type, AiParsingContext context) {
        var candidates = type == 1 ? context.incomeCategories() : context.expenseCategories();
        if (suggestion == null || suggestion.isBlank()) return null;
        String value = suggestion.trim();
        if (candidates.contains(value)) return value;
        return CATEGORY_ALIASES.getOrDefault(value, List.of()).stream()
                .filter(candidates::contains).findFirst().orElse(null);
    }

    public boolean hasAllParticipantsEvidence(String source) {
        return containsAny(source, "所有人", "全体", "全部人", "大家", "所有成员")
                && !NEGATED_ALL.matcher(source).find();
    }

    public boolean hasDateEvidence(String source) {
        if (source == null) return false;
        if (containsAny(source, "今天", "昨天", "昨晚", "前天", "大前天", "明天", "后天",
                "上周", "这周", "本周", "礼拜", "周末")) return true;
        return source.matches("(?s).*\\d{4}-\\d{1,2}-\\d{1,2}.*")
                || MONTH_DAY.matcher(source).find() || DAY_ONLY.matcher(source).find();
    }

    public boolean hasTimeEvidence(String source) {
        return source.matches("(?s).*\\d{1,2}[:：点时]\\d{1,2}.*")
                || containsAny(source, "凌晨", "早上", "上午", "中午", "下午", "晚上");
    }

    public boolean hasPaymentEvidence(String source) {
        return containsAny(source, "垫付", "代付", "先付", "先出", "付了", "支付", "付款", "付", "出了");
    }

    public boolean hasSharedPoolEvidence(String source) {
        return containsAny(source, "共同钱包", "公共钱包", "公款", "公共资金", "共同账户", "公共账户");
    }

    public boolean hasUnsupportedSplitEvidence(String source) {
        if (containsAny(source, "分别承担", "各自承担", "各付", "分别付", "分别垫付",
                "各自垫付", "分别代付", "各自代付", "分别付款", "各自付款", "不等额", "按比例", "分成")) {
            return true;
        }
        if (source.matches("(?s).*\\d+(?:\\.\\d+)?\\s*(?:元|块|块钱).+\\d+(?:\\.\\d+)?\\s*(?:元|块|块钱).*")) {
            return true;
        }
        Matcher allocationAmounts = ALLOCATION_AMOUNT.matcher(source);
        int allocationCount = 0;
        while (allocationAmounts.find()) {
            if (++allocationCount >= 2) return true;
        }
        return source.matches("(?s).*(?:[零〇一二两三四五六七八九十百千\\d]+)比(?:[零〇一二两三四五六七八九十百千\\d]+).*?");
    }

    private static boolean containsAny(String value, String... choices) {
        if (value == null) return false;
        for (String choice : choices) if (value.contains(choice)) return true;
        return false;
    }
}

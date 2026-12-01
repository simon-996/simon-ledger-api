package com.simon.ledger.service.impl;

import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class AiUsageLimiter {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String KILL_SWITCH_KEY = "ai:kill-switch";
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>(
            "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1]); end; "
                    + "if n>tonumber(ARGV[2]) then return 0 else return 1 end", Long.class);
    private final StringRedisTemplate redis;
    private final int perUserLimit;
    private final int globalLimit;
    @Value("${ledger.ai.concurrent-user-limit:1}") private int concurrentUserLimit = 1;
    @Value("${ledger.ai.concurrent-instance-limit:4}") private int concurrentInstanceLimit = 4;
    private final java.util.Map<Long, Integer> activeUsers = new java.util.HashMap<>();
    private int activeRequests;

    /** Per-instance admission is bounded and fail-fast; no queued request bodies accumulate. */
    public synchronized Permit acquire(Long userId) {
        int perUser = activeUsers.getOrDefault(userId, 0);
        if (activeRequests >= concurrentInstanceLimit || perUser >= concurrentUserLimit) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "AI 请求正在处理中，请稍后重试");
        }
        activeRequests++;
        activeUsers.put(userId, perUser + 1);
        return new Permit(userId);
    }
    public final class Permit implements AutoCloseable {
        private final Long userId;
        private boolean closed;
        private Permit(Long userId) { this.userId = userId; }
        @Override public void close() {
            synchronized (AiUsageLimiter.this) {
                if (closed) return;
                closed = true;
                activeRequests--;
                activeUsers.computeIfPresent(userId, (id, count) -> count == 1 ? null : count - 1);
            }
        }
    }

    public AiUsageLimiter(StringRedisTemplate redis,
                          @Value("${ledger.ai.daily-user-limit:30}") int perUserLimit,
                          @Value("${ledger.ai.daily-global-limit:1000}") int globalLimit) {
        this.redis = redis;
        this.perUserLimit = perUserLimit;
        this.globalLimit = globalLimit;
    }

    public void consume(String operation, Long userId) {
        if (!"parse".equals(operation) && !"transcribe".equals(operation)) {
            throw new IllegalArgumentException("Unknown AI operation");
        }
        String day = LocalDate.now(ZONE).format(DateTimeFormatter.BASIC_ISO_DATE);
        long ttl = Math.max(60, Duration.between(ZonedDateTime.now(ZONE),
                LocalDate.now(ZONE).plusDays(1).atStartOfDay(ZONE)).getSeconds() + 60);
        check("ai:" + operation + ":" + day + ":user:" + userId, ttl, perUserLimit);
        check("ai:" + operation + ":" + day + ":global", ttl, globalLimit);
    }

    public boolean killSwitchEnabled() {
        try {
            return "1".equals(redis.opsForValue().get(KILL_SWITCH_KEY));
        } catch (RuntimeException exception) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "AI 服务暂不可用，请稍后重试");
        }
    }

    public void setKillSwitch(boolean enabled) {
        try {
            if (enabled) {
                redis.opsForValue().set(KILL_SWITCH_KEY, "1");
            } else {
                redis.delete(KILL_SWITCH_KEY);
            }
        } catch (RuntimeException exception) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "熔断开关更新失败，请稍后重试");
        }
    }

    public Usage usageToday() {
        String day = LocalDate.now(ZONE).format(DateTimeFormatter.BASIC_ISO_DATE);
        try {
            long parseUsed = readLong("ai:parse:" + day + ":global");
            long transcribeUsed = readLong("ai:transcribe:" + day + ":global");
            Map<Long, long[]> counts = new HashMap<>();
            try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions()
                    .match("ai:*:" + day + ":user:*")
                    .count(1000)
                    .build())) {
                while (cursor.hasNext()) {
                    String key = cursor.next();
                    String[] parts = key.split(":");
                    if (parts.length != 5) continue;
                    Long userId;
                    long value;
                    try {
                        userId = Long.valueOf(parts[4]);
                        value = Long.parseLong(redis.opsForValue().get(key));
                    } catch (NumberFormatException | NullPointerException ignored) {
                        continue;
                    }
                    long[] entry = counts.computeIfAbsent(userId, ignored -> new long[2]);
                    if ("parse".equals(parts[1])) entry[0] = value;
                    if ("transcribe".equals(parts[1])) entry[1] = value;
                }
            }
            return new Usage(parseUsed, transcribeUsed, perUserLimit, globalLimit, counts);
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "AI 用量统计暂时不可用，请稍后重试");
        }
    }

    private long readLong(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    public record Usage(long parseUsed, long transcribeUsed, int perUserLimit, int globalLimit,
                        Map<Long, long[]> userCounts) {
    }

    private void check(String key, long ttl, int max) {
        final Long result;
        try {
            result = redis.execute(INCREMENT, List.of(key), Long.toString(ttl), Integer.toString(max));
        } catch (RuntimeException exception) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "AI 服务暂不可用，请稍后重试");
        }
        if (result == null) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "AI 服务暂不可用，请稍后重试");
        }
        if (result == 0L) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "今日 AI 记账次数已用完");
        }
    }
}

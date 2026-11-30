package com.simon.ledger.service.impl;

import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Small fixed-window limiter for unauthenticated credential endpoints.
 *
 * Redis failures fail open: an outage should not lock every user out of login.
 */
@Slf4j
@Component
public class AuthRateLimiter {

    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>(
            "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1]); end; "
                    + "if n>tonumber(ARGV[2]) then return 0 else return 1 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final int loginPerMinute;
    private final int registerPerMinute;
    private final int adminLoginPerMinute;

    public AuthRateLimiter(
            StringRedisTemplate redis,
            @Value("${ledger.auth.login-per-minute:10}") int loginPerMinute,
            @Value("${ledger.auth.register-per-minute:5}") int registerPerMinute,
            @Value("${ledger.auth.admin-login-per-minute:10}") int adminLoginPerMinute
    ) {
        this.redis = redis;
        this.loginPerMinute = loginPerMinute;
        this.registerPerMinute = registerPerMinute;
        this.adminLoginPerMinute = adminLoginPerMinute;
    }

    public void checkLogin(HttpServletRequest request, String account) {
        check("login:ip:" + clientIp(request), loginPerMinute);
        check("login:account:" + digest(account), loginPerMinute);
    }

    public void checkAdminLogin(HttpServletRequest request, String account) {
        check("admin-login:ip:" + clientIp(request), adminLoginPerMinute);
        check("admin-login:account:" + digest(account), adminLoginPerMinute);
    }

    public void checkRegister(HttpServletRequest request) {
        check("register:ip:" + clientIp(request), registerPerMinute);
    }

    private void check(String key, int limit) {
        try {
            Long result = redis.execute(
                    INCREMENT,
                    List.of(key),
                    "60",
                    Integer.toString(limit));
            if (result != null && result == 0L) {
                throw new BusinessException(
                        ErrorCode.TOO_MANY_REQUESTS,
                        "操作过于频繁，请稍后再试");
            }
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("auth rate limiter unavailable key={}", key, exception);
        }
    }

    private String clientIp(HttpServletRequest request) {
        if (request == null) return "unknown";
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",", 2)[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
    }

    private String digest(String account) {
        String normalized = account == null ? "" : account.trim().toLowerCase();
        return DigestUtils.md5DigestAsHex(
                normalized.getBytes(StandardCharsets.UTF_8));
    }
}

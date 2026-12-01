package com.simon.ledger.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.dto.resp.CurrencyReferenceResp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class CurrencyReferenceService {

    static final List<String> COMMON_CURRENCIES = List.of(
            "CNY", "USD", "EUR", "JPY", "GBP", "HKD", "MOP", "KRW",
            "TWD", "THB", "SGD", "MYR", "VND", "AUD", "CAD", "CHF");
    private static final String CACHE_KEY = "currency:reference:CNY";
    private static final Duration FRESH_FOR = Duration.ofHours(6);
    private static final Duration CACHE_TTL = Duration.ofDays(30);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String referenceUrl;
    private final Duration timeout;
    private final String source;

    @Autowired
    public CurrencyReferenceService(
            StringRedisTemplate redis,
            ObjectMapper objectMapper,
            @Value("${ledger.currency.reference-url:https://open.er-api.com/v6/latest/CNY}") String referenceUrl,
            @Value("${ledger.currency.reference-timeout-ms:2500}") long timeoutMs,
            @Value("${ledger.currency.reference-source:open.er-api.com}") String source) {
        this(redis, objectMapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build(),
                referenceUrl, Duration.ofMillis(timeoutMs), source);
    }

    CurrencyReferenceService(StringRedisTemplate redis, ObjectMapper objectMapper,
                             HttpClient httpClient, String referenceUrl,
                             Duration timeout, String source) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.referenceUrl = referenceUrl;
        this.timeout = timeout;
        this.source = source;
    }

    public CurrencyReferenceResp reference() {
        CurrencyReferenceResp cached = readCache();
        if (cached != null && isFresh(cached.getUpdatedAt())) {
            cached.setStale(false);
            return cached;
        }
        try {
            CurrencyReferenceResp fetched = fetch();
            writeCache(fetched);
            return fetched;
        } catch (Exception error) {
            if (cached != null) {
                cached.setStale(true);
                return cached;
            }
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "参考汇率暂时不可用，请稍后重试或手动填写");
        }
    }

    private boolean isFresh(String updatedAt) {
        try {
            return Instant.parse(updatedAt).isAfter(Instant.now().minus(FRESH_FOR));
        } catch (Exception ignored) {
            return false;
        }
    }

    private CurrencyReferenceResp fetch() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(referenceUrl))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Reference rate upstream returned " + response.statusCode());
        }
        JsonNode root = objectMapper.readTree(response.body());
        JsonNode rates = root.path("rates");
        if (!rates.isObject()) {
            throw new IllegalStateException("Reference rate payload has no rates");
        }
        Map<String, BigDecimal> ratesToCny = new LinkedHashMap<>();
        for (String code : COMMON_CURRENCIES) {
            if ("CNY".equals(code)) {
                ratesToCny.put(code, BigDecimal.ONE);
                continue;
            }
            JsonNode value = rates.get(code);
            if (value == null || !value.isNumber() || value.decimalValue().signum() <= 0) {
                continue;
            }
            ratesToCny.put(code, BigDecimal.ONE
                    .divide(value.decimalValue(), 8, RoundingMode.HALF_UP)
                    .stripTrailingZeros());
        }
        if (ratesToCny.size() < COMMON_CURRENCIES.size()) {
            throw new IllegalStateException("Reference rate payload misses common currencies");
        }
        CurrencyReferenceResp resp = new CurrencyReferenceResp();
        resp.setUpdatedAt(Instant.now().toString());
        resp.setSource(source);
        resp.setStale(false);
        resp.setRatesToCny(ratesToCny);
        return resp;
    }

    private CurrencyReferenceResp readCache() {
        try {
            String json = redis.opsForValue().get(CACHE_KEY);
            return json == null ? null : objectMapper.readValue(json, CurrencyReferenceResp.class);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void writeCache(CurrencyReferenceResp resp) {
        try {
            redis.opsForValue().set(CACHE_KEY, objectMapper.writeValueAsString(resp), CACHE_TTL);
        } catch (Exception ignored) {
            // A cache outage must not fail the user request.
        }
    }
}

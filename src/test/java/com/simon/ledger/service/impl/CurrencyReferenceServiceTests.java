package com.simon.ledger.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.simon.ledger.dto.resp.CurrencyReferenceResp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CurrencyReferenceServiceTests {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, String> cache = new HashMap<>();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private HttpServer server;
    private final AtomicInteger upstreamCalls = new AtomicInteger();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenAnswer(invocation -> cache.get(invocation.getArgument(0)));
        doAnswer(invocation -> {
            cache.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void fetchesSixteenCurrenciesAndUsesSixHourCache() throws Exception {
        startServer(true);
        CurrencyReferenceService service = service(Duration.ofSeconds(2));

        CurrencyReferenceResp first = service.reference();
        CurrencyReferenceResp second = service.reference();

        assertEquals(16, first.getRatesToCny().size());
        assertEquals(BigDecimal.ONE, first.getRatesToCny().get("CNY"));
        assertEquals(new BigDecimal("7.14285714"), first.getRatesToCny().get("USD"));
        assertFalse(first.isStale());
        assertFalse(second.isStale());
        assertEquals(1, upstreamCalls.get());
    }

    @Test
    void returnsStaleCacheWhenUpstreamFails() throws Exception {
        CurrencyReferenceResp cached = new CurrencyReferenceResp();
        cached.setUpdatedAt(Instant.now().minus(Duration.ofHours(8)).toString());
        cached.setSource("open.er-api.com");
        cached.setRatesToCny(Map.of("CNY", BigDecimal.ONE, "USD", new BigDecimal("7.24")));
        cache.put("currency:reference:CNY", mapper.writeValueAsString(cached));
        startServer(false);
        CurrencyReferenceService service = service(Duration.ofMillis(500));

        CurrencyReferenceResp response = service.reference();

        assertTrue(response.isStale());
        assertEquals(new BigDecimal("7.24"), response.getRatesToCny().get("USD"));
    }

    private CurrencyReferenceService service(Duration timeout) throws Exception {
        int port = server == null ? 1 : server.getAddress().getPort();
        return new CurrencyReferenceService(redis, mapper,
                HttpClient.newBuilder().connectTimeout(timeout).build(),
                "http://127.0.0.1:" + port + "/v6/latest/CNY", timeout, "open.er-api.com");
    }

    private void startServer(boolean upstreamHealthy) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v6/latest/CNY", exchange -> {
            upstreamCalls.incrementAndGet();
            if (!upstreamHealthy) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            byte[] body = mapper.writeValueAsBytes(Map.of("rates", upstreamRates()));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    private Map<String, BigDecimal> upstreamRates() {
        Map<String, BigDecimal> rates = new LinkedHashMap<>();
        rates.put("CNY", BigDecimal.ONE);
        rates.put("USD", new BigDecimal("0.14"));
        rates.put("EUR", new BigDecimal("0.12"));
        rates.put("JPY", new BigDecimal("21.2"));
        rates.put("GBP", new BigDecimal("0.11"));
        rates.put("HKD", new BigDecimal("1.09"));
        rates.put("MOP", new BigDecimal("1.12"));
        rates.put("KRW", new BigDecimal("191.0"));
        rates.put("TWD", new BigDecimal("4.39"));
        rates.put("THB", new BigDecimal("4.75"));
        rates.put("SGD", new BigDecimal("0.19"));
        rates.put("MYR", new BigDecimal("0.65"));
        rates.put("VND", new BigDecimal("3550.0"));
        rates.put("AUD", new BigDecimal("0.21"));
        rates.put("CAD", new BigDecimal("0.19"));
        rates.put("CHF", new BigDecimal("0.12"));
        return rates;
    }
}

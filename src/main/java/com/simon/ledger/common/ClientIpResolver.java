package com.simon.ledger.common;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Resolves the client IP without trusting headers sent by arbitrary callers.
 *
 * Forwarding headers are only considered when the TCP peer itself is listed in
 * {@code ledger.auth.trusted-proxies}. Deployments behind a reverse proxy must
 * either keep the proxy address in that list (loopback by default) or set the
 * property explicitly; otherwise every request is keyed by the proxy address.
 */
@Component
public class ClientIpResolver {

    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3}\\.){3}\\d{1,3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]+");

    private final List<CidrRule> trusted;

    public ClientIpResolver(
            @Value("${ledger.auth.trusted-proxies:127.0.0.1/32,::1/128}") String trustedProxies) {
        this.trusted = parseRules(trustedProxies);
    }

    public String resolve(HttpServletRequest request) {
        if (request == null) return "unknown";
        String peer = normalize(request.getRemoteAddr());
        if (peer == null || peer.isBlank()) return "unknown";
        if (!isTrusted(peer)) return peer;
        String realIp = normalize(request.getHeader("X-Real-IP"));
        if (realIp != null) return realIp;
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null) {
            String[] hops = forwarded.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                String hop = normalize(hops[i]);
                if (hop == null) continue;
                if (!isTrusted(hop)) return hop;
            }
        }
        return peer;
    }

    private boolean isTrusted(String ip) {
        for (CidrRule rule : trusted) {
            if (rule.matches(ip)) return true;
        }
        return false;
    }

    private static List<CidrRule> parseRules(String spec) {
        List<CidrRule> rules = new ArrayList<>();
        if (spec == null || spec.isBlank()) return rules;
        for (String raw : spec.split(",")) {
            String item = raw.trim();
            if (item.isEmpty()) continue;
            rules.add(CidrRule.parse(item));
        }
        return rules;
    }

    static String normalize(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1).trim();
        }
        if (value.isEmpty() || !looksLikeIpLiteral(value)) return null;
        if (IPV4.matcher(value).matches()) return validIpv4(value) ? value : null;
        if (!IPV6.matcher(value).matches() || !value.contains(":")) return null;
        if (value.toLowerCase(Locale.ROOT).startsWith("::ffff:") && value.contains(".")) {
            String mapped = value.substring(7);
            return validIpv4(mapped) ? mapped : null;
        }
        try {
            return InetAddress.getByName(value).getHostAddress().toLowerCase(Locale.ROOT);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean looksLikeIpLiteral(String value) {
        return IPV4.matcher(value).matches() || (IPV6.matcher(value).matches() && value.contains(":"));
    }

    private static boolean validIpv4(String value) {
        String[] parts = value.split("\\.");
        if (parts.length != 4) return false;
        for (String part : parts) {
            try {
                int octet = Integer.parseInt(part);
                if (octet < 0 || octet > 255) return false;
            } catch (NumberFormatException exception) {
                return false;
            }
        }
        return true;
    }

    private record CidrRule(long network, int prefix, String exactIp) {

        static CidrRule parse(String value) {
            String item = value.trim();
            if (item.contains("/")) {
                String[] parts = item.split("/", 2);
                String ip = normalize(parts[0]);
                if (ip == null) {
                    throw new IllegalArgumentException("invalid trusted proxy address: " + value);
                }
                int prefix;
                try {
                    prefix = Integer.parseInt(parts[1]);
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("invalid trusted proxy CIDR: " + value);
                }
                if (ip.contains(":")) {
                    if (prefix != 128) {
                        throw new IllegalArgumentException(
                                "trusted proxy IPv6 only supports /128: " + value);
                    }
                    return new CidrRule(0, 32, ip);
                }
                if (prefix < 0 || prefix > 32) {
                    throw new IllegalArgumentException("invalid trusted proxy CIDR prefix: " + value);
                }
                return new CidrRule(ipv4ToLong(ip), prefix, null);
            }
            String ip = normalize(item);
            if (ip == null) {
                throw new IllegalArgumentException("invalid trusted proxy address: " + value);
            }
            return new CidrRule(0, 32, ip);
        }

        boolean matches(String ip) {
            if (exactIp != null) return exactIp.equals(ip);
            if (!IPV4.matcher(ip).matches()) return false;
            long mask = prefix == 0 ? 0 : 0xFFFFFFFFL << (32 - prefix);
            return (ipv4ToLong(ip) & mask) == (network & mask);
        }

        private static long ipv4ToLong(String ip) {
            String[] parts = ip.split("\\.");
            long result = 0;
            for (String part : parts) {
                result = (result << 8) | Integer.parseInt(part);
            }
            return result & 0xFFFFFFFFL;
        }
    }
}

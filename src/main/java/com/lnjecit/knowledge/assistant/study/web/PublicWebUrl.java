package com.lnjecit.knowledge.assistant.study.web;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;

public final class PublicWebUrl {
    private static final Set<String> INTERNAL_SUFFIXES = Set.of(
            "localhost",
            "local",
            "internal",
            "intranet",
            "lan",
            "home",
            "corp",
            "test",
            "example",
            "invalid",
            "onion",
            "arpa",
            "localdomain");

    private PublicWebUrl() {}

    public static boolean accepts(String value) {
        if (value == null || value.length() > 2000) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            int port = uri.getPort();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || host == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawAuthority().endsWith(":")
                    || port == 0
                    || port > 65535) {
                return false;
            }
            if (host.startsWith("[")) {
                return publicIpv6(host);
            }
            host = host.toLowerCase(Locale.ROOT);
            if (host.endsWith(".")) {
                host = host.substring(0, host.length() - 1);
            }
            if (host.matches("[0-9.]+")) {
                return publicIpv4(host);
            }
            int dot = host.lastIndexOf('.');
            return dot > 0
                    && host.length() <= 253
                    && host.substring(dot + 1).matches("[a-z][a-z0-9-]*")
                    && !INTERNAL_SUFFIXES.contains(host.substring(dot + 1))
                    && !host.matches("(?i)(?:0x[0-9a-f]+|[0-9]+)(?:\\.(?:0x[0-9a-f]+|[0-9]+))*");
        } catch (IllegalArgumentException | UnknownHostException invalid) {
            return false;
        }
    }

    private static boolean publicIpv4(String host) {
        if (!host.matches("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}")) {
            return false;
        }
        String[] parts = host.split("\\.");
        int a = Integer.parseInt(parts[0]);
        int b = Integer.parseInt(parts[1]);
        int c = Integer.parseInt(parts[2]);
        int d = Integer.parseInt(parts[3]);
        return a > 0
                && a < 224
                && b < 256
                && c < 256
                && d < 256
                && a != 10
                && a != 127
                && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 169 && b == 254)
                && !(a == 172 && b >= 16 && b <= 31)
                && !(a == 192 && (b == 168 || (b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99)))
                && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                && !(a == 203 && b == 0 && c == 113);
    }

    private static boolean publicIpv6(String host) throws UnknownHostException {
        // URI 已校验方括号中的 IPv6 字面量。排除作用域标识，避免接口查询。
        if (host.contains("%")) {
            return false;
        }
        byte[] address = InetAddress.getByName(host).getAddress();
        int first = address[0] & 0xff;
        int second = address[1] & 0xff;
        return address.length == 16
                && (first & 0xe0) == 0x20
                && !(first == 0x20
                        && (second == 0x02
                                || (second == 0x01
                                        && ((address[2] & 0xff) < 2
                                                || (address[2] == 0x0d && (address[3] & 0xff) == 0xb8)))))
                && !(first == 0x3f && second == 0xff && (address[2] & 0xf0) == 0);
    }
}

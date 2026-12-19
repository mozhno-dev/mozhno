package dev.mozhno.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Parses and matches IP whitelists supporting single IPv4/IPv6 addresses and
 * CIDR ranges. Entries are separated by commas, whitespace or newlines.
 */
public final class IpWhitelist {

    private static final Pattern IPV4 = Pattern.compile(
        "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");

    private IpWhitelist() {
    }

    public static boolean isValid(String whitelist) {
        if (whitelist == null || whitelist.isBlank()) {
            return true;
        }
        List<String> entries = splitEntries(whitelist);
        if (entries.isEmpty()) {
            return false;
        }
        for (String entry : entries) {
            if (parseEntry(entry) == null) {
                return false;
            }
        }
        return true;
    }

    public static boolean matches(String whitelist, String clientIp) {
        if (whitelist == null || whitelist.isBlank()) {
            return true;
        }
        ParsedAddress client = parseAddress(clientIp);
        if (client == null) {
            return false;
        }
        List<String> entries = splitEntries(whitelist);
        if (entries.isEmpty()) {
            return false;
        }
        for (String entry : entries) {
            ParsedEntry parsed = parseEntry(entry);
            if (parsed != null && parsed.matches(client.networkBytes())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitEntries(String whitelist) {
        List<String> entries = new ArrayList<>();
        for (String part : whitelist.split("[,\\s]+")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                entries.add(trimmed);
            }
        }
        return entries;
    }

    private static ParsedEntry parseEntry(String entry) {
        String[] parts = entry.split("/", -1);
        if (parts.length > 2) {
            return null;
        }
        ParsedAddress addr = parseAddress(parts[0]);
        if (addr == null) {
            return null;
        }
        int rawMaxPrefix = addr.rawLength() * 8;
        int prefix = rawMaxPrefix;
        if (parts.length == 2) {
            try {
                prefix = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                return null;
            }
            if (prefix < 0 || prefix > rawMaxPrefix) {
                return null;
            }
        }
        byte[] network = addr.networkBytes();
        // Canonicalized forms (IPv4-mapped, IPv6 loopback) are shorter; clamp the
        // prefix so /128 on ::ffff:a.b.c.d behaves as /32 on a.b.c.d.
        int canonicalMaxPrefix = network.length * 8;
        if (prefix > canonicalMaxPrefix) {
            prefix = canonicalMaxPrefix;
        }
        return new ParsedEntry(network, prefix);
    }

    private static ParsedAddress parseAddress(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        boolean ipv4 = IPV4.matcher(trimmed).matches();
        boolean ipv6 = trimmed.contains(":") && trimmed.matches("^[0-9a-fA-F:.]+$");
        if (!ipv4 && !ipv6) {
            return null;
        }
        int nominalLength = trimmed.contains(":") ? 16 : 4;
        try {
            InetAddress addr = InetAddress.getByName(trimmed);
            byte[] raw = addr.getAddress();
            if (raw.length == 16) {
                if (raw[10] == (byte) 0xff && raw[11] == (byte) 0xff) {
                    // IPv4-mapped IPv6 address.
                    return new ParsedAddress(new byte[]{raw[12], raw[13], raw[14], raw[15]}, nominalLength);
                }
                if (addr.isLoopbackAddress()) {
                    // Treat ::1 as the same loopback identity as 127.0.0.1.
                    return new ParsedAddress(new byte[]{127, 0, 0, 1}, nominalLength);
                }
            }
            // Java normalizes textual IPv4-mapped addresses (::ffff:a.b.c.d) to 4 bytes.
            return new ParsedAddress(raw, nominalLength);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private record ParsedAddress(byte[] networkBytes, int rawLength) {
    }

    private record ParsedEntry(byte[] network, int prefixBits) {
        boolean matches(byte[] candidate) {
            if (candidate.length != network.length) {
                return false;
            }
            int fullBytes = prefixBits / 8;
            int remainingBits = prefixBits % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (candidate[i] != network[i]) {
                    return false;
                }
            }
            if (remainingBits > 0) {
                int mask = (0xFF << (8 - remainingBits)) & 0xFF;
                if ((candidate[fullBytes] & mask) != (network[fullBytes] & mask)) {
                    return false;
                }
            }
            return true;
        }
    }
}

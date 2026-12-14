package com.rollingstone.scm.audit.event;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * Converts IP address literals to the 4/16-byte form stored in {@code VARBINARY(16)} and back.
 *
 * <p>Only literals are accepted: {@link InetAddress#getByName} would otherwise perform a DNS lookup for a host name,
 * which an attacker could abuse (slow lookups, DNS exfiltration). Addresses are normalized on ingestion
 * ({@code ::1} becomes {@code 0:0:0:0:0:0:0:1}) so the stored bytes always render back to the hashed text.</p>
 */
public final class IpAddresses {

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*$");

    private IpAddresses() {
    }

    /** Normalized textual form of an IP literal, or null for null/blank. Throws for anything that is not a literal. */
    public static String normalize(String literal) {
        if (literal == null || literal.isBlank()) {
            return null;
        }
        return parse(literal.trim()).getHostAddress();
    }

    public static byte[] toBytes(String literal) {
        return literal == null ? null : parse(literal).getAddress();
    }

    public static String fromBytes(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        try {
            return InetAddress.getByAddress(bytes).getHostAddress();
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Stored IP address has an invalid length: " + bytes.length, e);
        }
    }

    private static InetAddress parse(String literal) {
        if (!IPV4.matcher(literal).matches() && !IPV6.matcher(literal).matches()) {
            throw new IllegalArgumentException("not an IP address literal");
        }
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("not an IP address literal", e);
        }
    }
}

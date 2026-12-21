package com.rollingstone.scm.warehouseoutbound.engine;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.springframework.stereotype.Component;

/**
 * Human-readable document numbers: prefix, UTC date, six random Crockford base-32 characters, e.g. TX-261218-7K3QF2.
 * Readable on a label or the phone, sortable by day, and unique without a central counter (a clash, about one in a
 * billion per day and prefix, is refused by the unique key and the client retries).
 */
@Component
public class Numbers {

    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyMMdd").withZone(ZoneOffset.UTC);

    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    public Numbers(Clock clock) {
        this.clock = clock;
    }

    public String next(String prefix) {
        StringBuilder b = new StringBuilder(prefix).append('-').append(DAY.format(clock.instant())).append('-');
        for (int i = 0; i < 6; i++) {
            b.append(ALPHABET[random.nextInt(ALPHABET.length)]);
        }
        return b.toString();
    }
}

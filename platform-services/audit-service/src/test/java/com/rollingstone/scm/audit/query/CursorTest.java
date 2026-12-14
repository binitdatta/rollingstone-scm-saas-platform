package com.rollingstone.scm.audit.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.audit.common.error.ApiException;

class CursorTest {

    @Test
    void roundTripsWithMicrosecondPrecision() {
        var c = new AuditQueryService.Cursor(Instant.parse("2026-12-13T10:00:00.123456Z"), 42);
        assertThat(AuditQueryService.Cursor.decode(c.encode())).isEqualTo(c);
    }

    @Test
    void rejectsForgedCursors() {
        assertThatThrownBy(() -> AuditQueryService.Cursor.decode("not-a-cursor")).isInstanceOf(ApiException.BadRequest.class);
    }
}

package com.rollingstone.scm.enterprise.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;

import org.junit.jupiter.api.Test;

class WallClockTimeConverterTest {

    private final WallClockTimeConverter c = new WallClockTimeConverter();

    @Test
    void storesTheWallClockTimeAsWritten() {
        assertThat(c.convertToDatabaseColumn(LocalTime.of(22, 0))).isEqualTo("22:00:00");
        assertThat(c.convertToDatabaseColumn(LocalTime.of(6, 30, 15))).isEqualTo("06:30:15");
        assertThat(c.convertToEntityAttribute("22:00:00")).isEqualTo(LocalTime.of(22, 0));
        assertThat(c.convertToEntityAttribute("06:00:00.000000")).isEqualTo(LocalTime.of(6, 0));
        assertThat(c.convertToDatabaseColumn(null)).isNull();
    }
}

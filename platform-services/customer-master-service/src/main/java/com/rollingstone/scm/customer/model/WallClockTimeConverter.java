package com.rollingstone.scm.customer.model;

import java.time.LocalTime;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Delivery windows are wall-clock times at the ship-to ("06:00-14:00 in Chicago") and must never be shifted between
 * time zones. With hibernate.jdbc.time_zone=UTC (right for the Instant audit columns) Hibernate would also convert
 * LocalTime between UTC and the JVM's zone, storing 22:00 as 04:00 on a server in Chicago. Sending the value as the
 * text "22:00:00" lets MySQL store exactly that in the TIME column.
 */
@Converter
public class WallClockTimeConverter implements AttributeConverter<LocalTime, String> {

    @Override
    public String convertToDatabaseColumn(LocalTime time) {
        return time == null ? null : String.format("%02d:%02d:%02d", time.getHour(), time.getMinute(), time.getSecond());
    }

    @Override
    public LocalTime convertToEntityAttribute(String text) {
        return text == null ? null : LocalTime.parse(text.length() > 8 ? text.substring(0, 8) : text);
    }
}

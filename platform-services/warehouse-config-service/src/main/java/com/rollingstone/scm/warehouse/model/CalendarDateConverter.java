package com.rollingstone.scm.warehouse.model;

import java.time.LocalDate;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Calendar dates (valid from, expires on) are days, not instants, and must never move between time zones. With
 * hibernate.jdbc.time_zone=UTC (right for the audit timestamps) Hibernate would convert a LocalDate through the JVM's
 * zone; east of UTC that stores the day before. Sending the ISO text "2026-12-21" makes MySQL store exactly that day.
 * (enterprise-service learnt the same lesson for opening hours: TIME columns.)
 */
@Converter
public class CalendarDateConverter implements AttributeConverter<LocalDate, String> {

    @Override
    public String convertToDatabaseColumn(LocalDate date) {
        return date == null ? null : date.toString();
    }

    @Override
    public LocalDate convertToEntityAttribute(String text) {
        return text == null ? null : LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
    }
}

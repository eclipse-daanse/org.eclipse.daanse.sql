/*
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*
* Contributors:
*   SmartCity Jena - initial
*   Stefan Bischof (bipolis.org) - initial
*/
package org.eclipse.daanse.sql.jdbc.extract.into.csv;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;

/**
 * How a value of each kind becomes text. A plain record, so that a transformation outside this repository (for
 * example from notations of dates and numbers) builds it without this module knowing it.
 *
 * @param datePattern      a {@link java.time.format.DateTimeFormatter} pattern for dates, or {@code null} for ISO
 *                         ({@code 2026-11-28})
 * @param timePattern      for times, or {@code null} for ISO ({@code 10:15:30.123456})
 * @param timestampPattern for timestamps, or {@code null} for ISO ({@code 2026-11-28T10:15:30.123456})
 * @param zone             the zone a point in time is written in; with no pattern it is written with its offset
 * @param decimalSeparator between the whole and the fractional part of a number
 * @param groupSeparator   between groups of three digits of the whole part, or {@code null} for none
 * @param trueText         the text of true
 * @param falseText        the text of false
 * @param binary           how bytes are written
 */
public record CsvValues(String datePattern, String timePattern, String timestampPattern, ZoneId zone,
        char decimalSeparator, Character groupSeparator, String trueText, String falseText, Binary binary) {

    /** How bytes become text. */
    public enum Binary {
        /** Two hexadecimal digits per byte. */
        HEX,
        /** Base64. */
        BASE64
    }

    /** Checks the components. */
    public CsvValues {
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(trueText, "trueText");
        Objects.requireNonNull(falseText, "falseText");
        Objects.requireNonNull(binary, "binary");
        if (groupSeparator != null && groupSeparator == decimalSeparator) {
            throw new IllegalArgumentException("the group separator must differ from the decimal separator");
        }
    }

    /** ISO dates and times, points in time in UTC, a point as decimal separator, no grouping, true/false, hex. */
    public static CsvValues defaults() {
        return new CsvValues(null, null, null, ZoneOffset.UTC, '.', null, "true", "false", Binary.HEX);
    }

    /** A builder that starts from these values. */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /** Changes one rule at a time. */
    public static final class Builder {

        private String datePattern, timePattern, timestampPattern, trueText, falseText;
        private ZoneId zone;
        private char decimalSeparator;
        private Character groupSeparator;
        private Binary binary;

        private Builder(CsvValues v) {
            datePattern = v.datePattern;
            timePattern = v.timePattern;
            timestampPattern = v.timestampPattern;
            zone = v.zone;
            decimalSeparator = v.decimalSeparator;
            groupSeparator = v.groupSeparator;
            trueText = v.trueText;
            falseText = v.falseText;
            binary = v.binary;
        }

        /** Sets {@link CsvValues#datePattern()}. */
        public Builder date(String pattern) {
            datePattern = pattern;
            return this;
        }

        /** Sets {@link CsvValues#timePattern()}. */
        public Builder time(String pattern) {
            timePattern = pattern;
            return this;
        }

        /** Sets {@link CsvValues#timestampPattern()}. */
        public Builder timestamp(String pattern) {
            timestampPattern = pattern;
            return this;
        }

        /** Sets {@link CsvValues#zone()}. */
        public Builder zone(ZoneId z) {
            zone = z;
            return this;
        }

        /** Sets {@link CsvValues#decimalSeparator()}. */
        public Builder decimalSeparator(char c) {
            decimalSeparator = c;
            return this;
        }

        /** Sets {@link CsvValues#groupSeparator()}. */
        public Builder groupSeparator(Character c) {
            groupSeparator = c;
            return this;
        }

        /** Sets {@link CsvValues#trueText()}. */
        public Builder trueText(String t) {
            trueText = t;
            return this;
        }

        /** Sets {@link CsvValues#falseText()}. */
        public Builder falseText(String t) {
            falseText = t;
            return this;
        }

        /** Sets {@link CsvValues#binary()}. */
        public Builder binary(Binary b) {
            binary = b;
            return this;
        }

        /** The values set so far. */
        public CsvValues build() {
            return new CsvValues(datePattern, timePattern, timestampPattern, zone, decimalSeparator, groupSeparator,
                    trueText, falseText, binary);
        }
    }
}

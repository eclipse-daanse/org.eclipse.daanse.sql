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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * The characters of a CSV file, each one setting; the names are those the CSV importer of this repository reads
 * with, so one description serves both directions. A plain record: a transformation outside this repository (for
 * example from a record description of the Common Warehouse Metamodel) builds it without this module knowing it.
 *
 * @param fieldSeparator   between the fields of a record
 * @param quoteCharacter   around a field that needs it
 * @param quoteStrategy    which fields are quoted beyond those that need it
 * @param lineDelimiter    after each record
 * @param header           whether the first record of each file names the columns
 * @param commentCharacter the character a comment line would start with; a field starting with it is quoted
 * @param nullText         the text of a null value; an empty text and an empty string differ only under
 *                         {@link QuoteStrategy#EMPTY}
 * @param charset          the encoding of the file
 * @param byteOrderMark    whether the file starts with a byte order mark
 */
public record CsvFormat(char fieldSeparator, char quoteCharacter, QuoteStrategy quoteStrategy,
        LineDelimiter lineDelimiter, boolean header, char commentCharacter, String nullText, Charset charset,
        boolean byteOrderMark) {

    /** Which fields are quoted, as FastCSV has it. */
    public enum QuoteStrategy {
        /** Only the fields that contain a separator, a quote, a line break or start with the comment character. */
        REQUIRED,
        /** Every field. */
        ALWAYS,
        /** Every field that is not empty. */
        NON_EMPTY,
        /** Empty fields too, so that an empty string differs from a null written as nothing. */
        EMPTY
    }

    /** The end of a record. */
    public enum LineDelimiter {
        /** A line feed. */
        LF,
        /** A carriage return and a line feed. */
        CRLF,
        /** A carriage return. */
        CR,
        /** The line separator of the platform. */
        PLATFORM
    }

    /** Checks the components. */
    public CsvFormat {
        Objects.requireNonNull(quoteStrategy, "quoteStrategy");
        Objects.requireNonNull(lineDelimiter, "lineDelimiter");
        Objects.requireNonNull(nullText, "nullText");
        Objects.requireNonNull(charset, "charset");
        if (fieldSeparator == quoteCharacter || fieldSeparator == '\n' || fieldSeparator == '\r') {
            throw new IllegalArgumentException("the field separator must differ from the quote and the line break");
        }
    }

    /** Comma, double quote, quotes where needed, LF, a header, {@code #}, null as nothing, UTF-8 without mark. */
    public static CsvFormat defaults() {
        return new CsvFormat(',', '"', QuoteStrategy.REQUIRED, LineDelimiter.LF, true, '#', "", StandardCharsets.UTF_8,
                false);
    }

    /** A builder that starts from these values. */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /** Changes one character at a time. */
    public static final class Builder {

        private char fieldSeparator;
        private char quoteCharacter;
        private char commentCharacter;
        private QuoteStrategy quoteStrategy;
        private LineDelimiter lineDelimiter;
        private boolean header;
        private boolean byteOrderMark;
        private String nullText;
        private Charset charset;

        private Builder(CsvFormat f) {
            fieldSeparator = f.fieldSeparator;
            quoteCharacter = f.quoteCharacter;
            quoteStrategy = f.quoteStrategy;
            lineDelimiter = f.lineDelimiter;
            header = f.header;
            commentCharacter = f.commentCharacter;
            nullText = f.nullText;
            charset = f.charset;
            byteOrderMark = f.byteOrderMark;
        }

        /** Sets {@link CsvFormat#fieldSeparator()}. */
        public Builder fieldSeparator(char c) {
            fieldSeparator = c;
            return this;
        }

        /** Sets {@link CsvFormat#quoteCharacter()}. */
        public Builder quoteCharacter(char c) {
            quoteCharacter = c;
            return this;
        }

        /** Sets {@link CsvFormat#quoteStrategy()}. */
        public Builder quoteStrategy(QuoteStrategy s) {
            quoteStrategy = s;
            return this;
        }

        /** Sets {@link CsvFormat#lineDelimiter()}. */
        public Builder lineDelimiter(LineDelimiter d) {
            lineDelimiter = d;
            return this;
        }

        /** Sets {@link CsvFormat#header()}. */
        public Builder header(boolean h) {
            header = h;
            return this;
        }

        /** Sets {@link CsvFormat#commentCharacter()}. */
        public Builder commentCharacter(char c) {
            commentCharacter = c;
            return this;
        }

        /** Sets {@link CsvFormat#nullText()}. */
        public Builder nullText(String t) {
            nullText = t;
            return this;
        }

        /** Sets {@link CsvFormat#charset()}. */
        public Builder charset(Charset c) {
            charset = c;
            return this;
        }

        /** Sets {@link CsvFormat#byteOrderMark()}. */
        public Builder byteOrderMark(boolean b) {
            byteOrderMark = b;
            return this;
        }

        /** The values set so far. */
        public CsvFormat build() {
            return new CsvFormat(fieldSeparator, quoteCharacter, quoteStrategy, lineDelimiter, header, commentCharacter,
                    nullText, charset, byteOrderMark);
        }
    }
}

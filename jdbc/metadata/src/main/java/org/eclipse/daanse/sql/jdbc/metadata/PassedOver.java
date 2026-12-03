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
package org.eclipse.daanse.sql.jdbc.metadata;

import java.sql.SQLException;

import org.slf4j.Logger;

/**
 * A read a provider passes over, so that the snapshot lacks what it would have given. It is said once,
 * at WARN: the step, the schema, what the snapshot lacks, and the database's message and SQLState.
 * Where a step reads object by object, its failures are said in one line with their number, after
 * the step, and each object at DEBUG.
 */
final class PassedOver {

    private PassedOver() {
    }

    /** {@code step} in {@code schema} failed with {@code e}: the snapshot lacks {@code lacks}. */
    static void warn(Logger logger, String step, String schema, String lacks, SQLException e) {
        if (logger.isWarnEnabled()) {
            logger.warn("{}: not read in schema {}, the snapshot lacks {}: {} (SQLState {})", step, schema, lacks,
                    message(e), e.getSQLState());
        }
    }

    /** {@code step}, which reads the whole database, failed with {@code e}: the snapshot lacks {@code lacks}. */
    static void warn(Logger logger, String step, String lacks, SQLException e) {
        if (logger.isWarnEnabled()) {
            logger.warn("{}: not read, the snapshot lacks {}: {} (SQLState {})", step, lacks, message(e),
                    e.getSQLState());
        }
    }

    /**
     * {@code object} on {@code table} of {@code schema} is not in the snapshot, since {@code why};
     * {@code detail} is what the database says of it.
     */
    static void leftOut(Logger logger, String step, String schema, String table, String object, String why,
            Object detail) {
        if (logger.isWarnEnabled()) {
            logger.warn("{}: {} on {} in schema {} left out, {}: {}", step, object, table, schema, why, detail);
        }
    }

    /**
     * Whether {@code e} says a table is not there ({@code 42S02}): a table of the dictionary that an
     * older server does not have, together with what it would hold.
     */
    static boolean noSuchTable(SQLException e) {
        return "42S02".equals(e.getSQLState());
    }

    /** The failures of {@code step}, which reads {@code objects} one by one. */
    static PerObject objects(Logger logger, String step, String objects, String lacks) {
        return new PerObject(logger, step, objects, lacks);
    }

    /** The first line of the database's message: Oracle's go on with a link to their documentation. */
    private static String message(SQLException e) {
        String message = e.getMessage();
        if (message == null) {
            return "";
        }
        int end = message.indexOf('\n');
        return (end < 0 ? message : message.substring(0, end)).strip();
    }

    /** The objects of one step that could not be read. */
    static final class PerObject {

        private final Logger logger;
        private final String step;
        private final String objects;
        private final String lacks;
        private int count;
        private SQLException first;

        private PerObject(Logger logger, String step, String objects, String lacks) {
            this.logger = logger;
            this.step = step;
            this.objects = objects;
            this.lacks = lacks;
        }

        void failed(String object, SQLException e) {
            if (logger.isWarnEnabled()) {
                count++;
                if (first == null) {
                    first = e;
                }
            }
            if (logger.isDebugEnabled()) {
                logger.debug("{}: {} not read: {} (SQLState {})", step, object, message(e), e.getSQLState());
            }
        }

        /** The line of the step in {@code schema}, where an object could not be read. */
        void report(String schema) {
            if (count > 0 && logger.isWarnEnabled()) {
                logger.warn("{}: {} {} not read in schema {}, the snapshot lacks {}: {} (SQLState {})", step, count,
                        objects, schema, lacks, message(first), first.getSQLState());
            }
        }
    }
}

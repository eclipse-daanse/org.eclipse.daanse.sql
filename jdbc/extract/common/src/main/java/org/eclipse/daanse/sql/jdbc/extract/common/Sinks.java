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
package org.eclipse.daanse.sql.jdbc.extract.common;

/**
 * Opens the sink of one part of one source, on the thread that reads the part, once its columns are known. A sink
 * sees names and kinds of the columns, no JDBC type.
 */
@FunctionalInterface
public interface Sinks {

    /**
     * @param source  the name of the source
     * @param part    the number of the part within its source, from 0
     * @param columns the columns of the part
     */
    BatchSink open(String source, int part, Columns columns) throws Exception;
}

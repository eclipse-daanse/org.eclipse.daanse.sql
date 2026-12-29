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
/**
 * CSV files as the target of an extract: {@link org.eclipse.daanse.sql.jdbc.extract.into.csv.CsvTarget}, with its
 * format ({@link org.eclipse.daanse.sql.jdbc.extract.into.csv.CsvFormat}), the text of its values
 * ({@link org.eclipse.daanse.sql.jdbc.extract.into.csv.CsvValues}) and functions per column
 * ({@link org.eclipse.daanse.sql.jdbc.extract.into.csv.ColumnFormatter}).
 */
@org.osgi.annotation.bundle.Export
@org.osgi.annotation.versioning.Version("0.0.1")
package org.eclipse.daanse.sql.jdbc.extract.into.csv;

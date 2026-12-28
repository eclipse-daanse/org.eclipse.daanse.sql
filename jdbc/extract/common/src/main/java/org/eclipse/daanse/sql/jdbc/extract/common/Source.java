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
 * What an extract reads: a {@link TableRead}, which can be cut into parts, or a {@link StatementRead}, which is read
 * whole. Both are read on the same moment.
 */
public sealed interface Source permits TableRead, StatementRead {

    /** The name the rows of this source are handed on under; unique within one extract. */
    String name();
}

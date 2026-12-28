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
 * Reading tables and statements on one moment in parallel parts, planned by their size:
 * {@link org.eclipse.daanse.sql.jdbc.extract.common.ParallelExtract},
 * {@link org.eclipse.daanse.sql.jdbc.extract.common.ExtractPlanner},
 * {@link org.eclipse.daanse.sql.jdbc.extract.common.ExtractProfile}.
 */
@org.osgi.annotation.bundle.Export
@org.osgi.annotation.versioning.Version("0.0.1")
package org.eclipse.daanse.sql.jdbc.extract.common;

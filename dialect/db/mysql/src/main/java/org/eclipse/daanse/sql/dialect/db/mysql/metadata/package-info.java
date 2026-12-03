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
 * The {@link org.eclipse.daanse.sql.jdbc.api.MetadataProvider} of MySQL: what the driver leaves out
 * or reports incompletely, read from the catalog. Besides the OSGi service, the factory is listed
 * for {@link java.util.ServiceLoader}, which
 * {@link org.eclipse.daanse.sql.jdbc.api.MetadataProviders} uses outside OSGi. {@link MySqlGrants}
 * and {@link GrantLine} serve MariaDB as well.
 */
@org.osgi.annotation.bundle.Export
@org.osgi.annotation.versioning.Version("0.0.1")
package org.eclipse.daanse.sql.dialect.db.mysql.metadata;

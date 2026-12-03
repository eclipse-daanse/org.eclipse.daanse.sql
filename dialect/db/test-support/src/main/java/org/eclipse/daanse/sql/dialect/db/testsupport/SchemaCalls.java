/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.dialect.db.testsupport;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.eclipse.daanse.sql.jdbc.api.MetadataProvider;

/**
 * A metadata provider and a connection that write down every call that reads the objects of a
 * schema, with the schema it names: the bulk methods of the provider, which take a catalog and a
 * schema, and the methods of {@link DatabaseMetaData} that take a catalog and a schema pattern.
 */
public final class SchemaCalls {

    /** The methods of {@link DatabaseMetaData} that read the objects of the schemas a pattern matches. */
    private static final Set<String> JDBC_READS = Set.of("getTables", "getColumns", "getPrimaryKeys",
            "getImportedKeys", "getExportedKeys", "getIndexInfo", "getProcedures", "getProcedureColumns",
            "getFunctions", "getFunctionColumns", "getTablePrivileges", "getColumnPrivileges", "getUDTs",
            "getSuperTypes", "getSuperTables", "getAttributes", "getPseudoColumns", "getVersionColumns",
            "getBestRowIdentifier");

    /**
     * One call.
     *
     * @param method  the method, {@code provider.} or {@code jdbc.} in front
     * @param catalog the catalog it names, or {@code null}
     * @param schema  the schema or schema pattern it names, or {@code null}
     */
    public record Call(String method, String catalog, String schema) {

        /**
         * {@return whether the call names neither a catalog nor a schema, and so reads every schema
         * or the current one}
         */
        public boolean unbound() {
            return catalog == null && schema == null;
        }
    }

    private final List<Call> calls = Collections.synchronizedList(new ArrayList<>());

    /** With no call written down yet. */
    public SchemaCalls() {
    }

    /** {@return the calls so far, in their order} */
    public List<Call> calls() {
        return List.copyOf(calls);
    }

    /**
     * {@return {@code target}, writing down each bulk call}
     *
     * @param target the provider to watch
     */
    public MetadataProvider provider(MetadataProvider target) {
        return (MetadataProvider) Proxy.newProxyInstance(MetadataProvider.class.getClassLoader(),
                new Class<?>[] { MetadataProvider.class }, (proxy, method, args) -> {
                    Class<?>[] types = method.getParameterTypes();
                    if (types.length >= 3 && types[0] == Connection.class && types[1] == String.class
                            && types[2] == String.class) {
                        calls.add(new Call("provider." + method.getName(), (String) args[1], (String) args[2]));
                    }
                    return call(target, method, args);
                });
    }

    /**
     * {@return {@code target}, whose metadata writes down each call that reads the objects of
     * schemas}
     *
     * @param target the connection to watch
     */
    public Connection connection(Connection target) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] { Connection.class }, (proxy, method, args) -> {
                    Object result = call(target, method, args);
                    if ("getMetaData".equals(method.getName())) {
                        return metaData((DatabaseMetaData) result, (Connection) proxy);
                    }
                    return result;
                });
    }

    private DatabaseMetaData metaData(DatabaseMetaData target, Connection connection) {
        return (DatabaseMetaData) Proxy.newProxyInstance(DatabaseMetaData.class.getClassLoader(),
                new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> {
                    if (JDBC_READS.contains(method.getName())) {
                        calls.add(new Call("jdbc." + method.getName(), (String) args[0], (String) args[1]));
                    }
                    if ("getConnection".equals(method.getName())) {
                        return connection;
                    }
                    return call(target, method, args);
                });
    }

    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}

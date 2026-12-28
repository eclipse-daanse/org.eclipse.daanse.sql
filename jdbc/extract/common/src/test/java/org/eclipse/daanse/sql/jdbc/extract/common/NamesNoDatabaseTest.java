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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * What differs per database lives behind the generators of the dialect: the sources of this module name no database,
 * import no dialect of one and parse no SQL.
 */
class NamesNoDatabaseTest {

    private static final List<String> WORDS = List.of("postgres", "oracle", "duckdb", "mysql", "mariadb",
            "sql server", "sqlserver", "jsqlparser");

    private static final List<String> IMPORTS = List.of("import org.eclipse.daanse.sql.dialect.db.",
            "import net.sf.jsqlparser.", "import org.duckdb.", "import org.apache.arrow.");

    @Test
    void theMainSourcesNameNoDatabase() throws IOException {
        Path main = Path.of(System.getProperty("basedir", "")).resolve("src/main/java");
        assertThat(main).as("the main sources of the module").isDirectory();
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(main)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    String lower = line.toLowerCase(Locale.ROOT);
                    for (String word : WORDS) {
                        if (lower.contains(word)) {
                            found.add(file.getFileName() + ":" + (i + 1) + " names " + word);
                        }
                    }
                    for (String imported : IMPORTS) {
                        if (line.startsWith(imported)) {
                            found.add(file.getFileName() + ":" + (i + 1) + " " + line);
                        }
                    }
                }
            }
        }
        assertThat(found).as("database names, dialect classes or a SQL parser in extract.common").isEmpty();
    }
}

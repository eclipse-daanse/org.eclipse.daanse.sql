/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.daanse.sql.jdbc.extract.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The bench finds its dialect at runtime: its main sources name no class of a dialect module, only the lookup and the
 * ANSI fallback of {@code dialect.db.common}.
 */
class ImportsNoDialectTest {

    private static final Pattern DIALECT_MODULE = Pattern.compile("org\\.eclipse\\.daanse\\.sql\\.dialect\\.db\\.(\\w+)");

    @Test
    void theMainSourcesNameNoDialectImplementation() throws IOException {
        Path main = Path.of(System.getProperty("basedir", "")).resolve("src/main/java");
        assertThat(main).as("the main sources of the module").isDirectory();
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(main)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    Matcher m = DIALECT_MODULE.matcher(lines.get(i));
                    while (m.find()) {
                        if (!m.group(1).equals("common")) {
                            found.add(file.getFileName() + ":" + (i + 1) + " " + lines.get(i).strip());
                        }
                    }
                }
            }
        }
        assertThat(found).as("classes of a dialect module in the bench").isEmpty();
    }
}

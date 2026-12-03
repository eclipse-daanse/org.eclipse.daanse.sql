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
 *   SmartCity Jena, Stefan Bischof - initial
 */
package org.eclipse.daanse.sql.guard.jsqltranspiler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.eclipse.daanse.sql.deparser.jsqlparser.BasicDialectDeparser;
import org.eclipse.daanse.sql.dialect.db.h2.H2Dialect;
import org.eclipse.daanse.sql.guard.api.SqlGuard;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseCatalog;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseColumn;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseSchema;
import org.eclipse.daanse.sql.guard.api.elements.DatabaseTable;
import org.eclipse.daanse.sql.guard.api.exception.GuardException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * What the guard writes to its log of a statement: a beginning of it no longer than a bound, and of
 * a statement too long to be read nothing but its length.
 */
class TranspilerSqlGuardLogTest {

    record Column(String getName) implements DatabaseColumn {
    }

    record Table(String getName, List<DatabaseColumn> getDatabaseColumns) implements DatabaseTable {
    }

    record Schema(String getName, List<DatabaseTable> getDatabaseTables) implements DatabaseSchema {
    }

    record Catalog(String getName, List<DatabaseSchema> getDatabaseSchemas) implements DatabaseCatalog {
    }

    static final DatabaseCatalog CATALOG = new Catalog(null,
            List.of(new Schema("sch", List.of(new Table("foo", List.of(new Column("id"), new Column("name")))))));

    /** The longest line the guard may log: the bound, its marker and the words around them. */
    static final int LONGEST_LINE = TranspilerSqlGuard.LOGGED_LENGTH + 100;

    private final Logger logger = (Logger) LoggerFactory.getLogger(TranspilerSqlGuard.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level level;
    private boolean additive;

    @BeforeEach
    void listen() {
        level = logger.getLevel();
        additive = logger.isAdditive();
        logger.setLevel(Level.INFO);
        logger.setAdditive(false);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void stopListening() {
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(level);
        logger.setAdditive(additive);
    }

    private static SqlGuard guard() {
        return new TranspilerSqlGuard("", "sch", CATALOG, List.of(), new H2Dialect(), new BasicDialectDeparser());
    }

    private List<String> logged() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void aShortTextIsLoggedAsItIs() {
        assertThat(TranspilerSqlGuard.loggable("select id from foo")).isEqualTo("select id from foo");
    }

    @Test
    void aLongTextIsCutToTheBoundAndSaysHowLongItIs() {
        String text = "select id from foo where name = '" + "a".repeat(1_000_000) + "'";
        assertThat(TranspilerSqlGuard.loggable(text)).startsWith("select id from foo where name = 'aaa")
                .endsWith("a... (1000034 characters)")
                .hasSize(TranspilerSqlGuard.LOGGED_LENGTH + "... (1000034 characters)".length());
    }

    @Test
    void lineBreaksAndControlCharactersAreWrittenAsEscapes() {
        assertThat(TranspilerSqlGuard.loggable("select id\r\nfrom foo\u2028where\u0000\tname"))
                .isEqualTo("select id\\r\\nfrom foo\\u2028where\\u0000\tname");
    }

    @Test
    void aCharacterIsNotCutInHalf() {
        String before = "a".repeat(TranspilerSqlGuard.LOGGED_LENGTH - 1);
        String text = before + "\uD83D\uDE00b";
        assertThat(TranspilerSqlGuard.loggable(text)).isEqualTo(before + "... (" + text.length() + " characters)");
    }

    @Test
    void aLongStatementIsLoggedCutToTheBound() throws GuardException {
        String literal = "a".repeat(50_000);
        String written = guard().guard("select id from foo where name = '" + literal + "'");

        assertThat(written).contains(literal);
        assertThat(logged()).hasSize(2).allSatisfy(line -> assertThat(line).hasSizeLessThan(LONGEST_LINE));
        assertThat(logged().get(0)).startsWith("guard incoming: select id from foo where name = 'aaa")
                .endsWith("a... (50034 characters)");
        assertThat(logged().get(1)).startsWith("guard outgoing: SELECT ")
                .endsWith("a... (" + written.length() + " characters)");
    }

    @Test
    void aRefusalThatQuotesTheStatementIsLoggedCutToTheBound() {
        String table = "t".repeat(50_000);
        assertThatThrownBy(() -> guard().guard("select id from " + table)).isInstanceOf(GuardException.class);

        assertThat(logged()).isNotEmpty().allSatisfy(line -> assertThat(line).hasSizeLessThan(LONGEST_LINE));
    }

    @Test
    void aStatementTooLongIsRefusedWithoutItsText() {
        String sql = "select id from foo where name = '" + "a".repeat(1_000_000) + "'";
        assertThatThrownBy(() -> guard().guard(sql)).isInstanceOf(GuardException.class)
                .hasMessage("Statement is too long.");

        assertThat(logged()).containsExactly("guard incoming: 1000034 characters, refused: Statement is too long.");
    }
}

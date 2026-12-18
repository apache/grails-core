/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */

package org.grails.orm.hibernate.dialect;

import java.util.Arrays;
import java.util.Locale;

import org.hibernate.dialect.DB2Dialect;
import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.Oracle8iDialect;
import org.hibernate.dialect.Oracle9Dialect;
import org.hibernate.dialect.SQLServerDialect;
import org.hibernate.dialect.SybaseDialect;

import org.grails.datastore.mapping.config.UniqueNulls;

/**
 * How the unique index Hibernate creates for a {@code unique} constraint with a group treats a {@code null} in the key,
 * on each database, so that the validation can read {@code null}s the way the index will.
 * <ul>
 * <li>{@link #ORACLE}: Oracle indexes a row that has a {@code null} in some of the key columns and compares its
 * other columns, so {@code ('en', null)} twice is a violation, and only a key that is {@code null} in every column is
 * left out. A {@code null} is a value: {@link UniqueNulls#VALUE}. The deprecated {@code OracleDialect} and
 * {@code Oracle9Dialect} extend {@code Dialect} directly, so they are matched as well as {@code Oracle8iDialect}.</li>
 * <li>{@link #SQL_SERVER} and {@link #SYBASE}: Hibernate 5.6 has no filtered-index delegate, so these dialects get
 * the plain {@code alter table ... add constraint ... unique (...)} of {@code DefaultUniqueDelegate}, and a plain
 * unique constraint compares {@code null}s on SQL Server and, for Sybase, treats them as equal as well, so
 * {@code ('en', null)} twice is a violation: {@link UniqueNulls#VALUE}.</li>
 * <li>{@link #DB2}: the {@code DB2UniqueDelegate} of every Db2 dialect of Hibernate 5 renders the constraint over a
 * nullable key as a plain {@code create unique index}, which treats a {@code null} as any other value on Db2 for
 * Linux, UNIX and Windows, IBM i and z/OS alike: {@link UniqueNulls#VALUE}.</li>
 * <li>{@link #DEFAULT}: H2, PostgreSQL, MySQL and MariaDB treat {@code null}s as distinct, so such a row never
 * conflicts. {@link UniqueNulls#SKIP}.</li>
 * </ul>
 *
 * @since 8.1
 */
public enum UniqueNullsPerDialect {

    ORACLE(UniqueNulls.VALUE, true, Oracle8iDialect.class, Oracle9Dialect.class),

    SQL_SERVER(UniqueNulls.VALUE, false, SQLServerDialect.class),

    SYBASE(UniqueNulls.VALUE, false, SybaseDialect.class),
    // every Db2 dialect of Hibernate 5 creates a plain unique index, which compares null values
    DB2(UniqueNulls.VALUE, false, DB2Dialect.class),

    DEFAULT(UniqueNulls.SKIP, false, Dialect.class);

    private final UniqueNulls uniqueNulls;
    private final boolean entirelyNullKeyExempt;
    private final Class<? extends Dialect>[] dialectClasses;

    @SafeVarargs
    UniqueNullsPerDialect(UniqueNulls uniqueNulls, boolean entirelyNullKeyExempt, Class<? extends Dialect>... dialectClasses) {
        this.uniqueNulls = uniqueNulls;
        this.entirelyNullKeyExempt = entirelyNullKeyExempt;
        this.dialectClasses = dialectClasses;
    }

    /** The reading that fits the dialect, {@link #DEFAULT} unless the dialect is listed. */
    public static UniqueNullsPerDialect forDialect(Dialect dialect) {
        return forDialect(dialect, null, null);
    }

    /**
     * The reading that fits the dialect and optional JDBC URL, resolving compatibility modes (such as H2
     * in {@code MODE=Oracle} or {@code MODE=MSSQLServer}) when applicable.
     */
    public static UniqueNullsPerDialect forDialect(Dialect dialect, String jdbcUrl) {
        return forDialect(dialect, jdbcUrl, null);
    }

    /**
     * The reading that fits the dialect, optional JDBC URL, and optional runtime H2 mode. H2 in {@code MODE=Oracle}
     * reads as Oracle, and in {@code MODE=MSSQLServer} or {@code MODE=Derby} compares every key, an entirely
     * {@code null} one included; every other mode of H2 keeps {@code null}s distinct. The runtime mode, when given,
     * wins over the {@code MODE} setting of the URL.
     */
    public static UniqueNullsPerDialect forDialect(Dialect dialect, String jdbcUrl, String h2Mode) {
        if (dialect != null && isH2(dialect)) {
            String mode = h2ModeName((h2Mode != null && !h2Mode.trim().isEmpty()) ? h2Mode : jdbcUrl);
            if (mode != null) {
                switch (mode) {
                    case "ORACLE":
                        return ORACLE;
                    case "MSSQLSERVER":
                    case "DERBY":
                        return SQL_SERVER;
                    default:
                        break;
                }
            }
        }
        return Arrays.stream(values())
                .filter(entry -> entry != DEFAULT && Arrays.stream(entry.dialectClasses).anyMatch(clazz -> clazz.isInstance(dialect)))
                .findFirst()
                .orElse(DEFAULT);
    }

    /**
     * The name of the H2 compatibility mode, in upper case, from a JDBC URL or from the name of a mode, or
     * {@code null} when a URL has no {@code MODE} setting.
     */
    private static String h2ModeName(String jdbcUrlOrMode) {
        if (jdbcUrlOrMode == null) {
            return null;
        }
        String mode = jdbcUrlOrMode.regionMatches(true, 0, "jdbc:", 0, 5) ? modeSetting(jdbcUrlOrMode) : jdbcUrlOrMode;
        return mode == null ? null : mode.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * The value of the {@code MODE} setting of an H2 URL, or {@code null} when it has none. H2 ends the name of the
     * database at the first semicolon, whatever precedes it, and splits the rest into settings on semicolons, where a
     * backslash escapes the character after it: in {@code INIT=SELECT 1\;MODE=Oracle} the semicolon belongs to the
     * value of {@code INIT}, so that {@code MODE} is not a setting of the URL, while in
     * {@code INIT=SELECT 1\\;MODE=Oracle} the backslash is the escaped character and the semicolon ends the
     * setting. The name of a setting is not trimmed, as H2 does not trim it.
     */
    private static String modeSetting(String url) {
        int start = url.indexOf(';');
        if (start < 0) {
            return null;
        }
        StringBuilder setting = new StringBuilder();
        for (int i = start + 1; i <= url.length(); i++) {
            char c = i < url.length() ? url.charAt(i) : ';';
            if (c == '\\' && i + 1 < url.length()) {
                setting.append(url.charAt(i + 1));
                i++;
            } else if (c == ';') {
                int equals = setting.indexOf("=");
                if (equals > 0 && "MODE".equalsIgnoreCase(setting.substring(0, equals))) {
                    return setting.substring(equals + 1);
                }
                setting.setLength(0);
            } else {
                setting.append(c);
            }
        }
        return null;
    }

    private static boolean isH2(Dialect dialect) {
        return dialect instanceof org.hibernate.dialect.H2Dialect ||
                dialect.getClass().getSimpleName().startsWith("H2");
    }

    public UniqueNulls uniqueNulls() {
        return uniqueNulls;
    }

    public boolean isEntirelyNullKeyExempt() {
        return entirelyNullKeyExempt;
    }
}

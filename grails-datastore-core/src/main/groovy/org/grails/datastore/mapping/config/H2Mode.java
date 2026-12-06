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

package org.grails.datastore.mapping.config;

import java.util.Locale;

/**
 * H2 compatibility modes and the native {@link DatabasePlatform} each mode emulates.
 *
 * @since 8.1
 */
public enum H2Mode {

    REGULAR(DatabasePlatform.H2),
    ORACLE(DatabasePlatform.ORACLE),
    MSSQLSERVER(DatabasePlatform.SQL_SERVER),
    DERBY(DatabasePlatform.DERBY),
    MYSQL(DatabasePlatform.MYSQL),
    POSTGRESQL(DatabasePlatform.POSTGRESQL),
    MARIADB(DatabasePlatform.MARIADB),
    DB2(DatabasePlatform.DB2_LUW),
    SYBASE(DatabasePlatform.SYBASE);

    private final DatabasePlatform targetPlatform;

    H2Mode(DatabasePlatform targetPlatform) {
        this.targetPlatform = targetPlatform;
    }

    public DatabasePlatform getTargetPlatform() {
        return targetPlatform;
    }

    /**
     * Resolves the {@link H2Mode} from a JDBC URL (e.g. {@code jdbc:h2:mem:test;MODE=Oracle}) or mode name.
     *
     * @param jdbcUrlOrMode the JDBC URL or bare mode name
     * @return the matching {@link H2Mode}, or {@link #REGULAR} if unconfigured or unrecognized
     */
    public static H2Mode of(String jdbcUrlOrMode) {
        if (jdbcUrlOrMode == null) {
            return REGULAR;
        }
        String mode = jdbcUrlOrMode;
        if (jdbcUrlOrMode.regionMatches(true, 0, "jdbc:", 0, 5)) {
            mode = modeSetting(jdbcUrlOrMode);
            if (mode == null) {
                return REGULAR;
            }
        }
        String normalized = mode.trim().toUpperCase(Locale.ROOT);
        for (H2Mode candidate : values()) {
            if (candidate.name().equals(normalized)) {
                return candidate;
            }
        }
        return REGULAR;
    }

    /**
     * The value of the {@code MODE} setting of an H2 URL, or {@code null} when it has none. H2 ends the name of the
     * database at the first semicolon, whatever precedes it, and splits the rest into settings on semicolons, where a
     * backslash escapes the character after it: in {@code INIT=SELECT 1\;MODE=Oracle} the semicolon belongs to the
     * value of {@code INIT}, so that {@code MODE} is not a setting of the URL, while in
     * {@code INIT=SELECT 1\\;MODE=Oracle} the backslash is the escaped character and the semicolon ends the setting.
     * The name of a setting is not trimmed, as H2 does not trim it.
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
}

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
package org.grails.orm.hibernate.dialect

import org.hibernate.dialect.CockroachDialect
import org.hibernate.dialect.DB2Dialect
import org.hibernate.dialect.DB2iDialect
import org.hibernate.dialect.DB2zDialect
import org.hibernate.dialect.H2Dialect
import org.hibernate.dialect.MariaDBDialect
import org.hibernate.dialect.MySQLDialect
import org.hibernate.dialect.OracleDialect
import org.hibernate.dialect.PostgreSQLDialect
import org.hibernate.dialect.SQLServerDialect
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.config.NullKeyStrategy
import org.grails.datastore.mapping.config.UniqueNulls

class UniqueNullsPerDialectSpec extends Specification {

    @Unroll
    void '#dialect.class.simpleName reads a null in a unique key as #expected with all-null exempt #allNullExempt'() {
        expect:
        UniqueNullsPerDialect.forDialect(dialect).nullKeyStrategy() == strategy(expected, allNullExempt)

        where:
        dialect                 || expected          | allNullExempt
        new H2Dialect()         || UniqueNulls.SKIP  | false
        new PostgreSQLDialect() || UniqueNulls.SKIP  | false
        new CockroachDialect()  || UniqueNulls.SKIP  | false
        new MySQLDialect()      || UniqueNulls.SKIP  | false
        new MariaDBDialect()    || UniqueNulls.SKIP  | false
        new SQLServerDialect()  || UniqueNulls.SKIP  | false
        new OracleDialect()     || UniqueNulls.VALUE | true
        new DB2Dialect()        || UniqueNulls.VALUE | true
        new DB2iDialect()       || UniqueNulls.SKIP  | false
        new DB2zDialect()       || UniqueNulls.SKIP  | false
    }

    @Unroll
    void 'H2 with #url reads nulls as #expected with all-null exempt #allNullExempt'() {
        expect:
        UniqueNullsPerDialect.forDialect(new H2Dialect(), url).nullKeyStrategy() == strategy(expected, allNullExempt)

        where:
        url                                 || expected          | allNullExempt
        'jdbc:h2:mem:db;LOCK_TIMEOUT=10000' || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;MODE=PostgreSQL'    || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;MODE=MySQL'         || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;MODE=DB2'           || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;MODE=Oracle'        || UniqueNulls.VALUE | true
        'jdbc:h2:mem:db;MODE=MSSQLServer'   || UniqueNulls.VALUE | false
        'jdbc:h2:mem:db;MODE=Derby'         || UniqueNulls.VALUE | false
        'jdbc:h2:mem:db;mode=oracle'        || UniqueNulls.VALUE | true
        'JDBC:H2:MEM:DB;MODE=ORACLE'        || UniqueNulls.VALUE | true
        'jdbc:h2:mem:db;MODE=Ora\\cle'      || UniqueNulls.VALUE | true
        'jdbc:h2:mem:db;MODE\\=Oracle'      || UniqueNulls.VALUE | true
        'jdbc:h2:mem:db\\;MODE=Oracle'      || UniqueNulls.VALUE | true
        'jdbc:h2:mem:db;MODE =Oracle'       || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;MODE=Unknown'       || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;INIT=a\\'           || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;INIT=SET MODE Oracle;MODE=MySQL'  || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;INIT=SELECT 1\\;MODE=Oracle' || UniqueNulls.SKIP  | false
        'jdbc:h2:mem:db;INIT=SELECT 1\\\\;MODE=Oracle' || UniqueNulls.VALUE | true
    }

    @Unroll
    void 'H2 with mode #mode reads nulls as #expected with all-null exempt #allNullExempt'() {
        expect:
        UniqueNullsPerDialect.forDialect(new H2Dialect(), null, mode).nullKeyStrategy() == strategy(expected, allNullExempt)

        where:
        mode          || expected          | allNullExempt
        'REGULAR'     || UniqueNulls.SKIP  | false
        'PostgreSQL'  || UniqueNulls.SKIP  | false
        'MySQL'       || UniqueNulls.SKIP  | false
        'Oracle'      || UniqueNulls.VALUE | true
        'MSSQLServer' || UniqueNulls.VALUE | false
        'Derby'       || UniqueNulls.VALUE | false
        'oracle'      || UniqueNulls.VALUE | true
        'unknown'     || UniqueNulls.SKIP  | false
    }

    void 'the runtime mode of H2 wins over the MODE of its URL'() {
        expect:
        UniqueNullsPerDialect.forDialect(new H2Dialect(), 'jdbc:h2:mem:db;MODE=Oracle', 'REGULAR').nullKeyStrategy() == NullKeyStrategy.SKIP
        UniqueNullsPerDialect.forDialect(new H2Dialect(), 'jdbc:h2:mem:db', 'Oracle').nullKeyStrategy() == NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
        UniqueNullsPerDialect.forDialect(new H2Dialect(), 'jdbc:h2:mem:db;MODE=Oracle', ' ').nullKeyStrategy() == NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
    }

    void 'the mode of a URL applies to H2 only, a mode name may be padded, and no dialect reads as the default'() {
        expect:
        UniqueNullsPerDialect.forDialect(new PostgreSQLDialect(), 'jdbc:h2:mem:db;MODE=Oracle').nullKeyStrategy() == NullKeyStrategy.SKIP
        UniqueNullsPerDialect.forDialect(new H2Dialect(), null, ' Oracle ').nullKeyStrategy() == NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
        UniqueNullsPerDialect.forDialect(null) == UniqueNullsPerDialect.DEFAULT
    }

    @Unroll
    void 'the H2 URL #url is read as #expected'() {
        expect:
        UniqueNullsPerDialect.forDialect(new H2Dialect(), url).nullKeyStrategy() == expected

        where:
        url                                               || expected
        'JDBC:h2:mem:db;mode=Derby;LOCK_TIMEOUT=1'        || NullKeyStrategy.VALUE
        'jdbc:h2:mem:db;LOCK_TIMEOUT=1;MODE=Oracle'       || NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
        'jdbc:h2:mem:MODE=Oracle'                         || NullKeyStrategy.SKIP
        'jdbc:h2:mem:db; MODE=Oracle'                     || NullKeyStrategy.SKIP
        'jdbc:h2:mem:db;INIT=SELECT 1\\;MODE=Oracle'       || NullKeyStrategy.SKIP
        'jdbc:h2:mem:db;INIT=SELECT 1\\\\;MODE=Oracle'     || NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
        'jdbc:h2:mem:db;MODE'                             || NullKeyStrategy.SKIP
    }

    private static NullKeyStrategy strategy(UniqueNulls reading, boolean allNullExempt) {
        if (reading == UniqueNulls.SKIP) {
            return NullKeyStrategy.SKIP
        }
        allNullExempt ? NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL : NullKeyStrategy.VALUE
    }
}

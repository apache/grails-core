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
package grails.gorm.tests

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.orm.hibernate.dialect.SupportedDatabase
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.testcontainers.containers.JdbcDatabaseContainer
import spock.lang.IgnoreIf

/**
 * {@link DatabaseContainers#cannotRun(String)} skips rows that require unavailable Docker or amd64 emulation.
 * Each row closes its datastore before stopping its container in {@code cleanup:}, even when an assertion fails.
 */
class RLikeSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(RlikeFoo)
    }

    @IgnoreIf({ DatabaseContainers.cannotRun(data.db) })
    void "test rlike on #db matches the pattern, and #expected of Alice, alice and bob for ^al.*"() {
        given:
        JdbcDatabaseContainer<?> container = db == 'H2' ? null : DatabaseContainers.create(db.startsWith('CockroachDB') ? 'CockroachDB' : db)
        useDatabase(container, 'rlikeDB', dialect)
        assertResolved(database)
        new RlikeFoo(name: "ABC").save(flush: true)
        new RlikeFoo(name: "ABCDEF").save(flush: true)
        new RlikeFoo(name: "ABCDEFGHI").save(flush: true)

        when:
        manager.session.clear()
        List<RlikeFoo> allFoos = RlikeFoo.findAllByNameRlike("ABCD.*")

        then: 'SQL Server has no regular expression operator Grails uses, so rlike is a like and the pattern matches nothing'
        allFoos.size() == (db == 'SQL Server' ? 0 : 2)

        when: 'a pattern is matched against names that differ in case'
        ['Alice', 'alice', 'bob'].each { new RlikeFoo(name: it).save(flush: true) }
        manager.session.clear()
        List<String> names = RlikeFoo.findAllByNameRlike('^al.*')*.name.sort()

        then: 'whether case matters follows the database: PostgreSQL matches with ~*, which is case-insensitive (Hibernate 7 renders ~, see #16882), and MySQL and MariaDB follow the collation of the column'
        names == expected

        cleanup: 'the datastore is closed first, then the container of this row is stopped, also when an assertion failed'
        try {
            manager.cleanup()
        } finally {
            try {
                container?.stop()
            } finally {
                // the next row builds its datastore from this configuration before its own feature runs, so it must not name a stopped container
                manager.grailsConfig = new ConfigObject()
            }
        }
        assert container == null || !container.isRunning(): "the container of ${db} still runs after its row"

        where:
        db                             | dialect                                       | database                     || expected
        'H2'                           | null                                          | SupportedDatabase.H2         || ['alice']
        'Postgres'                     | null                                          | SupportedDatabase.POSTGRESQL || ['Alice', 'alice']
        'MySQL'                        | null                                          | SupportedDatabase.MYSQL      || ['Alice', 'alice']
        'MariaDB'                      | null                                          | SupportedDatabase.MARIADB    || ['Alice', 'alice']
        'Oracle'                       | null                                          | SupportedDatabase.ORACLE     || ['alice']
        'DB2'                          | null                                          | SupportedDatabase.DB2        || ['alice']
        'CockroachDB'                  | null                                          | SupportedDatabase.POSTGRESQL || ['Alice', 'alice']
        'CockroachDB with its dialect' | 'org.hibernate.dialect.CockroachDB192Dialect' | SupportedDatabase.COCKROACH  || ['Alice', 'alice']
        'SQL Server'                   | null                                          | SupportedDatabase.SQL_SERVER || []
    }

    @IgnoreIf({ DatabaseContainers.cannotRun('SQL Server') })
    void "rlike on SQL Server falls back to like, so the wildcard % selects rows"() {
        given:
        JdbcDatabaseContainer<?> container = DatabaseContainers.create('SQL Server')
        useDatabase(container, 'rlikeFallbackDB', null)
        ['Alice', 'alice', 'bob'].each { new RlikeFoo(name: it).save(flush: true) }

        when: 'a pattern that a like matches is used, as the fallback is a like'
        manager.session.clear()
        List<String> names = RlikeFoo.findAllByNameRlike('al%')*.name.sort()

        then: 'the fallback selects the rows, and the default collation of the image ignores case'
        names == ['Alice', 'alice']

        cleanup: 'the datastore is closed first, then the container is stopped, also when an assertion failed'
        try {
            manager.cleanup()
        } finally {
            try {
                container?.stop()
            } finally {
                manager.grailsConfig = new ConfigObject()
            }
        }
        assert container == null || !container.isRunning(): 'the container of SQL Server still runs after its row'
    }

    /**
     * Both CockroachDB rows render the same ~* as PostgreSQL, so their result cannot show whether the dialect that was set
     * is the one in use: check which database the session factory resolved. Hibernate detects CockroachDB as PostgreSQL
     * unless its own dialect is configured.
     */
    private void assertResolved(SupportedDatabase database) {
        def dialect = ((SessionFactoryImplementor) manager.sessionFactory).jdbcServices.dialect
        assert SupportedDatabase.forDialect(dialect) == database
    }

    private void useDatabase(JdbcDatabaseContainer<?> container, String h2Name, String dialect) {
        container?.start()
        manager.destroy()
        manager.grailsConfig = new ConfigObject()
        manager.grailsConfig.dataSource.url = container?.jdbcUrl ?: "jdbc:h2:mem:${h2Name};LOCK_TIMEOUT=10000".toString()
        manager.grailsConfig.dataSource.driverClassName = container?.driverClassName ?: 'org.h2.Driver'
        manager.grailsConfig.dataSource.username = container?.username ?: 'sa'
        manager.grailsConfig.dataSource.password = container?.password ?: ''
        manager.grailsConfig.dataSource.dbCreate = 'create-drop'
        if (dialect != null) {
            manager.grailsConfig.dataSource.dialect = dialect
        }
        manager.setup(this.class)
    }
}

@Entity
class RlikeFoo {
    String name
}

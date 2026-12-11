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
import org.testcontainers.containers.JdbcDatabaseContainer
import spock.lang.IgnoreIf

/**
 * The H2 rows run everywhere; a row that starts a container is skipped when no Docker daemon answers the client that starts
 * it, and the Db2 and SQL Server rows are skipped on arm64 machines, where their amd64-only images need emulation, unless
 * {@code -Dgrails.test.amd64.emulation=true} says it works. A row starts the container
 * of its database and stops it in its own {@code cleanup:} block, after the datastore it used is closed, whether it passes or fails.
 */
class RLikeSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(RlikeFoo)
    }

    @IgnoreIf({ DatabaseContainers.cannotRun(data.db) })
    void "test rlike on #db matches the pattern, and #expected of Alice, alice and bob for ^al.*"() {
        given:
        JdbcDatabaseContainer<?> container = db == 'H2' ? null : DatabaseContainers.create(db)
        useDatabase(container, 'rlikeDB')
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
        db         || expected
        'H2'       || ['alice']
        'Postgres' || ['Alice', 'alice']
        'MySQL'    || ['Alice', 'alice']
        'MariaDB'  || ['Alice', 'alice']
        'Oracle'   || ['alice']
        'DB2'      || ['alice']
        'SQL Server' || []
    }

    @IgnoreIf({ DatabaseContainers.cannotRun('SQL Server') })
    void "rlike on SQL Server falls back to like, so the wildcard % selects rows"() {
        given:
        JdbcDatabaseContainer<?> container = DatabaseContainers.create('SQL Server')
        useDatabase(container, 'rlikeFallbackDB')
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

    private void useDatabase(JdbcDatabaseContainer<?> container, String h2Name) {
        container?.start()
        manager.destroy()
        manager.grailsConfig = new ConfigObject()
        manager.grailsConfig.dataSource.url = container?.jdbcUrl ?: "jdbc:h2:mem:${h2Name};LOCK_TIMEOUT=10000".toString()
        manager.grailsConfig.dataSource.driverClassName = container?.driverClassName ?: 'org.h2.Driver'
        manager.grailsConfig.dataSource.username = container?.username ?: 'sa'
        manager.grailsConfig.dataSource.password = container?.password ?: ''
        manager.grailsConfig.dataSource.dbCreate = 'create-drop'
        manager.setup(this.class)
    }
}

@Entity
class RlikeFoo {
    String name
}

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
import org.grails.orm.hibernate.dialect.SupportedDatabase
import org.hibernate.dialect.CockroachDialect
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.testcontainers.spock.Testcontainers
import spock.lang.IgnoreIf
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Unroll


@Testcontainers
@Requires({ isDockerAvailable() })
class RLikeHibernate7Spec extends HibernateGormDatastoreSpec {

    @Shared postgres = DatabaseContainers.POSTGRES
    @Shared mysql = DatabaseContainers.MYSQL
    @Shared mariadb = DatabaseContainers.MARIADB
    @Shared oracle = DatabaseContainers.ORACLE
    @Shared db2 = DatabaseContainers.DB2
    @Shared sqlServer = DatabaseContainers.SQL_SERVER
    @Shared cockroach = DatabaseContainers.COCKROACH

    void setupSpec() {
        manager.registerDomainClasses(RlikeFoo)
    }

    /**
     * The CockroachDB rows render ~*, and PostgreSQL's render ~, so the rows that depend on case tell them apart, but the rows that do
     * not would pass if Hibernate had picked the PostgreSQL dialect for the container: check that the bootstrapped session factory
     * selected CockroachDB.
     */
    private void assertDialectOf(String db) {
        if (db == 'CockroachDB') {
            def dialect = manager.sessionFactory.unwrap(SessionFactoryImplementor).jdbcServices.dialect
            assert dialect instanceof CockroachDialect
            assert SupportedDatabase.forDialect(dialect) == SupportedDatabase.COCKROACH
        }
    }

    @IgnoreIf({ data.db in ['DB2', 'SQL Server'] && System.getProperty('os.arch') in ['aarch64', 'arm64'] && System.getProperty('grails.test.amd64.emulation') != 'true' })
    void "test rlike works with #db"() {
        given:
        if (container != null && !container.isRunning()) {
            container.start()
        }

        // Reconfigure manager for this specific database
        manager.destroy() // Ensure a completely fresh state for each DB
        manager.grailsConfig = [
                'dataSource.url'                     : container?.jdbcUrl ?: "jdbc:h2:mem:rlikeDB;LOCK_TIMEOUT=10000",
                'dataSource.driverClassName'         : container?.driverClassName ?: "org.h2.Driver",
                'dataSource.username'                : container?.username ?: "sa",
                'dataSource.password'                : container?.password ?: "",
                'dataSource.dbCreate'                : 'create-drop',
                'hibernate.show_sql'                 : 'true',
                'hibernate.format_sql'               : 'true',
                'hibernate.highlight_sql'            : 'true',
                'hibernate.id.new_generator_mappings': 'true'
        ]
        // Note: 'hibernate.dialect' is intentionally omitted here.
        // Hibernate 7 is capable of auto-detecting the dialect from JDBC metadata,
        // which avoids deprecation warnings and hardcoded dialect strings.
        
        manager.setup(this.class)
        assertDialectOf(db)

        // Seed data
        new RlikeFoo(name: "ABC").save()
        new RlikeFoo(name: "ABCDEF").save()
        new RlikeFoo(name: "ABCDEFGHI").save(flush: true)

        when:
        manager.session.clear()
        List<RlikeFoo> allFoos = RlikeFoo.findAllByNameRlike("ABCD.*")

        then: 'SQL Server has no regular expression operator Grails uses, so rlike is a like and the pattern matches nothing'
        allFoos.size() == expected

        where:
        db           | container  || expected
        "H2"         | null       || 2
        "Postgres"   | postgres   || 2
        "MySQL"      | mysql      || 2
        "MariaDB"    | mariadb    || 2
        "Oracle"     | oracle     || 2
        "DB2"        | db2        || 2
        "SQL Server" | sqlServer  || 0
        "CockroachDB"| cockroach  || 2
    }

    @IgnoreIf({ data.db in ['DB2', 'SQL Server'] && System.getProperty('os.arch') in ['aarch64', 'arm64'] && System.getProperty('grails.test.amd64.emulation') != 'true' })
    void "test rlike on #db matches #expected of Alice, alice and bob for the pattern #pattern"() {
        given:
        if (container != null && !container.isRunning()) {
            container.start()
        }
        manager.destroy()
        manager.grailsConfig = [
                'dataSource.url'                     : container?.jdbcUrl ?: "jdbc:h2:mem:rlikeCaseDB;LOCK_TIMEOUT=10000",
                'dataSource.driverClassName'         : container?.driverClassName ?: "org.h2.Driver",
                'dataSource.username'                : container?.username ?: "sa",
                'dataSource.password'                : container?.password ?: "",
                'dataSource.dbCreate'                : 'create-drop',
                'hibernate.id.new_generator_mappings': 'true'
        ]
        manager.setup(this.class)
        assertDialectOf(db)
        ['Alice', 'alice', 'bob'].each { new RlikeFoo(name: it).save() }
        RlikeFoo.withSession { it.flush() }

        when: 'the pattern is matched'
        manager.session.clear()
        List<String> names = RlikeFoo.findAllByNameRlike(pattern)*.name.sort()

        then: 'whether case matters follows the database: PostgreSQL matches with ~, which is case-sensitive, CockroachDB with ~*, which is not, as Hibernate 5 does when it detects it as PostgreSQL, and both treat % as a literal, and MySQL and MariaDB follow the collation (Hibernate 5 renders ~*, see #16882); SQL Server falls back to a like, so a regular expression matches nothing and a like pattern selects the rows'
        names == expected

        where:
        db           | container | pattern  || expected
        "H2"         | null      | '^al.*'  || ['alice']
        "Postgres"   | postgres  | '^al.*'  || ['alice']
        "MySQL"      | mysql     | '^al.*'  || ['Alice', 'alice']
        "MariaDB"    | mariadb   | '^al.*'  || ['Alice', 'alice']
        "Oracle"     | oracle    | '^al.*'  || ['alice']
        "DB2"        | db2       | '^al.*'  || ['alice']
        "SQL Server" | sqlServer | '^al.*'  || []
        "SQL Server" | sqlServer | 'al%'    || ['Alice', 'alice']
        "CockroachDB"| cockroach | '^al.*'  || ['Alice', 'alice']
        "CockroachDB"| cockroach | 'al%'    || []
    }

    @IgnoreIf({ System.getProperty('os.arch') in ['aarch64', 'arm64'] && System.getProperty('grails.test.amd64.emulation') != 'true' })
    void "a negated rlike on SQL Server leaves out a row whose name is null, as a negated like does"() {
        given:
        if (!sqlServer.isRunning()) {
            sqlServer.start()
        }
        manager.destroy()
        manager.grailsConfig = [
                'dataSource.url'                     : sqlServer.jdbcUrl,
                'dataSource.driverClassName'         : sqlServer.driverClassName,
                'dataSource.username'                : sqlServer.username,
                'dataSource.password'                : sqlServer.password,
                'dataSource.dbCreate'                : 'create-drop',
                'hibernate.id.new_generator_mappings': 'true'
        ]
        manager.setup(this.class)
        ['Alice', 'bob'].each { new RlikeFoo(name: it).save() }
        new RlikeFoo(name: null).save(validate: false)
        RlikeFoo.withSession { it.flush() }

        when: 'rlike falls back to a like on a name that matches, one that does not, and a null'
        manager.session.clear()
        List<String> matching = RlikeFoo.createCriteria().list { rlike('name', 'al%') }*.name
        List<String> negated = RlikeFoo.createCriteria().list { not { rlike('name', 'al%') } }*.name

        then: 'the null name is neither a match nor a non-match'
        matching == ['Alice']
        negated == ['bob']
    }
}

@Entity
class RlikeFoo {
    String name
    static constraints = {
        name nullable: true
    }
    static mapping = {
        id generator: 'identity'
    }
}

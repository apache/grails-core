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
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

import java.sql.Connection
import java.sql.DriverManager

/**
 * The {@code grails.gorm.joinedHierarchyBelowAbstractRoot} setting decides whether an abstract base class that does not
 * declare its strategy follows a subclass that sets {@code tablePerHierarchy false}. Without the setting the base class
 * keeps the single table of its own mapping, and the rows an application stored that way keep loading.
 */
@Issue('https://github.com/apache/grails-core/issues/14423')
class JoinedHierarchySettingSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    private static final String OLD_ROOT_TABLE = 'create table jhs_old_root (id bigint auto_increment primary key, ' +
            'version bigint not null, class varchar(255) not null, joined_value varchar(255))'

    private HibernateDatastore datastoreWith(Object setting, Map extra = [:], Class... classes) {
        Map<String, Object> config = [(Settings.SETTING_DB_CREATE): 'create-drop'] + extra
        if (setting != null) {
            config['grails.gorm.joinedHierarchyBelowAbstractRoot'] = setting
        }
        new HibernateDatastore(config, classes)
    }

    private int count(HibernateDatastore store, String sql) {
        def session = store.sessionFactory.openSession()
        try {
            return session.createNativeQuery(sql).uniqueResult() as int
        }
        finally {
            session.close()
        }
    }

    @Unroll
    void 'with the setting #description, the base class is #layout and every row is stored and read back'() {
        given:
        datastore = datastoreWith(setting, JhsRoot, JhsJoined, JhsPlain)

        when:
        JhsRoot.withTransaction {
            new JhsJoined(joinedValue: 'j').save(failOnError: true)
            new JhsPlain(plainValue: 'p').save(failOnError: true, flush: true)
        }
        Map<String, Object> read = JhsRoot.withTransaction {
            [total: JhsRoot.count(), joined: JhsJoined.list()*.joinedValue, plain: JhsPlain.list()*.plainValue]
        }

        then:
        read == [total: 2, joined: ['j'], plain: ['p']]
        count(datastore, "select count(*) from information_schema.columns where upper(table_name) = 'JHS_ROOT' and upper(column_name) = 'CLASS'") == discriminators
        count(datastore, "select count(*) from information_schema.tables where upper(table_name) = 'JHS_JOINED'") == joinedTables

        where:
        setting | description | layout                                   | discriminators | joinedTables
        null    | 'unset'     | 'one table with a class column'          | 1              | 0
        false   | 'false'     | 'one table with a class column'          | 1              | 0
        true    | 'true'      | 'joined, with no class column'           | 0              | 1
    }

    @Unroll
    void 'with the setting #description, rows stored in the single table with a class column #outcome'() {
        given: 'the table of the old layout, with a row stored the way Grails 8.0 stored it'
        String url = "jdbc:h2:mem:joinedHierarchySetting${description};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"
        Connection keeper = DriverManager.getConnection(url)
        keeper.createStatement().execute(OLD_ROOT_TABLE)
        keeper.createStatement().execute("insert into jhs_old_root (id, version, class, joined_value) values (1, 0, 'grails.gorm.tests.JhsOldJoined', 'old')")
        datastore = datastoreWith(setting, ['dataSource.url': url, 'hibernate.dialect': 'org.hibernate.dialect.H2Dialect',
                                            (Settings.SETTING_DB_CREATE): 'none'], JhsOldRoot, JhsOldJoined)

        when:
        List<String> values = null
        try {
            values = JhsOldRoot.withTransaction { JhsOldJoined.list()*.joinedValue }
        }
        catch (Exception ignored) {
            values = null
        }

        then:
        values == expected

        cleanup:
        keeper?.close()

        where:
        setting | description | outcome                  | expected
        null    | 'unset'     | 'keep loading'           | ['old']
        false   | 'false'     | 'keep loading'           | ['old']
        true    | 'true'      | 'need the joined tables' | null
    }

    @Unroll
    void 'the setting #description logs the warning about its removal: #warns'() {
        given:
        PrintStream previousErrorStream = System.err
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        PrintStream errorStream = new PrintStream(output, true, 'UTF-8')
        System.setErr(errorStream)

        when:
        try {
            datastore = datastoreWith(setting, JhsRoot, JhsJoined, JhsPlain)
        }
        finally {
            System.setErr(previousErrorStream)
            errorStream.close()
        }

        then:
        output.toString('UTF-8').contains('grails.gorm.joinedHierarchyBelowAbstractRoot is explicitly false') == warns

        where:
        setting | description | warns
        null    | 'unset'     | false
        true    | 'true'      | false
        false   | 'false'     | true
    }

    void 'a base class that declares tablePerHierarchy true keeps its single table with the setting on'() {
        given:
        datastore = datastoreWith(true, JhsDeclaredRoot, JhsDeclaredJoined)

        expect:
        count(datastore, "select count(*) from information_schema.columns where upper(table_name) = 'JHS_DECLARED_ROOT' and upper(column_name) = 'CLASS'") == 1
    }
}

@Entity
abstract class JhsRoot {
    Long id
}

@Entity
class JhsJoined extends JhsRoot {
    String joinedValue

    static mapping = {
        tablePerHierarchy false
    }
}

@Entity
class JhsPlain extends JhsRoot {
    String plainValue
}

@Entity
abstract class JhsOldRoot {
    Long id
}

@Entity
class JhsOldJoined extends JhsOldRoot {
    String joinedValue

    static mapping = {
        tablePerHierarchy false
    }
}

@Entity
abstract class JhsDeclaredRoot {
    Long id

    static mapping = {
        tablePerHierarchy true
    }
}

@Entity
class JhsDeclaredJoined extends JhsDeclaredRoot {
    String joinedValue

    static mapping = {
        tablePerHierarchy false
    }
}

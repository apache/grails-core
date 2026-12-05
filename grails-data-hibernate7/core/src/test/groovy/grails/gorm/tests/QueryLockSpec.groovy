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

import grails.gorm.tests.entities.Club
import grails.gorm.transactions.Rollback
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.query.Query
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.hibernate.resource.jdbc.spi.StatementInspector
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The {@code lock} argument of the finders takes a write lock for true and none for false. A finder asked not to lock
 * must not end in {@code for update}, whatever the code does with a flag that is only a value of a request parameter.
 */
@Issue('https://github.com/apache/grails-core/issues/14501')
class QueryLockSpec extends Specification {

    @Shared SqlCapture sqlCapture = new SqlCapture()

    @Shared @AutoCleanup HibernateDatastore hibernateDatastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver(
                    (Settings.SETTING_DB_CREATE): 'create-drop',
                    'hibernate.session_factory.statement_inspector': sqlCapture
            ),
            Club
    )

    @Shared PlatformTransactionManager transactionManager = hibernateDatastore.transactionManager

    private List<String> selects(Closure query) {
        sqlCapture.clear()
        query.call()
        sqlCapture.statements.findAll { it.toLowerCase().startsWith('select') }
    }

    @Rollback
    @Unroll
    void 'findByName with lock: #flag #outcome'() {
        given:
        new Club(name: 'a').save(flush: true)

        when:
        List<String> sql = selects { Club.findByName('a', [lock: flag]) }

        then:
        sql.any { it.toLowerCase().contains('for update') } == flag

        where:
        flag << [true, false]
        outcome = flag ? 'takes a write lock' : 'takes no lock'
    }

    @Rollback
    @Unroll
    void 'findAllByName with max and lock: #flag #outcome'() {
        given:
        new Club(name: 'a').save(flush: true)
        new Club(name: 'a').save(flush: true)

        when:
        List<String> sql = selects { Club.findAllByName('a', [max: 1, lock: flag]) }

        then:
        sql.any { it.toLowerCase().contains('for update') } == flag

        where:
        flag << [true, false]
        outcome = flag ? 'takes a write lock' : 'takes no lock'
    }

    @Rollback
    void 'a finder that is not asked to lock takes no lock'() {
        given:
        new Club(name: 'a').save(flush: true)

        when:
        List<String> sql = selects { Club.findByName('a') }

        then:
        !sql.any { it.toLowerCase().contains('for update') }
    }

    @Rollback
    @Unroll
    void 'the calls #calls on a query #outcome'() {
        given:
        new Club(name: 'a').save(flush: true)

        when:
        List<String> sql = selects {
            Query query = hibernateDatastore.currentSession.createQuery(Club)
            calls.each { boolean flag -> query.lock(flag) }
            query.list()
        }

        then: 'the lock is the last one asked for'
        sql.any { it.toLowerCase().contains('for update') } == calls.last()

        where:
        calls << [[true], [false], [true, false], [false, true]]
        outcome = calls.last() ? 'take a write lock' : 'take no lock'
    }

    private List<Club> viaRoute(String route, Object flag) {
        Map args = [lock: flag]
        switch (route) {
            case 'findBy': return [Club.findByName('a', args)]
            case 'findAllBy': return Club.findAllByName('a', args)
            case 'paged findAllBy': return Club.findAllByName('a', args + [max: 1])
            case 'list': return Club.list(args)
            case 'findAll closure': return Club.findAll(args) { name == 'a' }
            case 'where.list': return Club.where { name == 'a' }.list(args)
            case 'where.find': return [Club.where { name == 'a' }.find(args)]
            default: throw new IllegalArgumentException(route)
        }
    }

    @Rollback
    @Unroll
    void 'lock: #flag on #route #outcome'() {
        given:
        new Club(name: 'a').save(flush: true)
        Club.withSession { it.clear() }

        when:
        List<String> sql = selects { viaRoute(route, flag) }

        then: 'only true, or the text true, ends in for update'
        sql.any { it.toLowerCase().contains('for update') } == locks

        where:
        [route, flag] << [
                ['findBy', 'findAllBy', 'paged findAllBy', 'list', 'findAll closure', 'where.list', 'where.find'],
                [true, false, null, 'true', 'false']
        ].combinations()
        locks = flag == true || flag == 'true'
        outcome = locks ? 'takes a write lock' : 'takes no lock'
    }

    static class SqlCapture implements StatementInspector {
        final List<String> statements = Collections.synchronizedList(new ArrayList<String>())

        @Override
        String inspect(String sql) {
            statements.add(sql)
            return sql
        }

        void clear() {
            statements.clear()
        }
    }
}

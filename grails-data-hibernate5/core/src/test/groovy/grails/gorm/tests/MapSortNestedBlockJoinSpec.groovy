/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import grails.orm.HibernateCriteriaBuilder
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * A map sort of a nested association on a criteria builder constructed on its own, with a block that already joins the
 * same association path: the join of the block is the one the sort uses.
 */
class MapSortNestedBlockJoinSpec extends Specification {

    @Shared List<String> statements = []

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver(
                    (Settings.SETTING_DB_CREATE): 'create-drop',
                    'hibernate.session_factory.statement_inspector': { String sql -> statements << sql; sql } as StatementInspector
            ),
            MsPublisher, MsAuthor, MsBook)

    void setup() {
        MsBook.withNewTransaction {
            MsPublisher north = new MsPublisher(name: 'north', country: 'us').save(failOnError: true)
            MsPublisher south = new MsPublisher(name: 'south', country: 'de').save(failOnError: true)
            MsAuthor ann = new MsAuthor(name: 'ann', active: true, publisher: south).save(failOnError: true)
            MsAuthor bob = new MsAuthor(name: 'bob', active: true, publisher: north).save(failOnError: true)
            new MsBook(title: 'zeta', author: bob).save(failOnError: true)
            new MsBook(title: 'beta', author: ann).save(failOnError: true, flush: true)
        }
    }

    void cleanup() {
        MsBook.withNewTransaction {
            MsBook.executeUpdate('delete from MsBook')
            MsAuthor.executeUpdate('delete from MsAuthor')
            MsPublisher.executeUpdate('delete from MsPublisher')
        }
    }

    private int joinsOf(String table, Closure query) {
        statements.clear()
        List found = MsBook.withNewTransaction { query.call() }
        assert found*.title == ['zeta', 'beta']
        String select = statements*.toLowerCase().find { it.startsWith('select') && it.contains(' order by ') }
        select.split(/\bjoin\s+${table}\b/).length - 1
    }

    void "a nested map sort through the blocks of a builder of its own joins each association once"() {
        expect:
        joinsOf('ms_author') { new HibernateCriteriaBuilder(MsBook, datastore.sessionFactory).list(sort: ['author.publisher.name': 'asc']) { author { publisher { isNotNull('name') } } } } == 1
        joinsOf('ms_publisher') { new HibernateCriteriaBuilder(MsBook, datastore.sessionFactory).list(sort: ['author.publisher.name': 'asc']) { author { publisher { isNotNull('name') } } } } == 1
    }

    void "the same sort through the criteria of the class joins each association once"() {
        expect:
        joinsOf('ms_publisher') { MsBook.createCriteria().list(sort: ['author.publisher.name': 'asc']) { author { publisher { isNotNull('name') } } } } == 1
    }

    void "the total of a paged list sorted by a nested path on a builder of its own counts the rows"() {
        when:
        List titles
        int total
        MsBook.withNewTransaction {
            def builder = new HibernateCriteriaBuilder(MsBook, datastore.sessionFactory)
            builder.conversionService = datastore.mappingContext.conversionService
            def result = builder.list(max: 10, sort: 'author.publisher.name') { }
            titles = result*.title
            total = result.totalCount
        }

        then:
        titles == ['zeta', 'beta']
        total == 2
    }
}

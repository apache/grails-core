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

import grails.gorm.PagedResultList
import grails.gorm.annotation.Entity
import grails.orm.HibernateCriteriaBuilder
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

@Issue('https://github.com/apache/grails-core/issues/17566')
class StandaloneHibernateCriteriaBuilderPaginationSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver((Settings.SETTING_DB_CREATE): 'create-drop'),
            StandalonePagedItem)

    void setupSpec() {
        StandalonePagedItem.withNewTransaction {
            (1..5).each { new StandalonePagedItem(name: "item-$it").save(failOnError: true) }
        }
    }

    void "standalone HibernateCriteriaBuilder supports max pagination without setting conversionService"() {
        when:
        def outcome = StandalonePagedItem.withTransaction {
            def result = new HibernateCriteriaBuilder(StandalonePagedItem, datastore.sessionFactory)
                    .list(max: 2, sort: 'name') { }
            [isPaged: result instanceof PagedResultList, names: result*.name, totalCount: ((PagedResultList) result).totalCount]
        }

        then:
        outcome.isPaged
        outcome.names == ['item-1', 'item-2']
        outcome.totalCount == 5
    }

    void "standalone HibernateCriteriaBuilder supports offset pagination without setting conversionService"() {
        when:
        def outcome = StandalonePagedItem.withTransaction {
            def result = new HibernateCriteriaBuilder(StandalonePagedItem, datastore.sessionFactory)
                    .list(offset: 2, sort: 'name') { }
            [isPaged: result instanceof PagedResultList, names: result*.name, totalCount: ((PagedResultList) result).totalCount]
        }

        then:
        outcome.isPaged
        outcome.names == ['item-3', 'item-4', 'item-5']
        outcome.totalCount == 5
    }

    void "standalone HibernateCriteriaBuilder supports max and offset as strings"() {
        when:
        def outcome = StandalonePagedItem.withTransaction {
            def result = new HibernateCriteriaBuilder(StandalonePagedItem, datastore.sessionFactory)
                    .list(max: '2', offset: '1', sort: 'name') { }
            [isPaged: result instanceof PagedResultList, names: result*.name, totalCount: ((PagedResultList) result).totalCount]
        }

        then:
        outcome.isPaged
        outcome.names == ['item-2', 'item-3']
        outcome.totalCount == 5
    }

    void "setting conversionService to null falls back to default conversion service"() {
        when:
        def outcome = StandalonePagedItem.withTransaction {
            def builder = new HibernateCriteriaBuilder(StandalonePagedItem, datastore.sessionFactory)
            builder.setConversionService(null)
            def result = builder.list(max: 2, offset: 1, sort: 'name') { }
            [isPaged: result instanceof PagedResultList, names: result*.name, totalCount: ((PagedResultList) result).totalCount]
        }

        then:
        outcome.isPaged
        outcome.names == ['item-2', 'item-3']
        outcome.totalCount == 5
    }
}

@Entity
class StandalonePagedItem {
    String name
}

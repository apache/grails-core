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
package org.grails.orm.hibernate

import grails.gorm.annotation.Entity
import grails.gorm.transactions.Rollback
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.cfg.Settings
import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The total of a paged criteria that groups its rows is the number of groups, and the database counts them: reading the total
 * runs one statement that returns the count, not the grouped rows, so a small page does not bound the memory the total needs.
 */
@Issue('https://github.com/apache/grails-core/issues/14431')
class GroupedTotalCountSqlSpec extends Specification {

    @Shared SqlCapture sqlCapture = new SqlCapture()

    @Shared @AutoCleanup HibernateDatastore hibernateDatastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver(
                    (Settings.SETTING_DB_CREATE): 'create-drop',
                    'hibernate.session_factory.statement_inspector': sqlCapture
            ),
            GroupedSqlItem
    )

    private void seed() {
        [['a', 'x'], ['a', 'x'], ['a', 'y'], ['b', 'x'], ['b', 'x'], ['c', null]].eachWithIndex { List row, int i ->
            new GroupedSqlItem(name: "item$i", city: row[0], region: row[1]).save(failOnError: true)
        }
        GroupedSqlItem.withSession { it.flush(); it.clear() }
    }

    @Rollback
    @Unroll
    void "the total of a criteria grouped by #grouping is counted by the database as #expected"() {
        given:
        seed()
        def page = GroupedSqlItem.createCriteria().list(max: 1) {
            projections {
                groups.each { groupProperty(it) }
            }
            order('city')
        }

        when: 'only the statements that the total runs are looked at'
        sqlCapture.clear()
        int total = page.totalCount
        List<String> selects = sqlCapture.statements.findAll { it.toLowerCase().startsWith('select') }

        then: 'one statement counts the groups, over the grouped rows, and returns a single number'
        total == expected
        selects.size() == 1
        selects.first().toLowerCase().contains('count(')
        selects.first().toLowerCase().contains('group by')
        selects.first().toLowerCase().contains('from (')

        where:
        grouping           | groups                 || expected
        'one property'     | ['city']               || 3
        'two properties'   | ['city', 'region']     || 4
    }

    @Rollback
    void "the total of a grouped criteria keeps its restrictions in the counting statement"() {
        given:
        seed()
        def page = GroupedSqlItem.createCriteria().list(max: 1) {
            ne('city', 'c')
            projections {
                groupProperty('city')
            }
            order('city')
        }

        when:
        sqlCapture.clear()
        int total = page.totalCount
        List<String> selects = sqlCapture.statements.findAll { it.toLowerCase().startsWith('select') }

        then:
        total == 2
        selects.size() == 1
        selects.first().toLowerCase().contains('count(')
        selects.first().toLowerCase().contains('where')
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

@Entity
class GroupedSqlItem {
    String name
    String city
    String region

    static constraints = {
        region nullable: true
    }
}

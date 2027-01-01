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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.transactions.Rollback
import org.grails.orm.hibernate.HibernateDatastore
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * An update or a delete that compares a text property by order with a subquery selects the instances first, as a query
 * does, where a query can run every comparison of the criteria, and runs its statement as it always did elsewhere.
 */
class OrderedSubqueryWriteSpec extends Specification {

    @AutoCleanup @Shared HibernateDatastore datastore = new HibernateDatastore(OrderedWriteNode, OrderedWritePair)

    private void seed() {
        ['A', 'M', 'Z'].each {
            new OrderedWriteNode(name: it).save()
            new OrderedWritePair(a: it, b: it, name: it).save()
        }
        datastore.sessionFactory.currentSession.flush()
    }

    private static DetachedCriteria<OrderedWriteNode> nodes() {
        new DetachedCriteria(OrderedWriteNode)
    }

    @Rollback
    void "a delete writes what list returns where a query can run every comparison"() {
        given:
        seed()
        DetachedCriteria<OrderedWriteNode> criteria = nodes().build {
            or {
                eq('name', nodes().build { eq('name', 'A') }.property('name'))
                gt('name', nodes().build { projections { min('name') } })
            }
        }

        expect:
        criteria.list()*.name.sort() == ['A', 'M', 'Z']
        criteria.deleteAll() == 3
    }

    @Rollback
    @Unroll
    void "a delete that a query cannot run keeps its statement: #shape"() {
        given:
        seed()

        expect: 'the statement compares the name with the criteria object, so no name is greater'
        nodes().build {
            or {
                eq('name', other)
                gt('name', nodes().build { projections { min('name') } })
            }
        }.deleteAll() == deleted

        where:
        shape                              | other                                                  | deleted
        'a subquery without a projection'  | nodes().build { eq('name', 'A') }                      | 0
        'a count compared with a text'     | nodes().build { projections { count() } }              | 0
    }

    @Rollback
    @Unroll
    void "a delete of instances with a composite identifier keeps its statement: #projection"() {
        given:
        seed()

        when: 'the statement compares the name with the text of the criteria object'
        int deleted = new DetachedCriteria(OrderedWritePair).build { lt('name', subquery) }.deleteAll()

        then:
        deleted == 3

        where:
        projection | subquery
        'max'      | nodes().build { projections { max('name') } }
        'count'    | nodes().build { projections { count() } }
    }
}

@Entity
class OrderedWriteNode {

    String name
}

@Entity
class OrderedWritePair implements Serializable {

    String a
    String b
    String name

    static mapping = {
        id composite: ['a', 'b']
    }
}

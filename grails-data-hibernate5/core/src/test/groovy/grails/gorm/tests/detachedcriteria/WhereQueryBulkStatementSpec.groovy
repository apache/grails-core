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
package grails.gorm.tests.detachedcriteria

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.transactions.Rollback
import jakarta.persistence.criteria.JoinType
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.criteria.FunctionCallingCriterion
import org.grails.orm.hibernate.HibernateDatastore
import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

/**
 * The bulk statements of {@code updateAll} and {@code deleteAll} are written by the datastore core for both Hibernate
 * versions, so what they do with a subquery and a function is pinned here against Hibernate 5 as well.
 */
@Issue('https://github.com/apache/grails-core/issues/16811')
class WhereQueryBulkStatementSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(BulkStatementItem, BulkStatementTaggedItem)
    @Shared PlatformTransactionManager transactionManager = datastore.getTransactionManager()

    private void seed() {
        new BulkStatementItem(name: 'a', amount: 1).save()
        new BulkStatementItem(name: 'b', amount: 2).save()
        new BulkStatementItem(name: 'c', amount: 3).save(flush: true)
    }

    private DetachedCriteria<BulkStatementItem> lowAmounts() {
        new DetachedCriteria<>(BulkStatementItem).build {
            projections { property('name') }
            le('amount', 2)
        }
    }

    private static DetachedCriteria<BulkStatementItem> criteriaOf(Query.Criterion criterion) {
        DetachedCriteria<BulkStatementItem> criteria = new DetachedCriteria<>(BulkStatementItem)
        criteria.add(criterion)
        criteria
    }

    @Rollback
    @spock.lang.Unroll
    void "#write with a function compared by #shape writes the rows that the read returns, or is refused as the read is"() {
        given:
        seed()
        DetachedCriteria<BulkStatementItem> criteria = criteriaOf(criterion)

        when:
        def read = attempt { criteria.list()*.name.sort() }
        def written = attempt {
            if (write == 'updateAll') {
                criteria.updateAll(label: 'x')
                return BulkStatementItem.findAllByLabel('x')*.name.sort()
            }
            criteria.deleteAll()
            return ['a', 'b', 'c'] - BulkStatementItem.list()*.name
        }

        then:
        written == (read instanceof List ? read : 'refused')

        where:
        [write, row] << [['updateAll', 'deleteAll'], functionShapes()].combinations()
        shape = row[0]
        criterion = row[1]
    }

    private static attempt(Closure work) {
        try {
            work()
        }
        catch (Exception e) {
            'refused'
        }
    }

    private static List functionShapes() {
        def named = new DetachedCriteria<>(BulkStatementItem).build { eq('name', 'a') }
        def fn = { Query.Criterion wrapped -> new FunctionCallingCriterion('lower', wrapped) }
        [['==', fn(new Query.Equals('name', 'a'))],
         ['== null', fn(new Query.Equals('name', null))],
         ['!=', fn(new Query.NotEquals('name', 'a'))],
         ['!= null', fn(new Query.NotEquals('name', null))],
         ['not == null', new Query.Negation().add(fn(new Query.Equals('name', null)))],
         ['== null or', new Query.Disjunction().add(fn(new Query.Equals('name', null))).add(new Query.Equals('name', 'b'))],
         ['>', fn(new Query.GreaterThan('name', 'a'))],
         ['>=', fn(new Query.GreaterThanEquals('name', 'b'))],
         ['<', fn(new Query.LessThan('name', 'b'))],
         ['<=', fn(new Query.LessThanEquals('name', 'b'))],
         ['like', fn(new Query.Like('name', 'a%'))],
         ['ilike', fn(new Query.ILike('name', 'A%'))],
         ['rlike', fn(new Query.RLike('name', '^a$'))],
         ['in', fn(new Query.In('name', ['a', 'b']))],
         ['in empty', fn(new Query.In('name', []))],
         ['in subquery', fn(new Query.In('name', new DetachedCriteria<>(BulkStatementItem).build { projections { property('name') }; le('amount', 2) }))],
         ['== subquery', fn(new Query.Equals('name', named))],
         ['length ==', new FunctionCallingCriterion('length', new Query.Equals('name', 1))],
         ['length >', new FunctionCallingCriterion('length', new Query.GreaterThan('name', 0))],
         ['year ==', new FunctionCallingCriterion('year', new Query.Equals('name', 2000))],
         ['in a subquery that compares ==', new Query.In('name', namesOf(fn(new Query.Equals('name', 'a'))))],
         ['in a subquery that compares == null', new Query.In('name', namesOf(fn(new Query.Equals('name', null))))],
         ['in a subquery that compares != null', new Query.In('name', namesOf(fn(new Query.NotEquals('name', null))))]]
    }

    private static DetachedCriteria<BulkStatementItem> namesOf(Query.Criterion criterion) {
        DetachedCriteria<BulkStatementItem> names = new DetachedCriteria<>(BulkStatementItem).build {
            projections { property('name') }
        }
        names.add(criterion)
        names
    }

    @Rollback
    void "a bulk statement compares a function with a fraction as it is"() {
        given:
        new BulkStatementItem(name: 'abc', amount: 1).save()
        new BulkStatementItem(name: 'abcd', amount: 1).save()
        new BulkStatementItem(name: 'abcde', amount: 1).save(flush: true)

        when:
        int above = criteriaOf(new FunctionCallingCriterion('length', new Query.GreaterThan('name', 3.5))).updateAll(amount: 2)
        int equal = criteriaOf(new FunctionCallingCriterion('length', new Query.Equals('name', 3.5))).updateAll(amount: 3)
        int nearWhole = criteriaOf(new FunctionCallingCriterion('length', new Query.Equals('name', 3.0000000000000000001))).updateAll(amount: 5)
        int deleted = criteriaOf(new FunctionCallingCriterion('length', new Query.LessThan('name', 3.5))).deleteAll()

        then:
        above == 2
        equal == 0
        nearWhole == 0
        deleted == 1
        BulkStatementItem.findAllByAmount(2)*.name.sort() == ['abcd', 'abcde']
        BulkStatementItem.count() == 2
    }

    @Rollback
    void "a function name that the where DSL does not support is rejected and writes nothing"() {
        given:
        seed()

        when:
        criteriaOf(new FunctionCallingCriterion('upper(name) = name OR 1=1 OR upper', new Query.Equals('name', 'x'))).updateAll(amount: 99)

        then:
        thrown(InvalidDataAccessResourceUsageException)
        BulkStatementItem.findAllByAmount(99).isEmpty()
    }

    @Rollback
    void "#write with a function around a subquery that joins is refused, and writes nothing"() {
        given:
        new BulkStatementTaggedItem(name: 'tagged').addToTags('x').save()
        new BulkStatementTaggedItem(name: 'untagged').save(flush: true)
        DetachedCriteria<BulkStatementTaggedItem> joined = new DetachedCriteria<>(BulkStatementTaggedItem).build {
            projections { property('name') }
        }.join('tags', JoinType.INNER)
        DetachedCriteria<BulkStatementTaggedItem> criteria = new DetachedCriteria<>(BulkStatementTaggedItem)
        criteria.add(new FunctionCallingCriterion('lower', new Query.In('name', joined)))

        when: 'the statement would drop the join of the subquery, and write the item without a tag as well'
        write == 'updateAll' ? criteria.updateAll(touched: true) : criteria.deleteAll()

        then:
        thrown(InvalidDataAccessResourceUsageException)
        BulkStatementTaggedItem.count() == 2
        BulkStatementTaggedItem.findAllByTouched(true).isEmpty()

        where:
        write << ['updateAll', 'deleteAll']
    }
}

@Entity
class BulkStatementTaggedItem {

    String name
    Boolean touched = false

    static hasMany = [tags: String]
}

@Entity
class BulkStatementItem {

    String name
    String label
    Integer amount

    static constraints = {
        label nullable: true
        amount nullable: true
    }
}

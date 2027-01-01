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

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(BulkStatementItem, BulkStatementTaggedItem,
            BulkStatementPlace, BulkStatementRoute)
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
    void "#write with a function compared by #shape writes #expected"() {
        given:
        seed()

        and:
        def listed = expected == 'refused' ? null : criteriaOf(criterion()).list()*.name.sort()

        expect:
        writtenBy(write, criterion) == expected
        expected == 'refused' || expected == listed

        where:
        [write, row] << [['updateAll', 'deleteAll'], functionShapes()].combinations()
        shape = row[0]
        criterion = row[1]
        expected = row[2]
    }

    @Rollback
    @spock.lang.Unroll
    void "#write with a function in a subquery (#shape) writes #expected"() {
        given:
        seed()

        expect:
        writtenBy(write, criterion) == expected

        where:
        [write, row] << [['updateAll', 'deleteAll'], subqueryShapes()].combinations()
        shape = row[0]
        criterion = row[1]
        expected = row[2]
    }

    @Rollback
    @spock.lang.Unroll
    void "#write with a function in #shape writes #expected"() {
        given:
        def first = new BulkStatementPlace(name: 'first', address: new BulkStatementAddress(city: 'a'),
                item: new BulkStatementItem(name: 'a', amount: 1).save()).save()
        def second = new BulkStatementPlace(name: 'second', address: new BulkStatementAddress(city: 'b'),
                item: new BulkStatementItem(name: 'b', amount: 2).save()).save()
        new BulkStatementRoute(name: 'one', place: first).save()
        new BulkStatementRoute(name: 'two', place: second).save(flush: true)

        when:
        def written = attempt {
            def criteria = criterion()
            write == 'updateAll' ? criteria.updateAll(name: 'x') : criteria.deleteAll()
        }

        then:
        written == expected
        BulkStatementPlace.list()*.name.sort() == ['first', 'second']
        BulkStatementRoute.list()*.name.sort() == ['one', 'two']

        where:
        [write, row] << [['updateAll', 'deleteAll'], blockShapes()].combinations()
        shape = row[0]
        criterion = row[1]
        expected = row[2]
    }

    private Object writtenBy(String write, Closure<Query.Criterion> criterion) {
        attempt {
            DetachedCriteria<BulkStatementItem> criteria = criteriaOf(criterion())
            if (write == 'updateAll') {
                criteria.updateAll(label: 'x')
                return BulkStatementItem.findAllByLabel('x')*.name.sort()
            }
            criteria.deleteAll()
            return ['a', 'b', 'c'] - BulkStatementItem.list()*.name
        }
    }

    private static attempt(Closure work) {
        try {
            work()
        }
        catch (org.springframework.dao.DataAccessException | org.hibernate.HibernateException | IllegalArgumentException | ClassCastException e) {
            'refused'
        }
    }

    private static Query.Criterion fn(Query.Criterion wrapped) {
        new FunctionCallingCriterion('lower', wrapped)
    }

    private static Query.Criterion upperA() {
        new FunctionCallingCriterion('upper', new Query.Equals('name', 'A'))
    }

    private static DetachedCriteria<BulkStatementItem> namesOf(Query.Criterion... criteria) {
        DetachedCriteria<BulkStatementItem> names = new DetachedCriteria<>(BulkStatementItem).build {
            projections { property('name') }
        }
        criteria.each { names.add(it) }
        names
    }

    private static DetachedCriteria<BulkStatementItem> deferredNamesOf(Query.Criterion criterion) {
        new DetachedCriteria<>(BulkStatementItem).buildLazy {
            projections { property('name') }
            add(criterion)
        }
    }

    private static List functionShapes() {
        [
                ['==', { fn(new Query.Equals('name', 'a')) }, ['a']],
                ['== null', { fn(new Query.Equals('name', null)) }, []],
                ['!=', { fn(new Query.NotEquals('name', 'a')) }, ['b', 'c']],
                ['!= null', { fn(new Query.NotEquals('name', null)) }, []],
                ['not == null', { new Query.Negation().add(fn(new Query.Equals('name', null))) }, []],
                ['== null or', { new Query.Disjunction().add(fn(new Query.Equals('name', null))).add(new Query.Equals('name', 'b')) }, ['b']],
                ['>', { fn(new Query.GreaterThan('name', 'a')) }, ['b', 'c']],
                ['>=', { fn(new Query.GreaterThanEquals('name', 'b')) }, ['b', 'c']],
                ['<', { fn(new Query.LessThan('name', 'b')) }, ['a']],
                ['<=', { fn(new Query.LessThanEquals('name', 'b')) }, ['a', 'b']],
                ['like', { fn(new Query.Like('name', 'a%')) }, ['a']],
                ['ilike', { fn(new Query.ILike('name', 'A%')) }, 'refused'],
                ['rlike', { fn(new Query.RLike('name', '^a$')) }, 'refused'],
                ['in', { fn(new Query.In('name', ['a', 'b'])) }, 'refused'],
                ['in empty', { fn(new Query.In('name', [])) }, 'refused'],
                ['in subquery', { fn(new Query.In('name', namesOf(new Query.LessThanEquals('amount', 2)))) }, 'refused'],
                ['== subquery', { fn(new Query.Equals('name', namesOf(new Query.Equals('name', 'a')))) }, 'refused'],
                ['length ==', { new FunctionCallingCriterion('length', new Query.Equals('name', 1)) }, ['a', 'b', 'c']],
                ['length >', { new FunctionCallingCriterion('length', new Query.GreaterThan('name', 0)) }, ['a', 'b', 'c']],
                ['year ==', { new FunctionCallingCriterion('year', new Query.Equals('name', 2000)) }, 'refused']
        ]
    }

    private static List subqueryShapes() {
        [
                ['in, direct', { new Query.In('name', namesOf(upperA())) }, 'refused'],
                ['in a deferred subquery', { new Query.In('name', deferredNamesOf(upperA())) }, 'refused'],
                ['in, then in a deferred subquery', { new Query.In('name', namesOf(new Query.In('name', deferredNamesOf(upperA())))) }, 'refused'],
                ['not in, direct', { new Query.NotIn('name', namesOf(upperA())) }, 'refused'],
                ['exists, direct', { new Query.Exists(namesOf(upperA())) }, 'refused'],
                ['not exists, direct', { new Query.NotExists(namesOf(upperA())) }, 'refused'],
                ['== a subquery, direct', { new Query.Equals('name', namesOf(upperA())) }, 'refused'],
                ['!= a subquery, direct', { new Query.NotEquals('name', namesOf(upperA())) }, 'refused'],
                ['> a subquery, direct', { new Query.GreaterThan('name', namesOf(upperA())) }, 'refused'],
                ['>= all, direct', { new Query.GreaterThanEqualsAll('name', namesOf(upperA())) }, 'refused'],
                ['> all, direct', { new Query.GreaterThanAll('name', namesOf(upperA())) }, 'refused'],
                ['<= some, direct', { new Query.LessThanEqualsSome('name', namesOf(upperA())) }, 'refused'],
                ['< some, direct', { new Query.LessThanSome('name', namesOf(upperA())) }, 'refused'],
                ['in a where query', { new Query.In('name', BulkStatementItem.where { upper(name) == 'A' }.property('name')) }, 'refused'],
                ['in, beside a plain criterion', { new Query.In('name', namesOf(new Query.Equals('amount', 1), upperA())) }, 'refused'],
                ['in under or', { new Query.Disjunction().add(new Query.In('name', namesOf(upperA()))).add(new Query.Equals('name', 'b')) }, 'refused'],
                ['in under not', { new Query.Negation().add(new Query.In('name', namesOf(upperA()))) }, 'refused'],
                ['in, then in', { new Query.In('name', namesOf(new Query.In('name', namesOf(upperA())))) }, 'refused'],
                ['exists, then in', { new Query.Exists(namesOf(new Query.In('name', namesOf(upperA())))) }, 'refused'],
                ['in, and under in', { new Query.In('name', namesOf(new Query.Conjunction().add(new Query.In('name', namesOf(upperA()))))) }, 'refused'],
                ['in, under and', { new Query.In('name', namesOf(new Query.Conjunction().add(upperA()))) }, 'refused'],
                ['in, under or', { new Query.In('name', namesOf(new Query.Disjunction().add(upperA()).add(new Query.Equals('name', 'b')))) }, 'refused'],
                ['in, under not', { new Query.In('name', namesOf(new Query.Negation().add(upperA()))) }, 'refused'],
                ['in, then under and', { new Query.In('name', namesOf(new Query.In('name', namesOf(new Query.Conjunction().add(upperA()))))) }, 'refused'],
                ['in beside a function, direct', { new Query.Conjunction().add(fn(new Query.Equals('name', 'a'))).add(new Query.In('name', namesOf(upperA()))) }, 'refused']
        ]
    }

    private static List blockShapes() {
        [
                ['an embedded block', { BulkStatementPlace.where { address { upper(city) == 'A' } } }, 'refused'],
                ['an embedded block under or', { BulkStatementPlace.where { name == 'none' || address { upper(city) == 'A' } } }, 'refused'],
                ['an embedded block in a subquery', { BulkStatementPlace.where { name in BulkStatementPlace.where { address { upper(city) == 'A' } }.property('name') } }, 'refused'],
                ['an association block in a subquery', { BulkStatementPlace.where { name in BulkStatementPlace.where { item { upper(name) == 'A' } }.property('name') } }, 'refused'],
                ['an association block', { BulkStatementPlace.where { item { upper(name) == 'A' } } }, 'refused'],
                ['an embedded block in an association block', { BulkStatementRoute.where { place { address { upper(city) == 'A' } } } }, 'refused'],
                ['an association block in an association block', { BulkStatementRoute.where { place { item { upper(name) == 'A' } } } }, 'refused']
        ]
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

@Entity
class BulkStatementRoute {

    String name
    BulkStatementPlace place
}

@Entity
class BulkStatementPlace {

    String name
    BulkStatementAddress address
    BulkStatementItem item

    static embedded = ['address']
}

class BulkStatementAddress {

    String city
}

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
package org.grails.orm.hibernate.services

import groovy.transform.CompileStatic

import org.codehaus.groovy.control.CompilationFailedException
import org.hibernate.exception.SQLGrammarException

import org.springframework.core.convert.ConverterNotFoundException
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import grails.gorm.services.Where
import grails.gorm.transactions.Transactional

import org.grails.datastore.mapping.query.Restrictions
import org.grails.orm.hibernate.HibernateDatastore

/**
 * An aggregate on the right of a comparison in the {@code @Where} of a data service is run as a subquery over the
 * entity of the service, as it is in a {@code where} query: the comparisons with the average, the maximum and the
 * minimum give the same rows as the query written with {@code where}.
 */
class WhereServiceAggregateSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(WsaReading, WsaBase, WsaSub, WsaTagged, WsaTag)

    @Shared WsaReadingService service

    void setupSpec() {
        service = datastore.getService(WsaReadingService)
    }

    void setup() {
        WsaReading.withNewTransaction {
            WsaReading.executeUpdate('delete from WsaReading')
            [1, 2, 3, 4, 10].each { new WsaReading(qty: it).save(failOnError: true, flush: true) }
        }
    }

    void "a data service @Where compares with the average of the entity like the same where query"() {
        expect: 'the quantities are 1, 2, 3, 4 and 10, so the average is 4'
        found(service.aboveAverage()) == [10]
        found(listOf(aboveAverageQuery())) == [10]
    }

    void "a data service @Where compares with the average of the entity or equal to it like the same where query"() {
        expect:
        found(service.atLeastAverage()) == [4, 10]
        found(listOf(atLeastAverageQuery())) == [4, 10]
    }

    void "a data service @Where compares with the average of the entities that a nested criterion keeps, like the same where query"() {
        expect: 'the average of 1, 2, 3 and 4 is 2.5'
        found(service.aboveAverageBelowTen()) == [3, 4, 10]
        found(listOf(aboveAverageBelowTenQuery())) == [3, 4, 10]
    }

    void "a data service @Where compares with the average of the entities that a nested criterion with a disjunction keeps, like the same where query"() {
        expect: 'the entities 1, 2 and 4 have the average 2.33'
        found(service.aboveAverageOfEitherOrEqual()) == [3, 4, 10]
        found(listOf(aboveAverageOfEitherOrEqualQuery())) == [3, 4, 10]
    }

    void "a data service @Where compares with the average of the entities that a nested criterion keeps with a parameter of the method"() {
        expect: 'below 3 the entities are 1 and 2 with the average 1.5, below 10 they are 1, 2, 3 and 4 with the average 2.5'
        found(service.aboveAverageBelow(3)) == [2, 3, 4, 10]
        found(service.aboveAverageBelow(10)) == [3, 4, 10]
        found(listOf(aboveAverageBelowQuery(3))) == [2, 3, 4, 10]
    }

    void "a data service @Where compares with the average of the entities that a nested criterion with a negation keeps, like the same where query"() {
        expect: 'the entities other than 10 have the average 2.5'
        found(service.aboveAverageOfAllButTen()) == [3, 4, 10]
        found(listOf(aboveAverageOfAllButTenQuery())) == [3, 4, 10]
    }

    void "a where query keeps a call on this inside the nested criterion on the class that wrote it"() {
        expect: 'this.below() is 10, so the average of 1, 2, 3 and 4 is 2.5'
        found(listOf(aboveAverageBelowThisQuery())) == [3, 4, 10]
    }

    void "a data service @Where keeps a criteria call that the application wrote in the nested block on that block, like the same where query"() {
        expect: 'the average of 1, 2, 3 and 4 is 2.5, and of 1, 2 and 4 is 2.33'
        found(service.aboveAverageOfCriteriaCall()) == [3, 4, 10]
        found(service.aboveAverageOfCriteriaDisjunction()) == [3, 4, 10]
        found(service.aboveAverageOfCriteriaInLoop()) == [3, 4, 10]
        and: 'the block keeps the rows 2, 3 and 4 (average 3), 2, 3 and 4 (average 3), 1 and 2 (average 1.5), 1, 2, 3 and 4 (average 2.5) and 1, 2, 3 and 4 (average 2.5)'
        found(service.aboveAverageOfCriteriaConjunction()) == [4, 10]
        found(service.aboveAverageOfCriteriaBetween()) == [4, 10]
        found(service.aboveAverageOfCriteriaInList()) == [2, 3, 4, 10]
        found(service.aboveAverageOfCriteriaNotEqual()) == [3, 4, 10]
        found(service.aboveAverageOfCriteriaNegation()) == [3, 4, 10]
    }

    void "a data service @Where compares with the maximum of the entity like the same where query"() {
        expect:
        found(service.theMaximum()) == [10]
        found(listOf(maximumQuery())) == [10]
    }

    void "a data service @Where compares with the sum of the entity like the same where query"() {
        expect: 'the sum is 20, above every quantity'
        found(service.belowTheSum()) == [1, 2, 3, 4, 10]
        found(listOf(belowTheSumQuery())) == [1, 2, 3, 4, 10]
    }

    void "a data service @Where compares with the count of the entity like the same where query"() {
        expect: 'five distinct quantities'
        found(service.atMostTheCount()) == [1, 2, 3, 4]
        found(listOf(countQuery())) == [1, 2, 3, 4]
    }

    void "a data service @Where compares with the minimum of the entity like the same where query"() {
        expect:
        found(service.theMinimum()) == [1]
        found(listOf(minimumQuery())) == [1]
    }

    void "an aggregate in a where query of a method that names the base class is of the criteria passed to it: #function"() {
        given: 'subclass quantities 1, 2 and 4, and base class quantities -50, 0 and 10'
        WsaBase.withNewTransaction {
            WsaBase.executeUpdate('delete from WsaBase')
            [-50, 0, 10].each { new WsaBase(qty: it).save(failOnError: true, flush: true) }
            [1, 2, 4].each { new WsaSub(qty: it).save(failOnError: true, flush: true) }
        }

        expect: 'the aggregate is of the three subclass rows, not of the six rows of the base class'
        WsaBase.withNewTransaction { query(new DetachedCriteria<WsaBase>(WsaSub)).list() }*.qty.sort() == expected

        where:
        function | query                                    || expected
        'avg'    | WhereServiceAggregateSpec.&aboveAverageOf || [4]
        'max'    | WhereServiceAggregateSpec.&maximumOf      || [4]
        'min'    | WhereServiceAggregateSpec.&minimumOf      || [1]
        'sum'    | WhereServiceAggregateSpec.&belowTheSumOf  || [1, 2, 4]
        'count'  | WhereServiceAggregateSpec.&atMostCountOf  || [1, 2]
    }

    void "an aggregate in a where query of a transactional method runs when the method has a #variable named delegate"() {
        expect: 'the variable of the method does not take the place of anything the query is compiled to'
        found(query(new WsaReadingFinder())) == [10]

        where:
        variable         | query
        'parameter'      | { WsaReadingFinder finder -> finder.aboveAverageWithParameter('x') }
        'local variable' | { WsaReadingFinder finder -> finder.aboveAverageWithLocalVariable() }
    }

    void "an aggregate over an of block in a where query of a transactional method runs when the method has a #variable named delegate"() {
        expect: 'the quantities are 1, 2, 3, 4 and 10, so the average of those below 10 is 2.5'
        found(query(new WsaReadingFinder())) == [3, 4, 10]

        where:
        variable                         | query
        'parameter'                      | { WsaReadingFinder finder -> finder.aboveAverageOfBelowTenWithParameter('x') }
        'local variable'                 | { WsaReadingFinder finder -> finder.aboveAverageOfBelowTenWithLocalVariable() }
        'parameter that the block reads' | { WsaReadingFinder finder -> finder.aboveAverageOfBelowDelegate(10) }
        'parameter, with an or block'    | { WsaReadingFinder finder -> finder.aboveAverageOfEitherWithParameter('x') }
        'parameter, with a not block'    | { WsaReadingFinder finder -> finder.aboveAverageOfAllButTenWithParameter('x') }
    }

    void "an aggregate over an of block in a data service @Where runs when the method has a #variable named delegate"() {
        expect:
        found(call(service)) == [3, 4, 10]

        where:
        variable         | call
        'parameter'      | { WsaReadingService s -> s.aboveAverageOfBelowTenWithDelegateParameter('x') }
        'local variable' | { WsaReadingService s -> s.aboveAverageOfBelowTenWithDelegateLocal() }
    }

    void "an aggregate in a data service @Where runs when a parameter of the service method is named like the generated one"() {
        expect: 'the quantities are 1, 2, 3, 4 and 10, so the average is 4 and the parameter is the other bound'
        found(service.aboveAverageAndParameter(9)) == [10]
        found(service.aboveAverageAndParameter(10)) == []
    }

    void "an aggregate in a data service @Where runs when the body declares a local named #local"() {
        expect: 'the quantities are 1, 2, 3, 4 and 10, so the average is 4 and the local 9 is the other bound'
        found(call(service)) == [10]

        where:
        local        | call
        '$subquery'  | { WsaReadingService s -> s.aboveAverageAndBodyLocal() }
        'threshold'  | { WsaReadingService s -> s.aboveAverageAndThreshold() }
    }

    void "a criterion added with add to the criteria of an of block is applied inside the aggregate: #name"() {
        expect: 'the average of 1, 2, 3 and 4 is 2.5, so the quantities below it are 1 and 2; the average of all five would be 4'
        found(query(service)) == [1, 2]

        where:
        name                         | query
        'a data service @Where'      | { WsaReadingService s -> s.belowAverageOfCriterionAdded() }
        'a where query'              | { WsaReadingService s -> new WsaReadingFinder().belowAverageOfCriterionAdded() }
    }

    void "a data service delete method that compares with an aggregate is refused, as deleteAll of the where query is, and writes nothing"() {
        when: 'a bulk delete does not take a subquery as the value of a comparison on Hibernate 5'
        WsaReading.withNewTransaction { service.deleteBelowAverageOfCriterionAdded() }

        then:
        thrown(ConverterNotFoundException)
        WsaReading.withNewTransaction { WsaReading.list()*.qty.sort() } == [1, 2, 3, 4, 10]
    }

    void "a criteria call in a closure that an of block passes to another method stays on the criteria"() {
        expect: 'the average of 1, 2, 3 and 4 is 2.5'
        found(new WsaDynamicFinder().aboveAverageOfCriteriaCallInHelperClosure()) == [3, 4, 10]
    }

    void "a data service @Where refuses to compile a criteria call in a closure that an of block passes to another method: #call"() {
        when: 'compiled statically, the call cannot name the criteria of the block, and would otherwise filter the outer query'
        new GroovyClassLoader(getClass().classLoader).parseClass("""
            import grails.gorm.services.*

            @Service(org.grails.orm.hibernate.services.WsaReading)
            interface Refused {
                @Where({ qty > avg(qty).of { $call } })
                List<org.grails.orm.hibernate.services.WsaReading> run()
            }
        """)

        then:
        CompilationFailedException e = thrown()
        e.message.contains('Cannot find matching method')
        e.message.contains('#lt(java.lang.String, java.lang.Integer)')

        where:
        call << ["[10].each { lt('qty', it) }", "10.with { n -> lt('qty', n) }", "10.with { lt('qty', it) }"]
    }

    void "a data service @Where applies a criteria call in a helper closure that names the parameter of the of block"() {
        expect:
        found(service.aboveAverageOfNamedCriteriaInHelperClosure()) == [3, 4, 10]
    }

    void "a data service @Where keeps createAlias of an of block on the criteria of the subquery, like the same where query"() {
        given: 'the tagged rows 1, 2 and 3 have the average 2'
        WsaTagged.withNewTransaction {
            WsaTagged.list()*.delete(flush: true)
            WsaTag.list()*.delete(flush: true)
            WsaTag tag = new WsaTag(name: 'keep').save(failOnError: true)
            [1, 2, 3, 4, 10].each { new WsaTagged(qty: it, tag: it < 4 ? tag : null).save(failOnError: true, flush: true) }
        }
        WsaTaggedService tagged = datastore.getService(WsaTaggedService)

        expect:
        WsaTagged.withNewTransaction { tagged.aboveAverageOfTagged()*.qty.sort() } == [3, 4, 10]
        WsaTagged.withNewTransaction {
            WsaTagged.where { qty > avg(qty).of { createAlias('tag', 't'); eq('t.name', 'keep') } }.list()*.qty.sort()
        } == [3, 4, 10]
    }

    void "a data service @Where applies the criteria of another criteria built inside an of block to that criteria"() {
        expect: 'the inner query selects 1 and 2, whose average is 1.5'
        found(service.aboveAverageOfNestedQuery()) == [2, 3, 4, 10]
    }

    void "a data service @Where refuses to compile a where query written inside an of block, whose criteria calls would otherwise filter the outer query"() {
        when:
        new GroovyClassLoader(getClass().classLoader).parseClass("""
            import grails.gorm.services.*

            @Service(org.grails.orm.hibernate.services.WsaReading)
            interface RefusedNested {
                @Where({ qty > avg(qty).of { inList('qty', org.grails.orm.hibernate.services.WsaReading.where { lt('qty', 3) }.property('qty')) } })
                List<org.grails.orm.hibernate.services.WsaReading> run()
            }
        """)

        then:
        CompilationFailedException e = thrown()
        e.message.contains('#lt(java.lang.String, int)')
    }

    void "a data service @Where sends projections of an of block to the subquery, which fails as the same where query does"() {
        when:
        found(service.aboveAverageOfProjections())

        then: 'sent to the outer query it would have returned the count in place of entities'
        thrown(SQLGrammarException)
    }

    void "a data service @Where applies a criterion that the of block adds to the criteria list to the subquery: #name"() {
        expect: 'the average of 1, 2, 3 and 4 is 2.5, and on the outer query the criterion would leave no row'
        found(query(service)) == [3, 4, 10]

        where:
        name               | query
        'getCriteria()'    | { WsaReadingService s -> s.aboveAverageOfAddedToTheList() }
        'criteria'         | { WsaReadingService s -> s.aboveAverageOfAddedToTheProperty() }
    }

    void "a data service @Where refuses to compile the #list of an of block taken as a value, which would be that of the outer query"() {
        when:
        new GroovyClassLoader(getClass().classLoader).parseClass("""
            import grails.gorm.services.*

            @Service(org.grails.orm.hibernate.services.WsaReading)
            interface RefusedList {
                @Where({ qty > avg(qty).of { def all = $list; all.clear() } })
                List<org.grails.orm.hibernate.services.WsaReading> run()
            }
        """)

        then:
        CompilationFailedException e = thrown()
        e.message.contains("The $list of an of block cannot be used as a value")

        where:
        list << ['criteria', 'projectionList']
    }

    void "a data service @Where with of reads its own parameter named #name"() {
        expect: 'the four elements of the list keep 1 to 4 in the average, which is 2.5; the two criteria of the block would keep 1 and 2'
        found(query(service)) == expected

        where:
        name                                 | expected  | query
        'criteria, as a receiver'            | [3, 4, 10] | { WsaReadingService s -> s.aboveAverageUpToSizeOf([4, 4, 4, 4]) }
        'projectionList, as a value'         | [3]       | { WsaReadingService s -> s.aboveAverageBelowNumber(4) }
    }

    void "an aggregate over an of block that declares a parameter keeps the parameter: #name"() {
        expect: 'the quantities are 1, 2, 3, 4 and 10, so the average of those below 10 is 2.5'
        found(query(new WsaReadingFinder())) == [3, 4, 10]

        where:
        name                                  | query
        'a parameter that the block reads'    | { WsaReadingFinder finder -> finder.aboveAverageOfBelowTenWithBlockParameter() }
        'a parameter that the block ignores'  | { WsaReadingFinder finder -> finder.aboveAverageOfBelowTenWithUnusedBlockParameter() }
        'a parameter named like the generated one' | { WsaReadingFinder finder -> finder.aboveAverageOfBelowTenWithGeneratedName() }
        'a field named like the generated one' | { WsaReadingFinder finder -> finder.aboveAverageOfBelowField() }
        'the implicit parameter it'           | { WsaReadingFinder finder -> finder.aboveAverageOfBelowTenWithIt() }
    }

    void "an aggregate in a data service @Where runs when the body has a loop variable named like the generated parameter"() {
        expect:
        found(service.aboveAverageWithLoopVariable()) == [10]
    }

    void "an aggregate in a statically compiled where query is run as a subquery"() {
        expect:
        found(listOf(staticallyCompiledQuery())) == [10]
    }

    @CompileStatic
    static DetachedCriteria<WsaReading> staticallyCompiledQuery() {
        WsaReading.where { qty > avg(qty) }
    }

    static DetachedCriteria<WsaBase> aboveAverageOf(DetachedCriteria<WsaBase> criteria) {
        criteria.where { qty > avg(qty) }
    }

    static DetachedCriteria<WsaBase> maximumOf(DetachedCriteria<WsaBase> criteria) {
        criteria.where { qty == max(qty) }
    }

    static DetachedCriteria<WsaBase> minimumOf(DetachedCriteria<WsaBase> criteria) {
        criteria.where { qty == min(qty) }
    }

    static DetachedCriteria<WsaBase> belowTheSumOf(DetachedCriteria<WsaBase> criteria) {
        criteria.where { qty < sum(qty) }
    }

    static DetachedCriteria<WsaBase> atMostCountOf(DetachedCriteria<WsaBase> criteria) {
        criteria.where { qty <= count(qty) }
    }

    static DetachedCriteria<WsaReading> aboveAverageOfEitherOrEqualQuery() {
        WsaReading.where { qty > avg(qty).of { qty < 3 || qty == 4 } }
    }

    static DetachedCriteria<WsaReading> aboveAverageBelowQuery(int limit) {
        WsaReading.where { qty > avg(qty).of { qty < limit } }
    }

    static DetachedCriteria<WsaReading> aboveAverageOfAllButTenQuery() {
        WsaReading.where { qty > avg(qty).of { !(qty == 10) } }
    }

    static DetachedCriteria<WsaReading> aboveAverageBelowThisQuery() {
        WsaReading.where { qty > avg(qty).of { qty < this.below() } }
    }

    static int below() {
        10
    }

    static DetachedCriteria<WsaReading> aboveAverageBelowTenQuery() {
        WsaReading.where { qty > avg(qty).of { qty < 10 } }
    }

    static DetachedCriteria<WsaReading> aboveAverageQuery() {
        WsaReading.where { qty > avg(qty) }
    }

    static DetachedCriteria<WsaReading> atLeastAverageQuery() {
        WsaReading.where { qty >= avg(qty) }
    }

    static DetachedCriteria<WsaReading> maximumQuery() {
        WsaReading.where { qty == max(qty) }
    }

    static DetachedCriteria<WsaReading> minimumQuery() {
        WsaReading.where { qty == min(qty) }
    }

    static DetachedCriteria<WsaReading> belowTheSumQuery() {
        WsaReading.where { qty < sum(qty) }
    }

    static DetachedCriteria<WsaReading> countQuery() {
        WsaReading.where { qty <= count(qty) }
    }

    private static List<WsaReading> listOf(DetachedCriteria<WsaReading> query) {
        WsaReading.withNewTransaction { query.list() } as List<WsaReading>
    }

    private static List<Integer> found(List<WsaReading> readings) {
        readings*.qty.sort()
    }
}

@Entity
class WsaReading {

    Integer qty
}

@Entity
class WsaTagged {

    Integer qty
    WsaTag tag

    static constraints = {
        tag nullable: true
    }
}

@Entity
class WsaTag {

    String name
}

@Service(WsaTagged)
interface WsaTaggedService {

    @Where({ qty > avg(qty).of { createAlias('tag', 't'); eq('t.name', 'keep') } })
    List<WsaTagged> aboveAverageOfTagged()
}

@Entity
class WsaBase {

    Integer qty
}

@Entity
class WsaSub extends WsaBase {
}

@Transactional
class WsaReadingFinder {

    List<WsaReading> aboveAverageWithParameter(Object delegate) {
        WsaReading.where { qty > avg(qty) }.list()
    }

    List<WsaReading> aboveAverageWithLocalVariable() {
        def delegate = 'x'
        WsaReading.where { qty > avg(qty) }.list()
    }

    List<WsaReading> aboveAverageOfBelowTenWithParameter(Object delegate) {
        WsaReading.where { qty > avg(qty).of { qty < 10 } }.list()
    }

    List<WsaReading> aboveAverageOfBelowTenWithLocalVariable() {
        def delegate = 'x'
        WsaReading.where { qty > avg(qty).of { qty < 10 } }.list()
    }

    List<WsaReading> aboveAverageOfEitherWithParameter(Object delegate) {
        WsaReading.where { qty > avg(qty).of { qty < 3 || qty == 4 } }.list()
    }

    List<WsaReading> aboveAverageOfAllButTenWithParameter(Object delegate) {
        WsaReading.where { qty > avg(qty).of { !(qty == 10) } }.list()
    }

    List<WsaReading> aboveAverageOfBelowDelegate(Integer delegate) {
        WsaReading.where { qty > avg(qty).of { qty < delegate } }.list()
    }

    Integer $subquery = 10

    List<WsaReading> aboveAverageOfBelowTenWithBlockParameter() {
        WsaReading.where { qty > avg(qty).of { sub -> sub.lt('qty', 10) } }.list()
    }

    List<WsaReading> aboveAverageOfBelowTenWithUnusedBlockParameter() {
        WsaReading.where { qty > avg(qty).of { sub -> qty < 10 } }.list()
    }

    List<WsaReading> aboveAverageOfBelowTenWithGeneratedName() {
        WsaReading.where { qty > avg(qty).of { $subquery -> $subquery.lt('qty', 10) } }.list()
    }

    List<WsaReading> aboveAverageOfBelowField() {
        WsaReading.where { qty > avg(qty).of { qty < $subquery } }.list()
    }

    List<WsaReading> belowAverageOfCriterionAdded() {
        WsaReading.where { qty < avg(qty).of { add(Restrictions.lt('qty', 10)) } }.list()
    }

    List<WsaReading> aboveAverageOfBelowTenWithIt() {
        WsaReading.where { qty > avg(qty).of { it.lt('qty', 10) } }.list()
    }
}

@Service(WsaReading)
interface WsaReadingService {

    @Where({ qty > avg(qty) })
    List<WsaReading> aboveAverage()

    @Where({ qty >= avg(qty) })
    List<WsaReading> atLeastAverage()

    @Where({ qty > avg(qty).of { qty < 10 } })
    List<WsaReading> aboveAverageBelowTen()

    @Where({ qty > avg(qty).of { qty < 3 || qty == 4 } })
    List<WsaReading> aboveAverageOfEitherOrEqual()

    @Where({ qty > avg(qty).of { qty < limit } })
    List<WsaReading> aboveAverageBelow(Integer limit)

    @Where({ qty > avg(qty).of { !(qty == 10) } })
    List<WsaReading> aboveAverageOfAllButTen()

    @Where({ qty > avg(qty).of { lt('qty', 10) } })
    List<WsaReading> aboveAverageOfCriteriaCall()

    @Where({ qty > avg(qty).of { or { lt('qty', 3); eq('qty', 4) } } })
    List<WsaReading> aboveAverageOfCriteriaDisjunction()

    @Where({ qty > avg(qty).of { for (n in [10]) { lt('qty', n) } } })
    List<WsaReading> aboveAverageOfCriteriaInLoop()

    @Where({ qty > avg(qty).of { and { gt('qty', 1); lt('qty', 10) } } })
    List<WsaReading> aboveAverageOfCriteriaConjunction()

    @Where({ qty > avg(qty).of { between('qty', 2, 4) } })
    List<WsaReading> aboveAverageOfCriteriaBetween()

    @Where({ qty > avg(qty).of { inList('qty', [1, 2]) } })
    List<WsaReading> aboveAverageOfCriteriaInList()

    @Where({ qty > avg(qty).of { ne('qty', 10) } })
    List<WsaReading> aboveAverageOfCriteriaNotEqual()

    @Where({ qty > avg(qty).of { not { eq('qty', 10) } } })
    List<WsaReading> aboveAverageOfCriteriaNegation()

    @Where({ qty < avg(qty).of { add(Restrictions.lt('qty', 10)) } })
    List<WsaReading> belowAverageOfCriterionAdded()

    @Where({ qty > avg(qty).of { DetachedCriteria criteria -> 10.with { Integer n -> criteria.lt('qty', n) } } })
    List<WsaReading> aboveAverageOfNamedCriteriaInHelperClosure()

    @Where({ qty > avg(qty).of { inList('qty', new DetachedCriteria(WsaReading).build { lt('qty', 3) }.property('qty')) } })
    List<WsaReading> aboveAverageOfNestedQuery()

    @Where({ qty < avg(qty).of { projections { rowCount() } } })
    List<WsaReading> aboveAverageOfProjections()

    @Where({ qty > avg(qty).of { getCriteria().add(Restrictions.lt('qty', 10)) } })
    List<WsaReading> aboveAverageOfAddedToTheList()

    @Where({ qty > avg(qty).of { criteria.add(Restrictions.lt('qty', 10)) } })
    List<WsaReading> aboveAverageOfAddedToTheProperty()

    @Where({ qty > avg(qty).of { lt('qty', 10); gt('qty', 0); le('qty', criteria.size()) } })
    List<WsaReading> aboveAverageUpToSizeOf(List criteria)

    @Where({ qty > avg(qty).of { lt('qty', projectionList) } && qty < projectionList })
    List<WsaReading> aboveAverageBelowNumber(Integer projectionList)

    @Where({ qty < avg(qty).of { add(Restrictions.lt('qty', 10)) } })
    void deleteBelowAverageOfCriterionAdded()

    @Where({ qty == max(qty) })
    List<WsaReading> theMaximum()

    @Where({ qty == min(qty) })
    List<WsaReading> theMinimum()

    @Where({ qty < sum(qty) })
    List<WsaReading> belowTheSum()

    @Where({ qty <= count(qty) })
    List<WsaReading> atMostTheCount()

    @Where({ qty > avg(qty).of { qty < 10 } })
    List<WsaReading> aboveAverageOfBelowTenWithDelegateParameter(Object delegate)

    @Where({
        def delegate = 'x'
        qty > avg(qty).of { qty < 10 }
    })
    List<WsaReading> aboveAverageOfBelowTenWithDelegateLocal()

    @Where({ qty > avg(qty) && qty > $subquery })
    List<WsaReading> aboveAverageAndParameter(Integer $subquery)

    @Where({
        def $subquery = 9
        qty > avg(qty) && qty > $subquery
    })
    List<WsaReading> aboveAverageAndBodyLocal()

    @Where({
        def threshold = 9
        qty > avg(qty) && qty > threshold
    })
    List<WsaReading> aboveAverageAndThreshold()

    @Where({
        for (def $subquery in [9]) { }
        qty > avg(qty)
    })
    List<WsaReading> aboveAverageWithLoopVariable()
}

/**
 * Not statically compiled: the receiver of the criteria call in the helper closure is only known at run time.
 */
@Transactional
class WsaDynamicFinder {

    List<WsaReading> aboveAverageOfCriteriaCallInHelperClosure() {
        WsaReading.where { qty > avg(qty).of { 10.with { n -> lt('qty', n) } } }.list()
    }
}

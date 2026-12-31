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
package grails.gorm.services

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.transactions.Rollback
import groovy.transform.CompileStatic
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.grails.datastore.gorm.query.GormQueryOperations
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

@Issue('https://github.com/apache/grails-core/issues/17689')
class WhereNestedQuerySpec extends Specification {

    @Shared
    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(NestedItem)

    NestedItemService service = datastore.getService(NestedItemService)

    void setup() {
        datastore.clearData()
        [1, 2, 3, 4, 10].each { new NestedItem(qty: it).save(flush: true, failOnError: true) }
    }

    @Rollback
    void 'a where query inside the closure does not filter a list'() {
        expect:
        service.list()*.qty.sort() == [1, 2, 3]
        service.listWithCriteria()*.qty.sort() == [1, 2, 3]
        service.listFindAll()*.qty.sort() == [1, 2, 3]
        service.listBelowLimit()*.qty.sort() == [1, 2, 3]
    }

    @Rollback
    void 'nested blocks of the same query still apply to it'() {
        expect:
        service.listEither(1, 10)*.qty.sort() == [1, 10]
    }

    @Rollback
    void 'the methods and properties of the service are called on the service'() {
        expect: 'the count of all five items and not the one of the criteria so far'
        service.listEitherBelowCount()*.qty.sort() == [1, 4]
        service.listBelowBothCounts()*.qty.sort() == [1, 2, 3]
        service.listBelowInnerCount()*.qty.sort() == [1, 2, 3]

        and: 'the alias of the service and not the one of the criteria'
        service.listAboveAlias()*.qty.sort() == [3]

        and: 'an argument and not the property of the service'
        service.listAboveArgument('1')*.qty.sort() == [2, 3]
    }

    @Rollback
    void 'a delete compares with the count of the service'() {
        when:
        service.deleteEitherAboveCount()
        service.deleteEitherAboveBothCounts()

        then:
        NestedItem.list()*.qty.sort() == [1, 2, 3, 4, 10]
    }

    @Rollback
    void 'a query started on the enclosing criteria does not filter it'() {
        expect:
        service.listImplicitCount()*.qty.sort() == [1, 2, 3]
        service.listCriteriaBlock()*.qty.sort() == [1, 2, 3]
        service.listInnerEither()*.qty.sort() == [1]
        service.listOtherEither()*.qty.sort() == [1]
        service.listTwoLevels()*.qty.sort() == [1, 2, 3]
        service.listInLoop()*.qty.sort() == [1, 2, 3]
        service.listEitherClosure(true)*.qty.sort() == [1, 2, 3]
        service.listEitherClosure(false)*.qty.sort() == [1, 2]
        service.listCastClosure()*.qty.sort() == [1, 2, 3]
        service.listWithLimits()*.qty.sort() == [1, 2, 3]

        when:
        service.deleteImplicitCount()

        then:
        NestedItem.list()*.qty.sort() == [4, 10]
    }

    @Rollback
    void 'the additional criteria of a query argument do not filter the enclosing query'() {
        given:
        DetachedCriteria<NestedItem> all = new DetachedCriteria<>(NestedItem)

        expect:
        service.listQueryArgument(all)*.qty.sort() == [1, 2, 3]
        service.listQueryArgumentEither(all)*.qty.sort() == [1]
    }

    @Rollback
    void 'the additional criteria of a named query do not filter the enclosing query'() {
        expect:
        service.listNamedQuery()*.qty.sort() == [1, 2, 3]
        service.listNamedQueryEither()*.qty.sort() == [1]
        service.listNamedQueryInLoop()*.qty.sort() == [1, 2, 3]
        service.listQueryArgument(NestedItem.positive)*.qty.sort() == [1, 2, 3]

        when:
        service.deleteNamedQuery()

        then:
        NestedItem.list()*.qty.sort() == [4, 10]
    }

    @Rollback
    void 'an argument hides a property of the service in a nested query'() {
        expect: 'the argument 2 and not the property 1'
        service.listBelowMin(2)*.qty.sort() == [1, 2]
        service.countBelowMin(2) == 3
        service.findAtMin(2).qty == 3

        when:
        service.deleteBelowMin(2)

        then:
        NestedItem.list()*.qty.sort() == [3, 4, 10]
    }

    @Rollback
    void 'a property of the queried class hides a property of the service in a nested query'() {
        given:
        NestedItem.list().each { it.floor = 2; it.save(flush: true, failOnError: true) }

        expect:
        service.listBelowFloor()*.qty.sort() == [1, 2]
    }

    @Rollback
    void 'a condition on a property of the service keeps its restriction'() {
        when:
        service.deleteGuarded()

        then:
        NestedItem.list()*.qty.sort() == [1, 2, 10]
    }

    @Rollback
    void 'a condition can call a method of the service that has the name of a criterion'() {
        expect:
        service.listExistsById(1L)*.qty.sort() == [1, 2, 3]
    }

    @Rollback
    void 'a service that is compiled statically itself gives the same results'() {
        given:
        StaticNestedItemService service = datastore.getService(StaticNestedItemService)

        expect:
        service.list()*.qty.sort() == [1, 2, 3]
        service.listStaticMethod()*.qty.sort() == [1, 2, 3]

        when:
        service.delete()

        then:
        NestedItem.list()*.qty.sort() == [4, 10]
    }

    void 'the closure is still type checked'() {
        when:
        new GroovyClassLoader(getClass().classLoader).parseClass("""
            import grails.gorm.services.*
            @Service(NestedItem)
            interface BrokenService {
                @Where({ $closure })
                List<NestedItem> list(List<String> raw)
            }
        """)

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('Cannot find matching method java.lang.String#toIntger')

        where:
        closure << [
                'qty in raw.collect { it.toIntger() }',
                'qty < (NestedItem.where { qty > raw.first().toIntger() }.count() as Integer)'
        ]
    }

    @Rollback
    void 'a where query inside the closure does not filter a delete'() {
        when:
        service.delete()

        then:
        NestedItem.list()*.qty.sort() == [4, 10]
    }
}

@Entity
class NestedItem {
    Integer qty
    Integer floor

    static constraints = {
        floor nullable: true
    }

    static namedQueries = {
        positive {
            gt('qty', 0)
        }
    }
}

@Service(NestedItem)
abstract class NestedItemService {

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer) })
    abstract List<NestedItem> list()

    @Where({ qty < (new DetachedCriteria(NestedItem).build { gt('qty', 1) }.count() as Integer) })
    abstract List<NestedItem> listWithCriteria()

    @Where({ qty < (NestedItem.findAll { qty > 1 }.size() as Integer) })
    abstract List<NestedItem> listFindAll()

    @Where({ qty < limit(NestedItem.where { qty > 1 }.count()) })
    abstract List<NestedItem> listBelowLimit()

    @Where({ or { eq('qty', first); eq('qty', second) } })
    abstract List<NestedItem> listEither(Integer first, Integer second)

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer) })
    abstract void delete()

    abstract Long count()

    String getAlias() {
        '2'
    }

    Integer getMin() {
        1
    }

    Integer getFloor() {
        1
    }

    boolean exists(Long id) {
        NestedItem.get(id) != null
    }

    @Where({ qty < (count { gt('qty', 1) } as Integer) })
    abstract List<NestedItem> listImplicitCount()

    @Where({ qty < (count { gt('qty', 1) } as Integer) })
    abstract void deleteImplicitCount()

    @Where({ qty < ((NestedItem.withCriteria { gt('qty', 1) } as List).size() as Integer) })
    abstract List<NestedItem> listCriteriaBlock()

    @Where({ qty < (NestedItem.where { or { eq('qty', 1); eq('qty', 4) } }.count() as Integer) })
    abstract List<NestedItem> listInnerEither()

    @Where({ qty < (new DetachedCriteria(NestedItem).or { eq('qty', 1); eq('qty', 4) }.count() as Integer) })
    abstract List<NestedItem> listOtherEither()

    @Where({ qty < (NestedItem.where { qty > (NestedItem.where { qty > 4 }.count() as Integer) }.count() as Integer) })
    abstract List<NestedItem> listTwoLevels()

    @Where({ qty < (count { [0, 1].each { Integer low -> gt('qty', low) } } as Integer) })
    abstract List<NestedItem> listInLoop()

    @Where({ qty < (count(all ? { gt('qty', 1) } : { gt('qty', 2) }) as Integer) })
    abstract List<NestedItem> listEitherClosure(boolean all)

    @Where({ qty < (count({ gt('qty', 1) } as Closure) as Integer) })
    abstract List<NestedItem> listCastClosure()

    @Where({ qty < (new NestedItemLimits().with { NestedItem.where { qty > lowest() }.count() } as Integer) })
    abstract List<NestedItem> listWithLimits()

    @Where({ qty < (NestedItem.positive.list([:]) { gt('qty', 1) }.size() as Integer) })
    abstract List<NestedItem> listNamedQuery()

    @Where({ qty < (NestedItem.positive.list([:]) { or { eq('qty', 1); eq('qty', 4) } }.size() as Integer) })
    abstract List<NestedItem> listNamedQueryEither()

    @Where({ qty < (NestedItem.positive.list([:]) { [0, 1].each { Integer low -> gt('qty', low) } }.size() as Integer) })
    abstract List<NestedItem> listNamedQueryInLoop()

    @Where({ qty < (NestedItem.positive.list([:]) { gt('qty', 1) }.size() as Integer) })
    abstract void deleteNamedQuery()

    @Where({ qty < (items.count([:]) { gt('qty', 1) } as Integer) })
    abstract List<NestedItem> listQueryArgument(GormQueryOperations<NestedItem> items)

    @Where({ qty < (items.count([:]) { or { eq('qty', 1); eq('qty', 4) } } as Integer) })
    abstract List<NestedItem> listQueryArgumentEither(GormQueryOperations<NestedItem> items)

    @Where({ qty < (NestedItem.where { qty > min }.count() as Integer) })
    abstract List<NestedItem> listBelowMin(Integer min)

    @Where({ qty <= (NestedItem.where { qty > min }.count() as Integer) })
    abstract Number countBelowMin(Integer min)

    @Where({ qty == (NestedItem.where { qty > min }.count() as Integer) })
    abstract NestedItem findAtMin(Integer min)

    @Where({ qty < (NestedItem.where { qty > min }.count() as Integer) })
    abstract void deleteBelowMin(Integer min)

    @Where({ qty < (NestedItem.where { qty > floor }.count() as Integer) })
    abstract List<NestedItem> listBelowFloor()

    @Where({ if (alias != null) { qty > (alias as Integer) }; qty < (NestedItem.where { qty > 0 }.count() as Integer) })
    abstract void deleteGuarded()

    @Where({ if (exists(id)) { qty < (NestedItem.where { qty > 1 }.count() as Integer) } })
    abstract List<NestedItem> listExistsById(Long id)

    @Where({ or { eq('qty', 1); eq('qty', 4) }; qty < (count() as Integer) })
    abstract List<NestedItem> listEitherBelowCount()

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer); qty < (count() as Integer) })
    abstract List<NestedItem> listBelowBothCounts()

    @Where({ qty < (NestedItem.where { qty > 1; qty < 20; qty <= (count() as Integer) * 2 }.count() as Integer) })
    abstract List<NestedItem> listBelowInnerCount()

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer); qty > (alias as Integer) })
    abstract List<NestedItem> listAboveAlias()

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer); qty > (alias as Integer) })
    abstract List<NestedItem> listAboveArgument(String alias)

    @Where({ or { eq('qty', 1); eq('qty', 4) }; qty > (count() as Integer) })
    abstract void deleteEitherAboveCount()

    @Where({ or { eq('qty', 1); eq('qty', 4) }; qty > (NestedItem.where { qty > 3 }.count() as Integer); qty > (count() as Integer) })
    abstract void deleteEitherAboveBothCounts()

    Integer limit(Number count) {
        count.intValue()
    }
}

@CompileStatic
@Service(NestedItem)
abstract class StaticNestedItemService {

    @Where({ qty < (count { gt('qty', 1) } as Integer) })
    abstract List<NestedItem> list()

    @CompileStatic
    @Where({ qty < (count { gt('qty', 1) } as Integer) })
    abstract List<NestedItem> listStaticMethod()

    @Where({ qty < (count { gt('qty', 1) } as Integer) })
    abstract void delete()
}

class NestedItemLimits {

    Integer lowest() {
        1
    }
}

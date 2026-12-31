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
package grails.gorm.tests.services

import grails.compiler.GrailsCompileStatic
import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import grails.gorm.services.Where
import grails.gorm.transactions.Rollback
import org.grails.datastore.gorm.query.GormQueryOperations
import org.grails.orm.hibernate.HibernateDatastore
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

@Rollback
@Issue('https://github.com/apache/grails-core/issues/17689')
class WhereNestedQueryServiceSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(StockItem, Shelf)

    StockItemService service = datastore.getService(StockItemService)

    private static void saveItems() {
        Shelf top = new Shelf(name: 'top').save(failOnError: true)
        Shelf bottom = new Shelf(name: 'bottom').save(failOnError: true)
        [1, 2, 3, 4, 10].each { new StockItem(qty: it, shelf: it > 3 ? top : bottom).save(flush: true, failOnError: true) }
    }

    void 'a nested query does not filter the enclosing one'() {
        given:
        saveItems()

        expect:
        service.listWhere()*.qty.sort() == [1, 2, 3]
        service.listCount()*.qty.sort() == [1, 2, 3]
        service.listWithCriteria()*.qty.sort() == [1, 2, 3]
        service.listCreateCriteria()*.qty.sort() == [1, 2, 3]
        service.listEitherWithCriteria()*.qty.sort() == [1]
        service.listNotInSubquery()*.qty.sort() == [1]
        service.listChained()*.qty.sort() == [1, 2, 3]
        service.listAssociation()*.qty.sort() == [1]
        service.listEitherAssociation()*.qty.sort() == [1, 2]
    }

    void 'the projections of a nested query are applied to it'() {
        given:
        saveItems()

        expect:
        service.listBuildProjection()*.qty.sort() == [3]
        service.listWhereProjection()*.qty.sort() == [3]
        service.listProjection()*.qty.sort() == [3]
        service.listExplicitProjection()*.qty.sort() == [3]
        service.listChainedProjections()*.qty.sort() == [3]
        service.listNotInProjection()*.qty.sort() == [1]
        service.listTwoProjections()*.qty.sort() == [4]

        service.listProjectionInProjections()*.qty.sort() == [3]
        service.listOuterProjection() == [3]
        service.listProjectionInLoop()*.qty.sort() == [3]
        service.listProjectionOfArgument('qty')*.qty.sort() == [3]
        service.listEitherProjectionClosure(true)*.qty.sort() == [3]
        service.listEitherProjectionClosure(false)*.qty.sort() == [1]
        service.listEitherProjection()*.qty.sort() == [3]

        and: 'the projection and not the method of the service'
        service.listCountProjection()*.qty.sort() == [3]
        service.listCountProjectionWithCriteria()*.qty.sort() == [3]
        service.listCountProjectionCreateCriteria()*.qty.sort() == [3]
        service.listCountProjectionChained()*.qty.sort() == [3]
        service.listSumProjection()*.qty.sort() == [1, 2, 3, 4]

        and: 'the method of the service that is not a projection'
        service.listProjectionIfEnabled()*.qty.sort() == [3]
    }

    void 'the additional criteria of a query argument are applied to it'() {
        given:
        saveItems()
        DetachedCriteria<StockItem> all = new DetachedCriteria<>(StockItem)

        expect:
        service.listQueryArgument(all)*.qty.sort() == [1, 2, 3]
        service.listQueryArgumentProjection(all)*.qty.sort() == [3]
    }

    void 'the additional criteria of a named query are applied to it'() {
        given:
        saveItems()

        expect:
        service.listNamedQuery()*.qty.sort() == [1, 2, 3]
        service.listNamedQueryEither()*.qty.sort() == [1]
        service.listNamedQueryChained()*.qty.sort() == [1, 2, 3]
        service.listNamedQueryProjection()*.qty.sort() == [3]
        service.listQueryArgument(StockItem.positive)*.qty.sort() == [1, 2, 3]
        service.listQueryArgumentProjection(StockItem.positive)*.qty.sort() == [3]
    }

    void 'an aggregate function with its own criteria selects from them'() {
        given:
        saveItems()

        expect:
        service.listFilteredAggregate()*.qty.sort() == [3]
        service.listEitherFilteredAggregate()*.qty.sort() == [2, 3]
        service.listNestedFilteredAggregate()*.qty.sort() == [1]
        service.listAggregate()*.qty.sort() == [10]
    }

    void 'a subquery is passed to the criterion and not to the method of the service'() {
        given:
        saveItems()

        expect:
        service.listExists(1)*.qty.sort() == [1, 2, 3, 4, 10]
        service.listExists(10).empty
    }

    void 'a nested query does not filter a delete'() {
        given:
        saveItems()

        when:
        service.deleteCount()

        then:
        StockItem.list()*.qty.sort() == [4, 10]
    }
}

@Entity
class StockItem {
    Integer qty
    Shelf shelf

    static namedQueries = {
        positive {
            gt('qty', 0)
        }
    }
}

@Entity
class Shelf {
    String name
}

@GrailsCompileStatic
@Service(StockItem)
abstract class StockItemService {

    boolean exists(Long id) {
        StockItem.get(id) != null
    }

    @Where({ qty < (StockItem.where { qty > 1 }.count() as Integer) })
    abstract List<StockItem> listWhere()

    @Where({ qty < (count { gt('qty', 1) } as Integer) })
    abstract List<StockItem> listCount()

    @Where({ qty < (count { gt('qty', 1) } as Integer) })
    abstract void deleteCount()

    @Where({ qty < ((StockItem.withCriteria { gt('qty', 1) } as List).size() as Integer) })
    abstract List<StockItem> listWithCriteria()

    @Where({ qty < ((StockItem.createCriteria().list { gt('qty', 1) } as List).size() as Integer) })
    abstract List<StockItem> listCreateCriteria()

    @Where({ qty < ((StockItem.withCriteria { or { eq('qty', 1); eq('qty', 4) } } as List).size() as Integer) })
    abstract List<StockItem> listEitherWithCriteria()

    @Where({ qty < (StockItem.positive.list([:]) { gt('qty', 1) }.size() as Integer) })
    abstract List<StockItem> listNamedQuery()

    @Where({ qty < (StockItem.positive.list([:]) { or { eq('qty', 1); eq('qty', 4) } }.size() as Integer) })
    abstract List<StockItem> listNamedQueryEither()

    @Where({ qty < (StockItem.positive.list([:]) { gt('qty', 1).order('qty', 'asc') }.size() as Integer) })
    abstract List<StockItem> listNamedQueryChained()

    @Where({ qty == ((StockItem.positive.list([:]) { lt('qty', 4); projections { max('qty') } } as List)[0] as Integer) })
    abstract List<StockItem> listNamedQueryProjection()

    @Where({ qty < (items.count([:]) { gt('qty', 1) } as Integer) })
    abstract List<StockItem> listQueryArgument(GormQueryOperations<StockItem> items)

    @Where({ qty == ((items.list([:]) { lt('qty', 4); projections { max('qty') } } as List)[0] as Integer) })
    abstract List<StockItem> listQueryArgumentProjection(GormQueryOperations<StockItem> items)

    @Where({ notIn('id', StockItem.where { qty > 1 }.id()) })
    abstract List<StockItem> listNotInSubquery()

    @Where({ qty < ((StockItem.withCriteria { gt('qty', 1).order('qty', 'asc') } as List).size() as Integer) })
    abstract List<StockItem> listChained()

    @Where({ qty == ((StockItem.withCriteria { lt('qty', 4); projections { max('qty') } } as List)[0] as Integer) })
    abstract List<StockItem> listProjection()

    abstract Long count()

    Integer sum(Object property) {
        99
    }

    boolean isEnabled(String property) {
        property == 'qty'
    }

    @Where({ qty < 4; projections { max('qty') } })
    abstract List<StockItem> listOuterProjection()

    @Where({ qty == (StockItem.where { qty < 4; projections { if ((StockItem.where { qty > 1; projections { rowCount() } }.get() as Integer) > 2) { max('qty') } } }.get() as Integer) })
    abstract List<StockItem> listProjectionInProjections()

    @Where({ qty == ((StockItem.withCriteria { lt('qty', 4); projections { count() } } as List)[0] as Integer) })
    abstract List<StockItem> listCountProjectionWithCriteria()

    @Where({ qty == ((StockItem.withCriteria { lt('qty', 4).projections { count() } } as List)[0] as Integer) })
    abstract List<StockItem> listCountProjectionChained()

    @Where({ qty == (StockItem.where { qty < 4; projections { ['qty'].each { max(it) } } }.get() as Integer) })
    abstract List<StockItem> listProjectionInLoop()

    @Where({ qty == (StockItem.where { qty < 4; projections { if (field instanceof String) { max(field) } } }.get() as Integer) })
    abstract List<StockItem> listProjectionOfArgument(Object field)

    @Where({ qty == (StockItem.where { qty < 4; projections(highest ? { max('qty') } : { min('qty') }) }.get() as Integer) })
    abstract List<StockItem> listEitherProjectionClosure(boolean highest)

    @Where({ qty == (StockItem.where { or { eq('qty', 1); eq('qty', 3) }; projections { max('qty') } }.get() as Integer) })
    abstract List<StockItem> listEitherProjection()

    @Where({ qty == ((StockItem.createCriteria().list { lt('qty', 4); projections { count() } } as List)[0] as Integer) })
    abstract List<StockItem> listCountProjectionCreateCriteria()

    @Where({ qty < (StockItem.where { qty < 4; projections { sum('qty') } }.get() as Integer) })
    abstract List<StockItem> listSumProjection()

    @Where({ qty == (StockItem.where { qty < 4; projections { if (isEnabled('qty')) { max('qty') } } }.get() as Integer) })
    abstract List<StockItem> listProjectionIfEnabled()

    @Where({ qty == (new DetachedCriteria(StockItem).build { lt('qty', 4); projections { max('qty') } }.get() as Integer) })
    abstract List<StockItem> listBuildProjection()

    @Where({ qty == (StockItem.where { qty < 4; projections { max('qty') } }.get() as Integer) })
    abstract List<StockItem> listWhereProjection()

    @Where({ qty == (StockItem.where { qty < 4 }.projections { max('qty') }.get() as Integer) })
    abstract List<StockItem> listExplicitProjection()

    @Where({ qty == ((StockItem.where { qty < 4; projections { max('qty').min('qty') } }.list()[0] as List)[0] as Integer) })
    abstract List<StockItem> listChainedProjections()

    @Where({ notIn('qty', StockItem.where { qty > 1; projections { property('qty') } }) })
    abstract List<StockItem> listNotInProjection()

    @Where({ qty == (StockItem.where { qty < (StockItem.where { qty > 1; projections { max('qty') } }.get() as Integer); projections { max('qty') } }.get() as Integer) })
    abstract List<StockItem> listTwoProjections()

    @Where({ qty == (StockItem.where { qty < 4; projections { count() } }.get() as Integer) })
    abstract List<StockItem> listCountProjection()

    @Where({ qty == max(qty).of { qty < 4 } })
    abstract List<StockItem> listFilteredAggregate()

    @Where({ qty == max(qty).of { qty < 4 } || qty == min(qty).of { qty > 1 } })
    abstract List<StockItem> listEitherFilteredAggregate()

    @Where({ qty <= (StockItem.where { qty == max(qty).of { qty < 4 } }.count() as Integer) })
    abstract List<StockItem> listNestedFilteredAggregate()

    @Where({ qty == max(qty) })
    abstract List<StockItem> listAggregate()

    @Where({ qty < (StockItem.where { shelf.name == 'top' }.count() as Integer) })
    abstract List<StockItem> listAssociation()

    @Where({ qty < (StockItem.where { shelf.name == 'top' || qty == 1 }.count() as Integer) })
    abstract List<StockItem> listEitherAssociation()

    @Where({ exists(StockItem.where { qty > min }.id()) })
    abstract List<StockItem> listExists(Integer min)
}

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
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import grails.gorm.services.Where
import grails.gorm.transactions.Rollback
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
        service.listProjection()*.qty.sort() == [3]
        service.listAssociation()*.qty.sort() == [1]
        service.listEitherAssociation()*.qty.sort() == [1, 2]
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

    @Where({ notIn('id', StockItem.where { qty > 1 }.id()) })
    abstract List<StockItem> listNotInSubquery()

    @Where({ qty < ((StockItem.withCriteria { gt('qty', 1).order('qty', 'asc') } as List).size() as Integer) })
    abstract List<StockItem> listChained()

    @Where({ qty == ((StockItem.withCriteria { lt('qty', 4); projections { max('qty') } } as List)[0] as Integer) })
    abstract List<StockItem> listProjection()

    @Where({ qty < (StockItem.where { shelf.name == 'top' }.count() as Integer) })
    abstract List<StockItem> listAssociation()

    @Where({ qty < (StockItem.where { shelf.name == 'top' || qty == 1 }.count() as Integer) })
    abstract List<StockItem> listEitherAssociation()

    @Where({ exists(StockItem.where { qty > min }.id()) })
    abstract List<StockItem> listExists(Integer min)
}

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
        service.listAbove(1)*.qty.sort() == [1, 2, 3]
        service.listBelowLimit()*.qty.sort() == [1, 2, 3]
        service.countBelow() == 3
        service.findOne(1).qty == 4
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
        service.listEitherBelowBothCounts()*.qty.sort() == [1]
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
    void 'the migration in the upgrade guide gives the earlier results'() {
        expect:
        service.listAsBefore()*.qty.sort() == [2, 3, 4]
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
}

@Service(NestedItem)
abstract class NestedItemService {

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer) })
    abstract List<NestedItem> list()

    @Where({ qty < (new DetachedCriteria(NestedItem).build { gt('qty', 1) }.count() as Integer) })
    abstract List<NestedItem> listWithCriteria()

    @Where({ qty < (NestedItem.where { qty > min }.count() as Integer) })
    abstract List<NestedItem> listAbove(Integer min)

    @Where({ qty < limit(NestedItem.where { qty > 1 }.count()) })
    abstract List<NestedItem> listBelowLimit()

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer) })
    abstract Number countBelow()

    @Where({ qty == (NestedItem.where { qty > min }.count() as Integer) })
    abstract NestedItem findOne(Integer min)

    @Where({ or { eq('qty', first); eq('qty', second) } })
    abstract List<NestedItem> listEither(Integer first, Integer second)

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer) })
    abstract void delete()

    abstract Long count()

    String getAlias() {
        '2'
    }

    @Where({ or { eq('qty', 1); eq('qty', 4) }; qty < (count() as Integer) })
    abstract List<NestedItem> listEitherBelowCount()

    @Where({ qty < (NestedItem.where { qty > 1 }.count() as Integer); qty < (count() as Integer) })
    abstract List<NestedItem> listBelowBothCounts()

    @Where({ or { eq('qty', 1); eq('qty', 4) }; qty < (NestedItem.where { qty > 1 }.count() as Integer); qty < (count() as Integer) })
    abstract List<NestedItem> listEitherBelowBothCounts()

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

    @Where({ qty > 1; qty < NestedItem.count() })
    abstract List<NestedItem> listAsBefore()

    Integer limit(Number count) {
        count.intValue()
    }
}

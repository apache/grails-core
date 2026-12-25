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

import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import grails.gorm.services.Where

import org.grails.datastore.mapping.query.Restrictions
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * The block of an {@code .of} that an aggregate comparison takes keeps working with the names of the application: the
 * parameter that the block declares, and a field, a local or a loop variable named like the variable that the
 * transformation generates. The quantities 1, 2, 3, 4 and 10 have the average 4, and 2.5 for those below 10.
 */
class WhereAggregateOfBlockNamesSpec extends Specification {

    @Shared @AutoCleanup SimpleMapDatastore datastore = new SimpleMapDatastore(WaobReading)

    @Shared WaobReadingService service

    Integer $subquery = 10

    void setupSpec() {
        service = datastore.getService(WaobReadingService)
    }

    void setup() {
        WaobReading.list()*.delete(flush: true)
        [1, 2, 3, 4, 10].each { new WaobReading(qty: it).save(failOnError: true, flush: true) }
    }

    void "a where query takes #name"() {
        expect:
        query.call(this).list()*.qty.sort() == [3, 4, 10]

        where:
        name                                                | query
        'a parameter that the block of of declares and uses' | { WhereAggregateOfBlockNamesSpec s -> WaobReading.where { qty > avg(qty).of { sub -> sub.lt('qty', 10) } } }
        'a parameter that the block of of does not use'     | { WhereAggregateOfBlockNamesSpec s -> WaobReading.where { qty > avg(qty).of { sub -> qty < 10 } } }
        'a parameter that the block names like the generated one' | { WhereAggregateOfBlockNamesSpec s -> WaobReading.where { qty > avg(qty).of { $subquery -> $subquery.lt('qty', 10) } } }
        'a field named like the generated parameter'        | { WhereAggregateOfBlockNamesSpec s -> WaobReading.where { qty > avg(qty).of { qty < s.$subquery } } }
        'a block that declares no parameter'                | { WhereAggregateOfBlockNamesSpec s -> WaobReading.where { qty > avg(qty).of { qty < 10 } } }
        'a block that reads the implicit parameter it'      | { WhereAggregateOfBlockNamesSpec s -> WaobReading.where { qty > avg(qty).of { it.lt('qty', 10) } } }
        'a block with an empty parameter list'              | { WhereAggregateOfBlockNamesSpec s -> WaobReading.where { qty > avg(qty).of { -> qty < 10 } } }
    }

    void "a data service @Where applies a criterion that the block of of adds with add inside the aggregate"() {
        expect: 'the average of 1, 2, 3 and 4 is 2.5, and the average of all five would be 4'
        service.belowAverageOfAdded()*.qty.sort() == [1, 2]

        when:
        service.deleteBelowAverageOfAdded()

        then: 'the rows below 2.5 are deleted and the rest stay'
        WaobReading.list()*.qty.sort() == [3, 4, 10]
    }

    void "a data service @Where with of runs when the body has a loop variable named like the generated parameter"() {
        expect:
        service.loopVariable()*.qty == [10]
        service.ofBlock()*.qty.sort() == [3, 4, 10]
    }
}

@Entity
class WaobReading {

    Integer qty
}

@Service(WaobReading)
interface WaobReadingService {

    @Where({
        for (def $subquery in [9]) { }
        qty > avg(qty)
    })
    List<WaobReading> loopVariable()

    @Where({ qty > avg(qty).of { qty < 10 } })
    List<WaobReading> ofBlock()

    @Where({ qty < avg(qty).of { add(Restrictions.lt('qty', 10)) } })
    List<WaobReading> belowAverageOfAdded()

    @Where({ qty < avg(qty).of { add(Restrictions.lt('qty', 10)) } })
    void deleteBelowAverageOfAdded()
}

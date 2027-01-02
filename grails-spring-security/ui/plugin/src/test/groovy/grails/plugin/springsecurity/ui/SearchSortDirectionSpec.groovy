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
package grails.plugin.springsecurity.ui

import spock.lang.Specification
import spock.lang.Unroll

import grails.plugin.springsecurity.ui.strategy.PropertiesStrategy
import grails.plugin.springsecurity.ui.strategy.QueryStrategy
import grails.testing.web.controllers.ControllerUnitTest

class SearchSortDirectionSpec extends Specification implements ControllerUnitTest<AclClassController> {

    @Unroll
    void 'a search with order=#requested sorts #expected'() {
        given:
        List directions = []
        controller.uiPropertiesStrategy = Stub(PropertiesStrategy) {
            paramNameToPropertyName(_, _) >> { String paramName, String controllerName -> paramName }
        }
        controller.uiQueryStrategy = { Class clazz, List<Closure> criterias, Map paginateParams ->
            Object builder = new Expando()
            builder.order = { String property, String direction -> directions << direction }
            criterias.each {
                Closure criteria = it.clone()
                criteria.delegate = builder
                criteria.call()
            }
            [totalCount: 0]
        } as QueryStrategy
        params.sort = 'className'
        params.order = requested

        when:
        controller.search()

        then:
        directions == [expected]

        where:
        requested  | expected
        'asc'      | 'asc'
        'desc'     | 'desc'
        'DESC'     | 'desc'
        'sideways' | 'asc'
        null       | 'asc'
    }
}

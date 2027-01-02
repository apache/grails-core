/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.grails.datastore.gorm.mongo

import grails.gorm.tests.Plant
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

class SingleResultOffsetSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses += [Plant]
    }

    @Issue('https://github.com/apache/grails-core/issues/17569')
    void 'a single-result query applies its offset'() {
        given:
        new Plant(name: 'ann').save(flush: true)
        manager.session.clear()

        expect:
        Plant.where { name == 'ann' }.offset(1).find() == null
        Plant.where {}.offset(1).find() == null
    }

    @Issue('https://github.com/apache/grails-core/issues/17567')
    void 'findBy selects the first match in the requested order without an offset'() {
        given:
        ['mint', 'basil', 'thyme'].each { name ->
            new Plant(name: name, goesInPatch: true).save()
        }
        manager.session.flush()
        manager.session.clear()

        expect:
        Plant.findByGoesInPatch(true, [sort: 'name', order: 'asc'])?.name == 'basil'
        Plant.findByGoesInPatch(true, [sort: 'name', order: 'desc'])?.name == 'thyme'
    }

    void 'a single-result query accepts null query arguments'() {
        given:
        new Plant(name: 'ann').save(flush: true)
        manager.session.clear()
        Map options = null

        expect:
        Plant.where { name == 'ann' }.find(options, null)?.name == 'ann'
        Plant.where {}.find(options, null)?.name == 'ann'
    }
}

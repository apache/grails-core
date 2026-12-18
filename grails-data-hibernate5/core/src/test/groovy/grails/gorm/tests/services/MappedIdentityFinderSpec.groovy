/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests.services

import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import grails.gorm.tests.HibernateGormDatastoreSpec

class MappedIdentityFinderSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(MappedIdentityFinderRecord)
    }

    void 'compound #method uses the mapped String identifier and preserves its predicate'() {
        given:
        new MappedIdentityFinderRecord(code: 'NAMED-1', payload: 'content').save(failOnError: true)
        new MappedIdentityFinderRecord(code: 'NAMED-2').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(MappedIdentityFinderService)

        expect:
        service."$method"('NAMED-1')?.code == 'NAMED-1'
        service."$method"('NAMED-2') == null
        service."$method"('MISSING') == null

        where:
        method << ['findByIdAndPayloadIsNotNull', 'getByIdAndPayloadIsNotNull', 'findOneByIdAndPayloadIsNotNull']
    }

    void 'collection identity finders use the mapped identifier for argument conversion'() {
        given:
        new MappedIdentityFinderRecord(code: 'NAMED-1', payload: 'content').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(MappedIdentityFinderService)

        expect:
        service.findAllByIdInList(['NAMED-1'])*.code == ['NAMED-1']
        service.findAllByIdInList(['MISSING']).empty
        service.findAllByIdNotInList(['MISSING'])*.code == ['NAMED-1']
        service.findAllByIdNotInList(['NAMED-1']).empty
        service.findByCodeAndPayloadIsNotNull('NAMED-1')?.code == 'NAMED-1'
    }
}

@Entity
class MappedIdentityFinderRecord {
    String code
    String payload

    static mapping = {
        id name: 'code', generator: 'assigned'
    }

    static constraints = {
        payload nullable: true
    }
}

@Service(MappedIdentityFinderRecord)
interface MappedIdentityFinderService {
    MappedIdentityFinderRecord findByIdAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord getByIdAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord findOneByIdAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord findByCodeAndPayloadIsNotNull(String code)
    List<MappedIdentityFinderRecord> findAllByIdInList(List<String> ids)
    List<MappedIdentityFinderRecord> findAllByIdNotInList(List<String> ids)
}
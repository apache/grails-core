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

import spock.lang.TempDir

import org.codehaus.groovy.control.CompilerConfiguration

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.mapping.MappingBuilder
import grails.gorm.services.Service
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.orm.hibernate.HibernateDatastore

class MappedIdentityFinderSpec extends HibernateGormDatastoreSpec {

    @TempDir
    File classesDirectory

    void 'a newly compiled service can query a domain compiled without the injected id marker'() {
        given:
        def config = new CompilerConfiguration(targetDirectory: classesDirectory)
        def loader = new GroovyClassLoader(getClass().classLoader, config)
        loader.addClasspath(classesDirectory.absolutePath)
        File serviceSource = new File(classesDirectory, 'LegacyFinderService.groovy')
        serviceSource.text = '''
import grails.gorm.services.Service
import grails.gorm.tests.services.LegacyFinderRecord
@Service(LegacyFinderRecord)
interface LegacyFinderService {
    LegacyFinderRecord findByIdAndPayloadIsNotNull(Serializable id)
}
'''
        Class serviceType = loader.parseClass(serviceSource)
        assert !LegacyFinderRecord.getDeclaredField('id').declaredAnnotations
        def originalLoader = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader
        def store = new HibernateDatastore(['dataSource.url': 'jdbc:h2:mem:legacyFinder',
                'dataSource.dbCreate': 'create-drop'], LegacyFinderRecord)

        expect:
        LegacyFinderRecord.withTransaction {
            new LegacyFinderRecord(code: 'B', payload: 'content').save(flush: true, failOnError: true)
            store.sessionFactory.currentSession.clear()
            store.getService(serviceType).findByIdAndPayloadIsNotNull('B')?.code == 'B'
        }

        cleanup:
        store?.close()
        if (originalLoader != null) {
            Thread.currentThread().contextClassLoader = originalLoader
        }
        loader?.close()
    }

    void setupSpec() {
        manager.registerDomainClasses(MappedIdentityFinderRecord, ComputedIdentityRecord, BuilderIdentityRecord)
    }

    void 'compound #method uses the mapped String identifier and preserves its predicate through #caller'() {
        given:
        new MappedIdentityFinderRecord(code: 'NAMED-1', payload: 'content').save(failOnError: true)
        new MappedIdentityFinderRecord(code: 'NAMED-2').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def finder = caller == 'service' ? datastore.getService(MappedIdentityFinderService) : MappedIdentityFinderRecord

        expect:
        finder."$method"('NAMED-1')?.code == 'NAMED-1'
        finder."$method"('NAMED-2') == null
        finder."$method"('MISSING') == null

        where:
        method                           | caller
        'findByIdAndPayloadIsNotNull'     | 'service'
        'getByIdAndPayloadIsNotNull'      | 'service'
        'findOneByIdAndPayloadIsNotNull'  | 'service'
        'findByIdAndPayloadIsNotNull'     | 'domain'
    }

    void 'negated identity predicates preserve the mapped identifier for #prefix through #caller'() {
        given:
        new MappedIdentityFinderRecord(code: 'NAMED-1', payload: 'content').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def finder = caller == 'service' ? datastore.getService(MappedIdentityFinderService) : MappedIdentityFinderRecord

        expect:
        finder."${prefix}IdNotOrPayloadIsNotNull"('NAMED-1')?.code == 'NAMED-1'
        finder."${prefix}IdNotAndPayloadIsNotNull"('NAMED-1') == null
        finder."${prefix}IdNotAndPayloadIsNotNull"('MISSING')?.code == 'NAMED-1'

        where:
        prefix      | caller
        'findBy'    | 'service'
        'getBy'     | 'service'
        'findOneBy' | 'service'
        'findBy'    | 'domain'
    }

    void 'compound identity ranges preserve bounds and negation through #caller'() {
        given:
        new MappedIdentityFinderRecord(code: 'B', payload: 'content').save(failOnError: true)
        new MappedIdentityFinderRecord(code: 'C').save(failOnError: true)
        new MappedIdentityFinderRecord(code: 'D', payload: 'content').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def finder = caller == 'service' ? datastore.getService(MappedIdentityFinderService) : MappedIdentityFinderRecord

        expect:
        finder.findAllByPayloadIsNotNullAndIdInRange('A'..'C')*.code == ['B']
        finder.findAllByPayloadIsNotNullAndIdNotInRange('A'..'C')*.code == ['D']
        finder.findAllByPayloadIsNotNullAndIdInRange('X'..'Z').empty
        finder.findAllByPayloadIsNotNullAndIdNotInRange('A'..'Z').empty

        where:
        caller << ['service', 'domain']
    }

    void 'Between identity finders validate and execute against the mapped String identifier'() {
        given:
        new MappedIdentityFinderRecord(code: 'B', payload: 'content').save(failOnError: true)
        new MappedIdentityFinderRecord(code: 'C').save(failOnError: true)
        new MappedIdentityFinderRecord(code: 'D', payload: 'content').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(MappedIdentityFinderService)

        expect:
        service.findAllByIdBetween('A', 'C')*.code == ['B', 'C']
        service.findAllByPayloadIsNotNullAndIdNotBetween('A', 'C', [sort: 'code'])*.code == ['D']
    }

    void 'Between bounds use the runtime identity when the mapping is not a literal'() {
        given:
        new ComputedIdentityRecord(code: 'B').save(failOnError: true)
        new BuilderIdentityRecord(code: 'B').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()

        expect:
        datastore.getService(ComputedIdentityService).findAllByIdBetween('A', 'C')*.code == ['B']
        datastore.getService(BuilderIdentityService).findAllByIdBetween('A', 'C')*.code == ['B']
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
    MappedIdentityFinderRecord findByIdNotOrPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord getByIdNotOrPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord findOneByIdNotOrPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord findByIdNotAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord getByIdNotAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord findOneByIdNotAndPayloadIsNotNull(Serializable id)
    List<MappedIdentityFinderRecord> findAllByPayloadIsNotNullAndIdInRange(Range<String> ids)
    List<MappedIdentityFinderRecord> findAllByPayloadIsNotNullAndIdNotInRange(Range<String> ids)
    List<MappedIdentityFinderRecord> findAllByIdBetween(String lower, String upper)
    List<MappedIdentityFinderRecord> findAllByPayloadIsNotNullAndIdNotBetween(String lower, String upper, Map options)
    MappedIdentityFinderRecord findByIdAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord getByIdAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord findOneByIdAndPayloadIsNotNull(Serializable id)
    MappedIdentityFinderRecord findByCodeAndPayloadIsNotNull(String code)
    List<MappedIdentityFinderRecord> findAllByIdInList(List<String> ids)
    List<MappedIdentityFinderRecord> findAllByIdNotInList(List<String> ids)
}

@Entity
class ComputedIdentityRecord {
    String code
    static mapping = {
        String keyName = 'code'
        id name: keyName, generator: 'assigned'
    }
}

@Service(ComputedIdentityRecord)
interface ComputedIdentityService {
    List<ComputedIdentityRecord> findAllByIdBetween(String lower, String upper)
}

@Entity
class BuilderIdentityRecord {
    String code
    static mapping = MappingBuilder.define {
        id name: 'code', generator: 'assigned'
    }
}

@Service(BuilderIdentityRecord)
interface BuilderIdentityService {
    List<BuilderIdentityRecord> findAllByIdBetween(String lower, String upper)
}

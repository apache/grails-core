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
package org.grails.datastore.gorm.mongo.connections

import org.bson.Document

import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.gorm.mongo.City
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoSettings
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import spock.lang.AutoCleanup
import spock.util.environment.RestoreSystemProperties
import spock.lang.Shared

/**
 * Created by graemerocher on 14/07/2016.
 */
@RestoreSystemProperties
class SchemaBasedMultiTenancySpec extends AutoStartedMongoSpec {

    @Shared @AutoCleanup MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        // Clear singleton GormRegistry state leaked by prior specs (e.g. DATABASE-mode tenancy specs)
        // so this SCHEMA-mode datastore is the one resolved for the shared multi-tenant entities.
        org.grails.datastore.gorm.GormRegistry.reset()
        Map config = [
                (MongoSettings.SETTING_URL): "mongodb://${mongoHost}:${mongoPort}/defaultDb" as String,
                "grails.gorm.multiTenancy.mode"               :"SCHEMA",
                "grails.gorm.multiTenancy.tenantResolverClass":SystemPropertyTenantResolver
        ]
        this.datastore = new MongoDatastore(config, getDomainClasses() as Class[])
    }

    void setup() {
        // Ensure tenant property is cleared before each test for test isolation
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
    }

    void "Test no tenant id"() {
        when:
        CompanyB.DB

        then:
        thrown(TenantNotFoundException)
    }

    void "Test multi tenancy state"() {
        given:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, "test1")
        expect:
        City.DB.name == "defaultDb"
        CompanyB.DB.name == 'test1'
    }

    void "Test persist and retrieve entities with multi tenancy"() {
        setup: "the tenants this feature uses start empty"
        // Not eachTenant: in SCHEMA mode every database on the server is a tenant, MongoDB's own admin, config
        // and local included. Dropping config on the shared test server removes config.image_collection, and
        // the next retryable findAndModify - native id generation, in any later specification - then aborts
        // mongod when it recreates that collection inside the write.
        ['test1', 'test2'].each { String tenantId ->
            datastore.mongoClient.getDatabase(tenantId).drop()
        }

        when:"A tenant id is present"
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, "test1")

        then:"the correct tenant is used"
        CompanyB.count() == 0
        CompanyB.DB.name == 'test1'

        when:"An object is saved"
        new CompanyB(name: "Foo").save(flush:true)

        then:"The results are correct"
        CompanyB.count() == 1

        when:"The tenant id is switched"
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, "test2")

        then:"the correct tenant is used"
        CompanyB.DB.name == 'test2'
        CompanyB.count() == 0
        new CompanyB(name: "Bar").save(flush:true)
        CompanyB.withTenant("test1") { Serializable tenantId, Session s ->
            assert tenantId
            assert s
            new CompanyB(name: "Baz").save(flush:true)
            CompanyB.count() == 2
        }

        when:"each tenant is iterated over"
        final Map<String, Integer> companyCount = [:]
        CompanyB.eachTenant { String tenantId ->
            companyCount.put(tenantId, CompanyB.count())
        }

        then:"The result is correct"
        companyCount['admin'] == 0
        companyCount['test1'] == 2
        companyCount['test2'] == 1
    }

    void 'a session resolves the schema tenant again for identifier and query reads'() {
        given:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'codecTenantA')
        def company = new CompanyB(name: 'only in A').save(flush: true, failOnError: true)
        Session session = datastore.connect()

        expect:
        session.retrieve(CompanyB, company.id).name == 'only in A'
        session.createQuery(CompanyB).list()*.id == [company.id]

        when: 'the same session and persister read another schema after clearing the identity map'
        session.clear()
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'codecTenantB')

        then:
        session.retrieve(CompanyB, company.id) == null
        session.createQuery(CompanyB).list().isEmpty()

        when:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'codecTenantA')

        then:
        session.createQuery(CompanyB).list()*.id == [company.id]

        cleanup:
        session?.disconnect()
        datastore.mongoClient.getDatabase('codecTenantA').drop()
    }

    void "Test each tenant is still resolved after the datastore is checkpointed and restored"() {
        given: "a tenant database on the server"
        datastore.mongoClient.getDatabase('test1').getCollection('restoreMarker').insertOne(new Document('marker', true))

        when: "the datastore is stopped for a checkpoint, which closes its client, and started again after the restore"
        datastore.stop()
        datastore.start()

        and: "each tenant is iterated over, which lists every database on the server"
        List<String> tenantIds = []
        CompanyB.eachTenant { String tenantId ->
            tenantIds << tenantId
        }

        then: "they are listed through the replacement client rather than the one the checkpoint closed"
        'test1' in tenantIds

        cleanup:
        datastore.mongoClient.getDatabase('test1').getCollection('restoreMarker').drop()
    }

    List getDomainClasses() {
        [City, CompanyB]
    }

}

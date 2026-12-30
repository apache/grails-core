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

package org.grails.datastore.gorm.mongo.multitenancy

import com.mongodb.MongoBulkWriteException
import grails.gorm.MultiTenant
import grails.mongodb.MongoEntity
import grails.persistence.Entity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.bson.Document
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoSettings
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Unroll
import spock.util.environment.RestoreSystemProperties

/**
 * A detached instance with an assigned id only updates a row of the current tenant
 */
@RestoreSystemProperties
class AssignedIdDetachedMultiTenancySpec extends AutoStartedMongoSpec {

    @Shared
    @AutoCleanup
    MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        Map config = [
                'grails.gorm.multiTenancy.mode'               : 'DISCRIMINATOR',
                'grails.gorm.multiTenancy.tenantResolverClass': SystemPropertyTenantResolver,
                (MongoSettings.SETTING_URL)                   : "mongodb://${mongoHost}:${mongoPort}/detachedTenantDb" as String,
        ]
        this.datastore = new MongoDatastore(config, Crate)
    }

    void setup() {
        Crate.DB.drop()
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'own')
    }

    @Unroll
    void '#method of an instance loaded for another tenant does not write over its row, current tenant #current'() {
        given:
        Crate.DB.getCollection('crate').insertOne(new Document('_id', 'C1').append('title', 'Theirs').append('tenantId', 'other').append('version', 0L))
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'other')
        Crate crate = Crate.withNewSession { Crate.get('C1') }
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, current)

        when:
        Crate.withNewSession {
            crate.title = 'Mine'
            crate."$method"(flush: true)
        }

        then:
        thrown(MongoBulkWriteException)
        Crate.DB.getCollection('crate').find().first().getString('title') == 'Theirs'

        where:
        method  | current
        'save'  | 'own'
        'merge' | 'own'
        'save'  | ConnectionSource.DEFAULT
        'merge' | ConnectionSource.DEFAULT
    }

    void 'save of a detached instance of the current tenant inserts it, as before'() {
        given:
        Crate.withNewSession {
            Crate crate = new Crate(title: 'Old')
            crate.id = 'C2'
            crate.save(flush: true)
        }
        Crate loaded = Crate.withNewSession { Crate.get('C2') }

        when:
        Crate.withNewSession {
            loaded.title = 'New'
            loaded.save(flush: true)
        }

        then: 'tenants share the collection, so the detached update does not apply'
        thrown(MongoBulkWriteException)
        Crate.DB.getCollection('crate').find().first().getString('title') == 'Old'
    }
}

@Entity
class Crate implements MongoEntity<Crate>, MultiTenant<Crate> {
    String id
    String title
    String tenantId

    static mapping = {
        id generator: 'assigned'
    }
}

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

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The startup check of an association from a multi tenant entity to an entity that a tenant schema does not map must not refuse a
 * layout that the binder maps: a collection that a class-level type registration binds as a basic value, a target that an XML
 * mapping resource maps on every connection, and a target in the hierarchy of the owner when no tenant exists yet.
 */
@Issue('https://github.com/apache/grails-core/issues/14345')
class SchemaTenantAssociationCompatSpec extends Specification {

    private static HibernateDatastore start(String resolver, Map extra, Class... classes) {
        Map config = [
            (Settings.SETTING_DB_CREATE)                 : 'create-drop',
            'dataSource.url'                             : "jdbc:h2:mem:schemaTenantCompat${System.nanoTime()};LOCK_TIMEOUT=10000",
            'grails.gorm.multiTenancy.mode'              : 'SCHEMA',
            'grails.gorm.multiTenancy.tenantResolverClass': resolver
        ]
        config.putAll(extra)
        new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), classes)
    }

    @Unroll
    void "an owner whose collection a class-level type registration binds as a basic value starts #tenants"() {
        when:
        HibernateDatastore datastore = start(resolver, [:], CompatSerialOwner, CompatSerialTarget)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        tenants                      | resolver
        'with the tenant schemas known' | KnownTenantsResolver.name
        'with no tenant at startup'     | StaNoTenantsResolver.name
    }

    void "a class-level type registration from the default mapping binds the collection as a basic value too"() {
        when:
        HibernateDatastore datastore = start(KnownTenantsResolver.name,
                ['grails.gorm.default.mapping': { 'user-type'(class: Set, type: 'serializable') }], CompatDefaultSerialOwner, CompatSerialTarget)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()
    }

    @Unroll
    void "an owner pointing at a target that an XML mapping resource maps starts #tenants"() {
        when:
        HibernateDatastore datastore = start(resolver, ['hibernate.mappingLocations': [new ClassPathResource('schematenant/CompatXmlTarget.hbm.xml')] as Resource[]],
                CompatXmlOwner, CompatXmlTarget)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        tenants                      | resolver
        'with the tenant schemas known' | KnownTenantsResolver.name
        'with no tenant at startup'     | StaNoTenantsResolver.name
    }

    @Unroll
    void "an owner pointing at a target that a namespace-qualified XML mapping resource maps starts #tenants"() {
        when:
        HibernateDatastore datastore = start(resolver, ['hibernate.mappingLocations': [new ClassPathResource('schematenant/CompatPrefixedXmlTarget.hbm.xml')] as Resource[]],
                CompatPrefixedXmlOwner, CompatPrefixedXmlTarget)
        if (resolver == StaNoTenantsResolver.name) {
            datastore.addTenantForSchema('tenant1')
        }

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        tenants                         | resolver
        'with the tenant schemas known' | KnownTenantsResolver.name
        'with no tenant at startup'     | StaNoTenantsResolver.name
    }

    void "the same owner and target are still refused without the XML mapping resource"() {
        when:
        start(KnownTenantsResolver.name, [:], CompatXmlOwner, CompatXmlTarget)

        then:
        ConfigurationException e = thrown()
        e.message.contains('CompatXmlOwner.target -> CompatXmlTarget')
    }

    void "with no tenant at startup, an owner pointing at a default-only root of its own hierarchy starts, and tenants can be added"() {
        when:
        HibernateDatastore datastore = start(StaNoTenantsResolver.name, [:], CompatSharedRoot, CompatTenantChild)
        datastore.addTenantForSchema('tenant1')
        datastore.addTenantForSchema('tenant2')

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()
    }

    void "with no tenant at startup, an owner pointing at a default-only entity outside its hierarchy is still refused"() {
        when:
        start(StaNoTenantsResolver.name, [:], CompatSharedRoot, CompatOutsideOwner, CompatOutsideTarget)

        then:
        ConfigurationException e = thrown()
        e.message.contains('CompatOutsideOwner.target -> CompatOutsideTarget')
    }
}

@Entity
class CompatSerialTarget {
    String name
}

@Entity
class CompatSerialOwner implements MultiTenant<CompatSerialOwner> {
    String name
    Set<CompatSerialTarget> targets
    static hasMany = [targets: CompatSerialTarget]
    static mapping = {
        'user-type'(class: Set, type: 'serializable')
    }
}

@Entity
class CompatDefaultSerialOwner implements MultiTenant<CompatDefaultSerialOwner> {
    String name
    Set<CompatSerialTarget> targets
    static hasMany = [targets: CompatSerialTarget]
}

@Entity
class CompatXmlTarget {
    String name
}

@Entity
class CompatXmlOwner implements MultiTenant<CompatXmlOwner> {
    String name
    CompatXmlTarget target
}

@Entity
class CompatPrefixedXmlTarget {
    String name
}

@Entity
class CompatPrefixedXmlOwner implements MultiTenant<CompatPrefixedXmlOwner> {
    String name
    CompatPrefixedXmlTarget target
}

@Entity
class CompatSharedRoot {
    String name
}

@Entity
class CompatTenantChild extends CompatSharedRoot implements MultiTenant<CompatTenantChild> {
    CompatSharedRoot linkedRoot
}

@Entity
class CompatOutsideTarget {
    String name
}

@Entity
class CompatOutsideOwner implements MultiTenant<CompatOutsideOwner> {
    String name
    CompatOutsideTarget target
}

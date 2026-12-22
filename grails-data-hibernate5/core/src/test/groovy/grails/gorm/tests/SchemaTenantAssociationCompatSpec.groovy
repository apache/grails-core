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
import org.grails.orm.hibernate.cfg.HibernateMappingContextConfiguration
import org.hibernate.MappingException
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.InputStreamResource
import org.springframework.core.io.Resource
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The refusal of an association from a multi tenant entity to an entity that a tenant schema does not map must not refuse a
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

    @Unroll
    void "an owner pointing at a target that a JPA orm.xml maps #layout starts #tenants"() {
        when:
        HibernateDatastore datastore = start(resolver, ['hibernate.mappingLocations': [new ClassPathResource(xml)] as Resource[]], owner, target)
        if (resolver == StaNoTenantsResolver.name) {
            datastore.addTenantForSchema('tenant1')
        }

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        layout                              | tenants                         | resolver                    | xml                                         | owner                    | target
        'with a package element'            | 'with the tenant schemas known' | KnownTenantsResolver.name   | 'schematenant/CompatOrmXmlTarget.orm.xml'       | CompatOrmXmlOwner       | CompatOrmXmlTarget
        'with a package element'            | 'with no tenant at startup'     | StaNoTenantsResolver.name   | 'schematenant/CompatOrmXmlTarget.orm.xml'       | CompatOrmXmlOwner       | CompatOrmXmlTarget
        'with the class named in full'      | 'with the tenant schemas known' | KnownTenantsResolver.name   | 'schematenant/CompatOrmQualifiedTarget.orm.xml' | CompatOrmQualifiedOwner | CompatOrmQualifiedTarget
        'with the class named in full'      | 'with no tenant at startup'     | StaNoTenantsResolver.name   | 'schematenant/CompatOrmQualifiedTarget.orm.xml' | CompatOrmQualifiedOwner | CompatOrmQualifiedTarget
        'with no namespace'                 | 'with the tenant schemas known' | KnownTenantsResolver.name   | 'schematenant/CompatOrmNoNamespaceTarget.orm.xml' | CompatOrmNoNamespaceOwner | CompatOrmNoNamespaceTarget
        'with no namespace'                 | 'with no tenant at startup'     | StaNoTenantsResolver.name   | 'schematenant/CompatOrmNoNamespaceTarget.orm.xml' | CompatOrmNoNamespaceOwner | CompatOrmNoNamespaceTarget
        'in the legacy namespace'           | 'with the tenant schemas known' | KnownTenantsResolver.name   | 'schematenant/CompatOrmLegacyTarget.orm.xml'    | CompatOrmLegacyOwner    | CompatOrmLegacyTarget
        'in the legacy namespace'           | 'with no tenant at startup'     | StaNoTenantsResolver.name   | 'schematenant/CompatOrmLegacyTarget.orm.xml'    | CompatOrmLegacyOwner    | CompatOrmLegacyTarget
    }

    @Unroll
    void "an owner in a hierarchy that #hierarchy, pointing at #target, #outcome #tenants"() {
        given:
        HibernateDatastore datastore = null
        MappingException failure = null

        when:
        try {
            datastore = start(resolver, [:], owner, root, targetClass)
            if (resolver == StaNoTenantsResolver.name) {
                datastore.addTenantForSchema('tenant1')
            }
        } catch (MappingException e) {
            failure = e
        }

        then:
        (failure != null) == refused
        !refused || (failure.message.contains('could not map the tenant schema') && failure.message.contains(targetClass.simpleName))

        cleanup:
        datastore?.close()

        where:
        [hierarchy, target, tenants, resolver, root, owner, targetClass, refused] << layoutRows()
        ownerName = owner.simpleName
        outcome = refused ? 'is refused' : 'starts'
    }

    private static List layoutRows() {
        List rows = []
        [
            ['maps only the default connection', 'an entity of the default connection', CompatDefRoot, CompatDefSub, CompatDefTarget, false],
            ['maps only the default connection', 'a multi tenant entity', CompatDefRoot, CompatDefMtSub, CompatDefMtTarget, false],
            ['maps every connection', 'an entity of the default connection', CompatAllRoot, CompatAllSub, CompatDefTarget, true],
            ['has a multi tenant root', 'an entity of the default connection', CompatMtRoot, CompatMtSub, CompatDefTarget, true],
        ].each { List layout ->
            [['with the tenant schemas known', KnownTenantsResolver.name], ['with no tenant at startup', StaNoTenantsResolver.name]].each { List known ->
                boolean refused = layout[5]
                rows << [layout[0], layout[1], known[0], known[1], layout[2], layout[3], layout[4], refused]
            }
        }
        rows
    }

    @Unroll
    void "an owner that #kind maps, with the association that its GORM class declares left out, starts #tenants"() {
        when:
        HibernateDatastore datastore = start(resolver, ['hibernate.mappingLocations': [new ClassPathResource(xml)] as Resource[]], owner, CompatPartialPlainTarget)
        if (resolver == StaNoTenantsResolver.name) {
            datastore.addTenantForSchema('tenant1')
        }

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        kind                  | tenants                         | resolver                  | xml                                       | owner
        'a Hibernate mapping' | 'with the tenant schemas known' | KnownTenantsResolver.name | 'schematenant/CompatPartialXmlOwner.hbm.xml' | CompatPartialXmlOwner
        'a Hibernate mapping' | 'with no tenant at startup'     | StaNoTenantsResolver.name | 'schematenant/CompatPartialXmlOwner.hbm.xml' | CompatPartialXmlOwner
        'a JPA orm.xml'       | 'with the tenant schemas known' | KnownTenantsResolver.name | 'schematenant/CompatPartialOrmOwner.orm.xml' | CompatPartialOrmOwner
        'a JPA orm.xml'       | 'with no tenant at startup'     | StaNoTenantsResolver.name | 'schematenant/CompatPartialOrmOwner.orm.xml' | CompatPartialOrmOwner
    }

    void "with no tenant at startup, an owner pointing at a target of the default and a named connection starts, and that tenant can be added"() {
        when:
        HibernateDatastore datastore = start(StaNoTenantsResolver.name, ['dataSources.tenant1.url': "jdbc:h2:mem:schemaTenantNamed${System.nanoTime()};LOCK_TIMEOUT=10000"],
                CompatNamedOwner, CompatDefaultAndNamedTarget)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()
    }

    @Unroll
    void "with no tenant at startup, an owner pointing at a target of #connections starts, as on 7.0.x, and a tenant added later is refused"() {
        when:
        HibernateDatastore datastore = start(StaNoTenantsResolver.name, [:], owner, target)

        then:
        noExceptionThrown()

        when:
        datastore.addTenantForSchema('tenant1')

        then:
        MappingException e = thrown()
        e.message.contains('could not map the tenant schema [tenant1]')
        e.message.contains(target.simpleName)

        cleanup:
        datastore?.close()

        where:
        connections                   | owner                  | target
        'only the default connection' | CompatDefaultOnlyOwner | CompatDefaultOnlyTarget
    }

    private static byte[] mappingBytes(String name) {
        new ClassPathResource("schematenant/${name}".toString()).inputStream.withCloseable { it.bytes }
    }

    /** Where the mapping of the target comes from, what that source maps, and whether the start is refused by Hibernate. */
    private static final Map<String, List> MAPPING_SOURCES = [
        'a readable file that maps the target'                          : [{ -> ['hibernate.mappingLocations': [new ClassPathResource('schematenant/CompatXmlTarget.hbm.xml')] as Resource[]] }, true],
        'a readable file that maps another class'                       : [{ -> ['hibernate.mappingLocations': [new ClassPathResource('schematenant/CompatPrefixedXmlTarget.hbm.xml')] as Resource[]] }, false],
        'a stream that maps the target, which can be read once'         : [{ -> ['hibernate.mappingLocations': [new InputStreamResource(new ByteArrayInputStream(mappingBytes('CompatXmlTarget.hbm.xml')))] as Resource[]] }, true],
        'a stream that maps another class, which can be read once'      : [{ -> ['hibernate.mappingLocations': [new InputStreamResource(new ByteArrayInputStream(mappingBytes('CompatPrefixedXmlTarget.hbm.xml')))] as Resource[]] }, true],
        'a configuration class of the application that maps the target' : [{ -> ['hibernate.configClass': CompatRegisteringConfiguration] }, true],
        'the default configuration class and no mapping'                : [{ -> ['hibernate.configClass': HibernateMappingContextConfiguration] }, false],
        'no mapping resource'                                           : [{ -> [:] }, false],
    ].asImmutable()

    @Unroll
    void "with #source, an owner pointing at the target starts: #starts, #tenants"() {
        when:
        HibernateDatastore datastore = null
        MappingException refused = null
        try {
            datastore = start(resolver, MAPPING_SOURCES[source][0].call() as Map, CompatXmlOwner, CompatXmlTarget)
        } catch (MappingException e) {
            refused = e
        }

        then: 'with no tenant at startup nothing is mapped yet, and with the tenant schemas known a source that maps the target starts and any other is refused by Hibernate'
        (refused == null) == starts
        refused == null || (refused.message.contains('could not map the tenant schema') && refused.message.contains('CompatXmlTarget'))

        cleanup:
        datastore?.close()

        where:
        // a stream is read once, so it maps nothing on a connection that is built after the default one: the connection of each tenant schema
        // opens it again and fails to load it, so a stream is tried only where no tenant schema is known at startup
        [source, resolver] << [MAPPING_SOURCES.keySet().toList(), [KnownTenantsResolver.name, StaNoTenantsResolver.name]].combinations()
                .findAll { String sourceName, String resolverName -> !(sourceName.contains('which can be read once') && resolverName == KnownTenantsResolver.name) }
        starts = resolver == StaNoTenantsResolver.name || MAPPING_SOURCES[source][1]
        tenants = resolver == KnownTenantsResolver.name ? 'with the tenant schemas known' : 'with no tenant at startup'
    }

    void "a mapping resource that does not exist fails at the load of the mapping, with a ConfigurationException, not as an unmapped class"() {
        when:
        start(KnownTenantsResolver.name, ['hibernate.mappingLocations': [new ClassPathResource('schematenant/DoesNotExist.hbm.xml')] as Resource[]],
                CompatXmlOwner, CompatXmlTarget)

        then:
        ConfigurationException e = thrown()
        e.message.contains('Cannot configure Hibernate config for location')
    }

    void "a hasOne to a target that no tenant schema maps keeps the message of Hibernate, as on 7.0.x"() {
        when:
        start(KnownTenantsResolver.name, [:], CompatHasOneOwner, CompatHasOneTarget)

        then: 'only a failure that reports an unmapped class gets the message that names the schema'
        MappingException e = thrown()
        e.message.contains('persistent class not known')
        e.message.contains('CompatHasOneTarget')
        !e.message.contains('could not map the tenant schema')
    }

    void "the same owner and target are still refused without the XML mapping resource"() {
        when:
        start(KnownTenantsResolver.name, [:], CompatXmlOwner, CompatXmlTarget)

        then:
        MappingException e = thrown()
        e.message.contains('could not map the tenant schema')
        e.message.contains('CompatXmlTarget')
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

    void "with no tenant at startup, an owner pointing at a default-only entity outside its hierarchy starts, as on 7.0.x, and a tenant added later is refused"() {
        when:
        HibernateDatastore datastore = start(StaNoTenantsResolver.name, [:], CompatSharedRoot, CompatOutsideOwner, CompatOutsideTarget)

        then:
        noExceptionThrown()

        when:
        datastore.addTenantForSchema('tenant1')

        then:
        MappingException e = thrown()
        e.message.contains('could not map the tenant schema [tenant1]')
        e.message.contains('CompatOutsideTarget')

        cleanup:
        datastore?.close()
    }

    void "with no tenant at startup, a three-level hierarchy whose middle class names only the default connection starts, as on 7.0.x, and tenants can be added"() {
        when:
        HibernateDatastore datastore = start(StaNoTenantsResolver.name, [:], CompatHRoot, CompatHMid, CompatHLeaf, CompatHTarget)
        datastore.addTenantForSchema('tenant1')
        datastore.addTenantForSchema('tenant2')

        then: 'the binder maps a subclass on a connection only when the class above it is mapped there too, so no tenant schema maps the leaf, and 7.0.x starts'
        noExceptionThrown()

        cleanup:
        datastore?.close()
    }
}

@Entity
class CompatHRoot {
    String name

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class CompatHMid extends CompatHRoot {
    static mapping = {
        datasource 'default'
    }
}

@Entity
class CompatHLeaf extends CompatHMid implements MultiTenant<CompatHLeaf> {
    CompatHTarget target
}

@Entity
class CompatHTarget {
    String name
}

class CompatRegisteringConfiguration extends HibernateMappingContextConfiguration {
    CompatRegisteringConfiguration() {
        addInputStream(new ByteArrayInputStream(new ClassPathResource('schematenant/CompatXmlTarget.hbm.xml').inputStream.withCloseable { it.bytes }))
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
class CompatHasOneOwner implements MultiTenant<CompatHasOneOwner> {
    String name

    static hasOne = [target: CompatHasOneTarget]
}

@Entity
class CompatHasOneTarget {
    String name
    CompatHasOneOwner owner
}

@Entity
class CompatOutsideOwner implements MultiTenant<CompatOutsideOwner> {
    String name
    CompatOutsideTarget target
}

@Entity
class CompatOrmXmlTarget {
    String name
}

@Entity
class CompatOrmXmlOwner implements MultiTenant<CompatOrmXmlOwner> {
    String name
    CompatOrmXmlTarget target
}

@Entity
class CompatOrmNoNamespaceTarget {
    String name
}

@Entity
class CompatOrmNoNamespaceOwner implements MultiTenant<CompatOrmNoNamespaceOwner> {
    String name
    CompatOrmNoNamespaceTarget target
}

@Entity
class CompatOrmLegacyTarget {
    String name
}

@Entity
class CompatOrmLegacyOwner implements MultiTenant<CompatOrmLegacyOwner> {
    String name
    CompatOrmLegacyTarget target
}

@Entity
class CompatDefTarget {
    String name
}

@Entity
class CompatDefMtTarget implements MultiTenant<CompatDefMtTarget> {
    String name
}

@Entity
class CompatDefRoot {
    String name
}

@Entity
class CompatDefSub extends CompatDefRoot implements MultiTenant<CompatDefSub> {
    CompatDefTarget target
}

@Entity
class CompatDefMtSub extends CompatDefRoot implements MultiTenant<CompatDefMtSub> {
    CompatDefMtTarget target
}

@Entity
class CompatAllRoot {
    String name
    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class CompatAllSub extends CompatAllRoot implements MultiTenant<CompatAllSub> {
    CompatDefTarget target
}

@Entity
class CompatMtRoot implements MultiTenant<CompatMtRoot> {
    String name
}

@Entity
class CompatMtSub extends CompatMtRoot {
    CompatDefTarget target
}

@Entity
class CompatOrmQualifiedTarget {
    String name
}

@Entity
class CompatOrmQualifiedOwner implements MultiTenant<CompatOrmQualifiedOwner> {
    String name
    CompatOrmQualifiedTarget target
}

@Entity
class CompatPartialPlainTarget {
    String name
}

@Entity
class CompatPartialXmlOwner implements MultiTenant<CompatPartialXmlOwner> {
    String name
    CompatPartialPlainTarget target
}

@Entity
class CompatPartialOrmOwner implements MultiTenant<CompatPartialOrmOwner> {
    String name
    CompatPartialPlainTarget target
}

@Entity
class CompatDefaultAndNamedTarget {
    String name
    static mapping = {
        datasources(['default', 'tenant1'])
    }
}

@Entity
class CompatNamedOwner implements MultiTenant<CompatNamedOwner> {
    String name
    CompatDefaultAndNamedTarget target
}

@Entity
class CompatDefaultOnlyTarget {
    String name
    static mapping = {
        datasources(['default'])
    }
}

@Entity
class CompatDefaultOnlyOwner implements MultiTenant<CompatDefaultOnlyOwner> {
    String name
    CompatDefaultOnlyTarget target
}

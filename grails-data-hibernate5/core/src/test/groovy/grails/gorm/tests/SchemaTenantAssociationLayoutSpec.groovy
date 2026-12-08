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
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.multitenancy.AllTenantsResolver
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

/**
 * With SCHEMA multi-tenancy a tenant schema maps the multi tenant entities and the others only when they use every
 * connection. The startup check must refuse exactly the associations that have nothing to refer to, so each layout
 * a mapping can declare for the target is tried: the ones that reach the tenant schemas must start.
 */
@Issue('https://github.com/apache/grails-core/issues/14345')
class SchemaTenantAssociationLayoutSpec extends Specification {

    private static HibernateDatastore start(Class... classes) {
        startWith([:], classes)
    }

    private static HibernateDatastore startWith(Map extra, Class... classes) {
        Map config = [
            (Settings.SETTING_DB_CREATE)                 : 'create-drop',
            'dataSource.url'                             : "jdbc:h2:mem:schemaTenantLayout${System.nanoTime()};LOCK_TIMEOUT=10000",
            'grails.gorm.multiTenancy.mode'              : 'SCHEMA',
            'grails.gorm.multiTenancy.tenantResolverClass': 'org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver'
        ]
        config.putAll(extra)
        new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), classes)
    }

    @Unroll
    void "an owner of a multi tenant entity pointing at a target #layout is refused at startup"() {
        when:
        start(*classes)

        then:
        ConfigurationException e = thrown()
        e.message.contains(classes[0].simpleName)

        where:
        layout                          | classes
        'with no datasource declared'   | [LayoutOwnerNone, LayoutTargetNone]
    }

    @Unroll
    void "an owner of a multi tenant entity pointing at a target #layout starts"() {
        when:
        HibernateDatastore datastore = start(*classes)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        layout                                                   | classes
        'that declares datasource ALL'                           | [LayoutOwnerAll, LayoutTargetAll]
        'that declares datasources with only ALL'                | [LayoutOwnerAllList, LayoutTargetAllList]
        'that is a subclass of a root using every connection'    | [LayoutOwnerChild, LayoutAllRoot, LayoutAllChild]
        'that is the root of a hierarchy using every connection' | [LayoutOwnerRoot, LayoutAllRoot, LayoutAllChild]
        'that is mapped by a JPA annotation and lists no datasource' | [LayoutOwnerJpa, LayoutJpaTarget]
    }

    private static HibernateDatastore startWithTenants(Class... classes) {
        startWith(['grails.gorm.multiTenancy.tenantResolverClass': KnownTenantsResolver.name], classes)
    }

    @Unroll
    void "with the tenant schemas known, an owner pointing at a target that #layout starts"() {
        when:
        HibernateDatastore datastore = startWithTenants(*classes)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        layout                                          | classes
        'lists the default connection and the tenant'   | [KnownOwnerDefaultAndTenant, KnownTargetDefaultAndTenant]
        'declares datasource ALL'                       | [KnownOwnerAll, KnownTargetAll]
        'is mapped by a JPA annotation and lists no datasource' | [KnownOwnerJpa, KnownJpaTarget]
    }

    @Unroll
    void "with the tenant schemas known, an owner pointing at a target that #layout is refused at startup"() {
        when:
        startWithTenants(*classes)

        then:
        ConfigurationException e = thrown()
        e.message.contains(classes[0].simpleName)

        where:
        layout                                                  | classes
        'lists only the default connection'                     | [KnownOwnerDefaultOnly, KnownTargetDefaultOnly]
        'lists the default connection and another tenant'       | [KnownOwnerOtherTenant, KnownTargetOtherTenant]
    }

    void "with the tenant schemas known, an owner pointing at a target that lists only the tenant schema does not start"() {
        when: 'the default connection also maps the owner, and not the target; Hibernate refuses it before the schema check runs'
        startWithTenants(KnownOwnerTenantOnly, KnownTargetTenantOnly)

        then:
        thrown(Exception)
    }

    @Unroll
    void "with the tenant schemas known, an owner whose collection of a default-only target is bound as #binding starts"() {
        when:
        HibernateDatastore datastore = startWithTenants(*classes)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()

        where:
        binding                                         | classes
        'a serialized basic value by its own mapping'   | [KnownSerialOwner, KnownSerialTarget]
        'a serialized basic value by the class mapping' | [KnownSerialClassOwner, KnownSerialTarget]
    }

    void "with the tenant schemas known, an owner whose collection of a default-only target is a relationship is still refused"() {
        when:
        startWithTenants(KnownRelationOwner, KnownSerialTarget)

        then:
        ConfigurationException e = thrown()
        e.message.contains('KnownRelationOwner.items -> KnownSerialTarget')
    }

    void "an owner of a multi tenant entity pointing at a target that uses every connection through the default mapping starts"() {
        when:
        HibernateDatastore datastore = startWith(['grails.gorm.default.mapping': { datasource 'ALL' }],
                LayoutOwnerDefault, LayoutTargetDefault)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()
    }

    private static String startWithoutTenants(Object setting, List<String> logged, Class... classes) {
        PrintStream previousErrorStream = System.err
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        PrintStream errorStream = new PrintStream(output, true, 'UTF-8')
        System.setErr(errorStream)
        HibernateDatastore datastore = null
        try {
            Map extra = ['grails.gorm.multiTenancy.tenantResolverClass': NoTenantsYetResolver.name]
            if (setting != null) {
                extra['grails.gorm.multiTenancy.checkAssociationsWithoutTenantSchemas'] = setting
            }
            datastore = startWith(extra, classes)
            return 'starts'
        }
        catch (ConfigurationException e) {
            return 'refused: ' + e.message
        }
        finally {
            System.setErr(previousErrorStream)
            errorStream.close()
            logged << output.toString('UTF-8')
            datastore?.close()
        }
    }

    @Unroll
    void "with the setting #description and a resolver that returns no tenant, an owner pointing at a default-only target #outcome"() {
        given:
        List<String> logged = []

        when:
        String result = startWithoutTenants(setting, logged, NoTenantsOwner, NoTenantsTarget)

        then:
        result.startsWith(expected)
        logged[0].contains('checkAssociationsWithoutTenantSchemas is explicitly false') == warns

        where:
        setting | description | expected  | outcome                      | warns
        null    | 'unset'     | 'starts'  | 'starts'                     | false
        false   | 'false'     | 'starts'  | 'starts, with a warning'     | true
        true    | 'true'      | 'refused' | 'is refused at startup'      | false
    }

    void "with the setting true, a resolver that returns no tenant starts when the target is mapped on every connection"() {
        given:
        List<String> logged = []

        expect:
        startWithoutTenants(true, logged, NoTenantsOwnerAll, NoTenantsTargetAll) == 'starts'
    }
}

@Entity
class LayoutTargetNone {
    String name
}

@Entity
class LayoutOwnerNone implements MultiTenant<LayoutOwnerNone> {
    String name
    LayoutTargetNone target
}

@Entity
class LayoutTargetAll {
    String name
    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class LayoutOwnerAll implements MultiTenant<LayoutOwnerAll> {
    String name
    LayoutTargetAll target
}

@Entity
class LayoutTargetAllList {
    String name
    static mapping = {
        datasources(['ALL'])
    }
}

@Entity
class LayoutOwnerAllList implements MultiTenant<LayoutOwnerAllList> {
    String name
    LayoutTargetAllList target
}

@Entity
class LayoutAllRoot {
    String name
    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class LayoutAllChild extends LayoutAllRoot {
    String extra
}

@Entity
class LayoutOwnerChild implements MultiTenant<LayoutOwnerChild> {
    String name
    LayoutAllChild target
}

@Entity
class LayoutOwnerRoot implements MultiTenant<LayoutOwnerRoot> {
    String name
    LayoutAllRoot target
}

@Entity
class LayoutTargetDefault {
    String name
}

@Entity
class LayoutOwnerDefault implements MultiTenant<LayoutOwnerDefault> {
    String name
    LayoutTargetDefault target
}

@jakarta.persistence.Entity
class LayoutJpaTarget {
    @jakarta.persistence.Id
    Long id
    String name
}

@Entity
class LayoutOwnerJpa implements MultiTenant<LayoutOwnerJpa> {
    String name
    LayoutJpaTarget target
}

@jakarta.persistence.Entity
class KnownJpaTarget {
    @jakarta.persistence.Id
    Long id
    String name
}

@Entity
class KnownOwnerJpa implements MultiTenant<KnownOwnerJpa> {
    String name
    KnownJpaTarget target
}

@Entity
class KnownSerialTarget implements Serializable {
    String name
    static mapping = {
        datasources(['default'])
    }
}

@Entity
class KnownSerialOwner implements MultiTenant<KnownSerialOwner> {
    String name
    Set<KnownSerialTarget> items
    static hasMany = [items: KnownSerialTarget]
    static mapping = {
        items type: 'serializable'
    }
}

@Entity
class KnownSerialClassOwner implements MultiTenant<KnownSerialClassOwner> {
    String name
    Set<KnownSerialTarget> items
    static hasMany = [items: KnownSerialTarget]
    static mapping = {
        'user-type'(class: Set, type: 'serializable')
    }
}

@Entity
class KnownRelationOwner implements MultiTenant<KnownRelationOwner> {
    String name
    Set<KnownSerialTarget> items
    static hasMany = [items: KnownSerialTarget]
}

class KnownTenantsResolver implements AllTenantsResolver {
    @Override
    Serializable resolveTenantIdentifier() {
        'tenant1'
    }

    @Override
    Iterable<Serializable> resolveTenantIds() {
        ['tenant1']
    }
}

@Entity
class KnownTargetDefaultAndTenant {
    String name
    static mapping = {
        datasources(['default', 'tenant1'])
    }
}

@Entity
class KnownOwnerDefaultAndTenant implements MultiTenant<KnownOwnerDefaultAndTenant> {
    String name
    KnownTargetDefaultAndTenant target
}

@Entity
class KnownTargetTenantOnly {
    String name
    static mapping = {
        datasources(['tenant1'])
    }
}

@Entity
class KnownOwnerTenantOnly implements MultiTenant<KnownOwnerTenantOnly> {
    String name
    KnownTargetTenantOnly target
}

@Entity
class KnownTargetAll {
    String name
    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class KnownOwnerAll implements MultiTenant<KnownOwnerAll> {
    String name
    KnownTargetAll target
}

@Entity
class KnownTargetDefaultOnly {
    String name
}

@Entity
class KnownOwnerDefaultOnly implements MultiTenant<KnownOwnerDefaultOnly> {
    String name
    KnownTargetDefaultOnly target
}

@Entity
class KnownTargetOtherTenant {
    String name
    static mapping = {
        datasources(['default', 'tenant2'])
    }
}

@Entity
class KnownOwnerOtherTenant implements MultiTenant<KnownOwnerOtherTenant> {
    String name
    KnownTargetOtherTenant target
}

class NoTenantsYetResolver implements AllTenantsResolver {
    @Override
    Serializable resolveTenantIdentifier() {
        'tenant1'
    }

    @Override
    Iterable<Serializable> resolveTenantIds() {
        []
    }
}

@Entity
class NoTenantsTarget {
    String name
}

@Entity
class NoTenantsOwner implements MultiTenant<NoTenantsOwner> {
    String name
    Set<NoTenantsTarget> items
    static hasMany = [items: NoTenantsTarget]
}

@Entity
class NoTenantsTargetAll {
    String name
    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class NoTenantsOwnerAll implements MultiTenant<NoTenantsOwnerAll> {
    String name
    NoTenantsTargetAll target
}

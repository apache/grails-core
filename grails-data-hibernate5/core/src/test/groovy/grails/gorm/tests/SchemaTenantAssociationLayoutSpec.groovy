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
import org.grails.datastore.mapping.multitenancy.TenantDataSourceConfig
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.hibernate.HibernateException
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.usertype.UserType
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types

/**
 * With SCHEMA multi-tenancy a tenant schema maps the multi tenant entities and the others only when they use every
 * connection. The refusal must cover exactly the associations that have nothing to refer to, so each layout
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
        e.message.contains(classes[1].simpleName)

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
        'declares datasource ALL'                       | [KnownOwnerAll, KnownTargetAll]
        'is mapped by a JPA annotation and lists no datasource' | [KnownOwnerJpa, KnownJpaTarget]
        'is a multi tenant entity that lists no datasource'     | [KnownOwnerToTenant, KnownTenantTarget]
        'is a multi tenant entity that excludes a schema that does not exist' | [KnownOwnerToOtherExcluded, KnownOtherExcludedTarget]
        'excludes the tenant schema, from an owner that excludes it too'      | [KnownOwnerExcludingBoth, KnownExcludingBothTarget]
        'lists DEFAULT and the tenant schema, the names being case-sensitive'    | [KnownOwnerDefaultAndTenant, KnownTargetDefaultAndTenant]
        'uses every datasource and excludes the tenant schema, from an owner that excludes it too' | [KnownOwnerExcludingAll, KnownAllExcludingTarget2]
        'is bound as a basic value through a custom type'                       | [KnownOwnerBasicType, KnownBasicTypeTarget]
        'is bound as a basic value through a serialized collection'             | [KnownOwnerSerialized, KnownSerializedTarget]
        'is a default only target, from an owner that is a subclass of a root excluding the tenant schema' | [KnownExcludedChild, KnownExcludedRoot, KnownTargetDefaultOnly]
        'is a JPA entity that is multi tenant and excludes the tenant schema'   | [KnownOwnerToJpaMultiTenant, KnownJpaMultiTenantExcluding]
    }

    @Unroll
    void "with the tenant schemas known, an owner pointing at a target that #layout is refused at startup"() {
        when:
        startWithTenants(*classes)

        then:
        ConfigurationException e = thrown()
        e.message.contains(classes[1].simpleName)

        where:
        layout                                                  | classes
        'lists only the default connection'                     | [KnownOwnerDefaultOnly, KnownTargetDefaultOnly]
        'is a multi tenant entity that excludes the tenant schema' | [KnownOwnerToExcludingTenant, KnownExcludingTenantTarget]
        'is a multi tenant entity mapped to every datasource that excludes the tenant schema' | [KnownOwnerToAllExcluding, KnownAllExcludingTarget]
        'is a multi tenant entity that lists the tenant schema and excludes it' | [KnownOwnerToListedExcluding, KnownListedExcludingTarget]
    }

    void "with the tenant schemas known, an owner pointing at a target that lists only the tenant schema does not start"() {
        when: 'the default connection also maps the owner, and not the target; Hibernate refuses it before the tenant schema is built'
        startWithTenants(KnownOwnerTenantOnly, KnownTargetTenantOnly)

        then:
        thrown(Exception)
    }

    void "with the tenant schemas known, an owner pointing at a target that excludes the default connection does not start"() {
        when: 'the default connection maps the owner, and not the target; Hibernate refuses it before the tenant schema is built'
        startWithTenants(KnownOwnerToDefaultExcluded, KnownDefaultExcludedTarget)

        then:
        thrown(Exception)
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
        datasources(['DEFAULT', 'tenant1'])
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
        datasources(['DEFAULT', 'tenant2'])
    }
}

@Entity
class KnownOwnerOtherTenant implements MultiTenant<KnownOwnerOtherTenant> {
    String name
    KnownTargetOtherTenant target
}

@Entity
class KnownTenantTarget implements MultiTenant<KnownTenantTarget> {
    String name
}

@Entity
class KnownOwnerToTenant implements MultiTenant<KnownOwnerToTenant> {
    String name
    KnownTenantTarget target
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownExcludingTenantTarget implements MultiTenant<KnownExcludingTenantTarget> {
    String name
}

@Entity
class KnownOwnerToExcludingTenant implements MultiTenant<KnownOwnerToExcludingTenant> {
    String name
    KnownExcludingTenantTarget target
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownAllExcludingTarget implements MultiTenant<KnownAllExcludingTarget> {
    String name

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class KnownOwnerToAllExcluding implements MultiTenant<KnownOwnerToAllExcluding> {
    String name
    KnownAllExcludingTarget target
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownListedExcludingTarget implements MultiTenant<KnownListedExcludingTarget> {
    String name

    static mapping = {
        datasources(['DEFAULT', 'tenant1'])
    }
}

@Entity
class KnownOwnerToListedExcluding implements MultiTenant<KnownOwnerToListedExcluding> {
    String name
    KnownListedExcludingTarget target
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['DEFAULT'])
class KnownDefaultExcludedTarget implements MultiTenant<KnownDefaultExcludedTarget> {
    String name
}

@Entity
class KnownOwnerToDefaultExcluded implements MultiTenant<KnownOwnerToDefaultExcluded> {
    String name
    KnownDefaultExcludedTarget target
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant2'])
class KnownOtherExcludedTarget implements MultiTenant<KnownOtherExcludedTarget> {
    String name
}

@Entity
class KnownOwnerToOtherExcluded implements MultiTenant<KnownOwnerToOtherExcluded> {
    String name
    KnownOtherExcludedTarget target
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownExcludingBothTarget implements MultiTenant<KnownExcludingBothTarget> {
    String name
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownOwnerExcludingBoth implements MultiTenant<KnownOwnerExcludingBoth> {
    String name
    KnownExcludingBothTarget target
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownAllExcludingTarget2 implements MultiTenant<KnownAllExcludingTarget2> {
    String name

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownOwnerExcludingAll implements MultiTenant<KnownOwnerExcludingAll> {
    String name
    KnownAllExcludingTarget2 target
}

@Entity
class KnownBasicTypeTarget {
    String name
}

class KnownBasicTypeTargetType implements UserType {
    @Override
    int[] sqlTypes() { [Types.VARCHAR] as int[] }

    @Override
    Class returnedClass() { KnownBasicTypeTarget }

    @Override
    boolean equals(Object x, Object y) throws HibernateException { x == y }

    @Override
    int hashCode(Object x) throws HibernateException { x.hashCode() }

    @Override
    Object nullSafeGet(ResultSet rs, String[] names, SharedSessionContractImplementor session, Object owner) throws HibernateException, SQLException {
        String name = rs.getString(names[0])
        name == null ? null : new KnownBasicTypeTarget(name: name)
    }

    @Override
    void nullSafeSet(PreparedStatement st, Object value, int index, SharedSessionContractImplementor session) throws HibernateException, SQLException {
        st.setString(index, value == null ? null : ((KnownBasicTypeTarget) value).name)
    }

    @Override
    Object deepCopy(Object value) throws HibernateException { value }

    @Override
    boolean isMutable() { false }

    @Override
    Serializable disassemble(Object value) throws HibernateException { (Serializable) value }

    @Override
    Object assemble(Serializable cached, Object owner) throws HibernateException { cached }

    @Override
    Object replace(Object original, Object target, Object owner) throws HibernateException { original }
}

@Entity
class KnownOwnerBasicType implements MultiTenant<KnownOwnerBasicType> {
    String name
    KnownBasicTypeTarget target

    static mapping = {
        target type: KnownBasicTypeTargetType
    }
}

@Entity
class KnownSerializedTarget implements Serializable {
    String name
}

@Entity
class KnownOwnerSerialized implements MultiTenant<KnownOwnerSerialized> {
    String name
    Set<KnownSerializedTarget> targets

    static hasMany = [targets: KnownSerializedTarget]
    static mapping = {
        targets type: 'serializable'
    }
}

@Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownExcludedRoot implements MultiTenant<KnownExcludedRoot> {
    String name
}

@Entity
class KnownExcludedChild extends KnownExcludedRoot {
    KnownTargetDefaultOnly target
}

@jakarta.persistence.Entity
@TenantDataSourceConfig(dataSourcesToExclude = ['tenant1'])
class KnownJpaMultiTenantExcluding implements MultiTenant<KnownJpaMultiTenantExcluding> {
    @jakarta.persistence.Id
    Long id
    String name
}

@Entity
class KnownOwnerToJpaMultiTenant implements MultiTenant<KnownOwnerToJpaMultiTenant> {
    String name
    KnownJpaMultiTenantExcluding target
}

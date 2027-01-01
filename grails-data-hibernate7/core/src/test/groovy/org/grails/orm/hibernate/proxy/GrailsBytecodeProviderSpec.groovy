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
package org.grails.orm.hibernate.proxy

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import groovy.transform.CompileStatic
import jakarta.persistence.AccessType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.Id

import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.annotations.AttributeAccessor
import org.hibernate.bytecode.enhance.spi.EnhancementContext
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.metamodel.internal.EntityInstantiatorPojoOptimized
import org.hibernate.metamodel.internal.EntityInstantiatorPojoStandard
import org.hibernate.property.access.internal.PropertyAccessStrategyBasicImpl
import org.hibernate.property.access.spi.Getter
import org.hibernate.property.access.spi.GetterMethodImpl
import org.hibernate.property.access.spi.PropertyAccess
import org.hibernate.property.access.spi.PropertyAccessStrategy
import org.hibernate.property.access.spi.Setter
import org.hibernate.property.access.spi.SetterMethodImpl
import org.hibernate.proxy.HibernateProxy
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Subject

class GrailsBytecodeProviderSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            ProviderProxyEntity, ProviderOptimizedEntity, ProviderFieldAccessEntity, ProviderCustomAccessorEntity)

    @Subject
    GrailsBytecodeProvider provider = new GrailsBytecodeProvider()

    def "provider can be instantiated and returns non-null proxyHelper"() {
        expect:
        provider != null
        provider.proxyHelper != null
    }

    def "exposes the ByteBuddyState its proxy helper loads proxy classes through"() {
        expect:
        provider.byteBuddyState != null
    }

    def "two proxy factories built from the same provider share the generated proxy class"() {
        given: 'a session factory the factories only ask for their properties'
        def sessionFactory = Mock(SessionFactoryImplementor) {
            getProperties() >> [:]
        }
        def session = datastore.sessionFactory.openSession() as SharedSessionContractImplementor

        when: 'each factory builds and instantiates the proxy class for the same Groovy entity'
        def first = provider.getProxyFactoryFactory().buildProxyFactory(sessionFactory) as ByteBuddyGroovyProxyFactory
        def second = provider.getProxyFactoryFactory().buildProxyFactory(sessionFactory) as ByteBuddyGroovyProxyFactory
        first.postInstantiate(ProviderProxyEntity.name, ProviderProxyEntity, [HibernateProxy] as Set, null, null, null)
        second.postInstantiate(ProviderProxyEntity.name, ProviderProxyEntity, [HibernateProxy] as Set, null, null, null)

        then: 'the wrapper is cached in the shared ByteBuddyState, so both factories use one class'
        !first.is(second)
        classOf(first.getProxy(1L, session)).is(classOf(second.getProxy(1L, session)))

        cleanup:
        session?.close()
    }

    def "getProxyFactoryFactory returns GrailsProxyFactoryFactory"() {
        expect:
        provider.getProxyFactoryFactory() instanceof GrailsProxyFactoryFactory
    }

    def "the optimizer built from property accessors instantiates an entity and reads and writes its properties"() {
        given:
        def accessors = [title: accessTo('title'), pages: accessTo('pages'), inPrint: accessTo('inPrint')]

        when:
        def optimizer = provider.getReflectionOptimizer(ProviderOptimizedEntity, accessors)
        def entity = optimizer.instantiationOptimizer.newInstance() as ProviderOptimizedEntity
        def names = optimizer.accessOptimizer.propertyNames as List<String>
        def values = [title: 'Dune', pages: 412, inPrint: true]
        optimizer.accessOptimizer.setPropertyValues(entity, names.collect { values[it] } as Object[])

        then:
        entity.title == 'Dune'
        entity.pages == 412
        entity.inPrint
        optimizer.accessOptimizer.getPropertyValues(entity) as List == names.collect { values[it] }
    }

    def "there is no optimizer for getter and setter names, which do not tell what the accessors are"() {
        expect:
        provider.getReflectionOptimizer(
                ProviderOptimizedEntity,
                ['getTitle', 'getPages'] as String[],
                ['setTitle', 'setPages'] as String[],
                [String, int] as Class[]) == null
    }

    def "there is no optimizer when a property has #description"() {
        given:
        def access = Stub(PropertyAccess) {
            getGetter() >> getter
            getSetter() >> setter
        }

        expect:
        provider.getReflectionOptimizer(ProviderOptimizedEntity, [pages: accessTo('pages'), title: access]) == null

        where:
        description              | getter                                              | setter
        'a subclassed setter'    | accessTo('title').getter                            | new ReadingSetter(ProviderOptimizedEntity, 'title')
        'a subclassed getter'    | new ReadingGetter(ProviderOptimizedEntity, 'title') | accessTo('title').setter
        'no setter'              | accessTo('title').getter                            | null
    }

    def "a custom setter that extends Hibernate's is called when an entity is loaded"() {
        given:
        def id = ProviderCustomAccessorEntity.withTransaction {
            new ProviderCustomAccessorEntity(title: 'Dune').save(failOnError: true, flush: true).id
        }

        when:
        def loaded = ProviderCustomAccessorEntity.withNewSession { ProviderCustomAccessorEntity.get(id) }

        then:
        loaded.title == 'read: Dune'
    }

    def "there is no optimizer when generating one fails"() {
        given: 'a property access that cannot be asked for its getter'
        def broken = Stub(PropertyAccess) {
            getGetter() >> { throw new IllegalStateException('no getter') }
        }

        expect:
        provider.getReflectionOptimizer(ProviderOptimizedEntity, [title: broken]) == null
    }

    def "the session factory instantiates #type.simpleName through #instantiator.simpleName"() {
        given:
        def sessionFactory = datastore.sessionFactory as SessionFactoryImplementor

        expect: 'no optimizer is generated for the private fields behind a field access mapping'
        sessionFactory.mappingMetamodel.getEntityDescriptor(type)
                .representationStrategy.instantiator.getClass() == instantiator

        where:
        type                      || instantiator
        ProviderProxyEntity       || EntityInstantiatorPojoOptimized
        ProviderOptimizedEntity   || EntityInstantiatorPojoOptimized
        ProviderFieldAccessEntity || EntityInstantiatorPojoStandard
    }

    def "a loaded entity is populated and tracks changes, with #type.simpleName"() {
        given:
        def id = type.withTransaction {
            def entity = type.newInstance()
            entity.title = 'Dune'
            entity.pages = 412
            entity.inPrint = true
            entity.publisherName = 'Chilton'
            entity.save(failOnError: true, flush: true).id
        }

        when:
        def loaded = type.withNewSession { type.get(id) }

        then:
        loaded.title == 'Dune'
        loaded.pages == 412
        loaded.inPrint
        loaded.publisherName == 'Chilton'
        loaded.version == 0
        !loaded.hasChanged()

        when:
        type.withTransaction {
            def managed = type.get(id)
            managed.title = 'Dune Messiah'
            managed.publisherName = 'Putnam'
        }
        def updated = type.withNewSession { type.get(id) }

        then:
        updated.title == 'Dune Messiah'
        updated.publisherName == 'Putnam'
        updated.version == 1

        where:
        type << [ProviderOptimizedEntity, ProviderFieldAccessEntity]
    }

    def "getEnhancer returns null"() {
        given:
        def context = Mock(EnhancementContext)

        expect:
        provider.getEnhancer(context) == null
    }

    def "getProxyFactoryFactory can build proxy factory and basic proxy factory"() {
        given:
        def factory = provider.getProxyFactoryFactory() as GrailsProxyFactoryFactory

        when:
        def basicProxy = factory.buildBasicProxyFactory(String)

        then:
        basicProxy == null
    }

    private static PropertyAccess accessTo(String property) {
        PropertyAccessStrategyBasicImpl.INSTANCE.buildPropertyAccess(ProviderOptimizedEntity, property, true)
    }

    @CompileStatic
    private static Class<?> classOf(HibernateProxy proxy) {
        proxy.getClass()
    }
}

@Entity
class ProviderProxyEntity {
    Long id
}

trait ProviderPublished {
    String publisherName
}

@Entity
class ProviderOptimizedEntity implements ProviderPublished {
    String title
    int pages
    boolean inPrint
}

@Entity
class ProviderFieldAccessEntity implements ProviderPublished {
    String title
    int pages
    boolean inPrint

    static mapping = {
        title accessType: AccessType.FIELD
        pages accessType: AccessType.FIELD
        inPrint accessType: AccessType.FIELD
        publisherName accessType: AccessType.FIELD
    }
}

@jakarta.persistence.Entity
class ProviderCustomAccessorEntity implements HibernateEntity<ProviderCustomAccessorEntity> {
    @Id
    @GeneratedValue
    Long id
    @AttributeAccessor(strategy = ReadingAccessStrategy)
    String title
}

class ReadingSetter extends SetterMethodImpl {

    ReadingSetter(Class<?> type, String property) {
        super(type, property, type.getMethod("set${property.capitalize()}", String))
    }

    @Override
    void set(Object target, Object value) {
        super.set(target, "read: $value".toString())
    }
}

class ReadingGetter extends GetterMethodImpl {

    ReadingGetter(Class<?> type, String property) {
        super(type, property, type.getMethod("get${property.capitalize()}"))
    }
}

class ReadingAccessStrategy implements PropertyAccessStrategy {

    @Override
    PropertyAccess buildPropertyAccess(Class<?> containerJavaType, String propertyName, boolean setterRequired) {
        PropertyAccess standard = PropertyAccessStrategyBasicImpl.INSTANCE
                .buildPropertyAccess(containerJavaType, propertyName, setterRequired)
        new ReadingAccess(strategy: this, getter: standard.getter, setter: new ReadingSetter(containerJavaType, propertyName))
    }
}

class ReadingAccess implements PropertyAccess {
    PropertyAccessStrategy strategy
    Getter getter
    Setter setter

    @Override
    PropertyAccessStrategy getPropertyAccessStrategy() {
        strategy
    }
}

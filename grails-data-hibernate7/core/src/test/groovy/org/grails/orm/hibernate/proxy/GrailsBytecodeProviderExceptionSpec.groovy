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

import java.lang.reflect.InvocationTargetException
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

import grails.gorm.annotation.Entity
import jakarta.persistence.EntityNotFoundException

import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.support.hibernate7.HibernateSystemException
import org.hibernate.InstantiationException
import org.hibernate.PropertyAccessException
import org.hibernate.bytecode.enhance.spi.LazyPropertyInitializer
import org.hibernate.bytecode.spi.ReflectionOptimizer
import org.hibernate.engine.spi.Managed
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.metamodel.internal.EntityInstantiatorPojoOptimized
import org.hibernate.property.access.internal.PropertyAccessStrategyBasicImpl
import org.hibernate.property.access.spi.PropertyAccess
import org.hibernate.type.descriptor.WrapperOptions
import org.hibernate.usertype.UserType
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * The failures of an entity's constructor and accessors have to look as they do when Hibernate uses reflection.
 */
class GrailsBytecodeProviderExceptionSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            ProviderFailingEntity, ProviderIntegerForLongEntity, ProviderNullForIntEntity)

    private static final NullPointerException CREATED_BEFORE = new NullPointerException('created before')

    def cleanup() {
        ProviderFailures.clear()
    }

    def "an entity whose setter throws #type.simpleName is not reported as absent"() {
        given:
        def id = save()

        when:
        ProviderFailures.types.setTitle = type
        load(id)

        then:
        def e = thrown(HibernateSystemException)
        def cause = e.cause as PropertyAccessException
        cause.message == "Exception occurred inside: '${ProviderFailingEntity.name}.title' (setter)"
        cause.propertyName == 'title'
        cause.cause.getClass() == type
        cause.cause.is(ProviderFailures.thrown)

        where:
        type << [EntityNotFoundException, IllegalStateException]
    }

    def "loading a null into a primitive property names the property"() {
        given:
        def id = save()
        ProviderFailingEntity.withTransaction {
            def session = datastore.sessionFactory.currentSession
            session.createNativeMutationQuery('alter table provider_failing_entity alter column amount set null').executeUpdate()
            session.createNativeMutationQuery('update provider_failing_entity set amount = null').executeUpdate()
        }

        when:
        load(id)

        then:
        def e = thrown(HibernateSystemException)
        e.cause instanceof PropertyAccessException
        e.cause.message == 'Null value was assigned to a property of primitive type: ' +
                "'${ProviderFailingEntity.name}.amount' (setter)"

        cleanup:
        ProviderFailingEntity.withTransaction {
            datastore.sessionFactory.currentSession
                    .createNativeMutationQuery('delete from provider_failing_entity').executeUpdate()
        }
    }

    def "a setter that throws an exception created before is reported although a later value is #description"() {
        given:
        def id = type.withTransaction {
            def saved = type.newInstance(alpha: 'a', omega: 1).save(failOnError: true, flush: true).id
            datastore.sessionFactory.currentSession.createNativeMutationQuery(update).executeUpdate()
            saved
        }
        ProviderFailures.calls.clear()
        ProviderFailures.instances.setAlpha = CREATED_BEFORE

        when:
        type.withNewSession { type.get(id) }

        then:
        def e = thrown(HibernateSystemException)
        def cause = e.cause as PropertyAccessException
        cause.message == "Exception occurred inside: '${type.name}.alpha' (setter)"
        cause.cause.is(CREATED_BEFORE)

        and: 'no later setter ran'
        ProviderFailures.calls == ['setAlpha']

        where:
        type                         | description              | update
        ProviderIntegerForLongEntity | 'an Integer for a long'  | 'update provider_integer_for_long_entity set omega = 2'
        ProviderNullForIntEntity     | 'a null for an int'      | 'update provider_null_for_int_entity set omega = null'
    }

    def "an Integer is loaded into a property of type long"() {
        given:
        def id = ProviderIntegerForLongEntity.withTransaction {
            new ProviderIntegerForLongEntity(alpha: 'a', omega: 5).save(failOnError: true, flush: true).id
        }

        when:
        def loaded = ProviderIntegerForLongEntity.withNewSession { ProviderIntegerForLongEntity.get(id) }

        then:
        loaded.alpha == 'a'
        loaded.omega == 5L
    }

    def "an entity whose constructor throws #type.simpleName cannot be instantiated"() {
        given:
        def id = save()

        when:
        ProviderFailures.types.constructor = type
        load(id)

        then:
        def e = thrown(HibernateSystemException)
        def cause = e.cause as InstantiationException
        cause.uninstantiatableClass == ProviderFailingEntity
        cause.message == "Could not instantiate entity '${ProviderFailingEntity.name}' due to: null"
        cause.cause instanceof InvocationTargetException
        cause.cause.cause.getClass() == type
        cause.cause.cause.is(ProviderFailures.thrown)

        where:
        type << [IllegalStateException, EntityNotFoundException, AssertionError]
    }

    def "a getter that throws while an entity is flushed is reported with its property"() {
        given:
        def id = save()

        when:
        ProviderFailingEntity.withTransaction {
            def entity = ProviderFailingEntity.get(id)
            entity.amount = 2
            ProviderFailures.types.getTitle = IllegalStateException
            datastore.sessionFactory.currentSession.flush()
        }

        then:
        def e = thrown(PropertyAccessException)
        e.message == "Exception occurred inside: '${ProviderFailingEntity.name}.title' (getter)"
        e.cause.is(ProviderFailures.thrown)
    }

    def "a setter of an embedded object that throws is reported with its property"() {
        given:
        def id = save()

        when:
        ProviderFailures.types.setStreet = IllegalStateException
        load(id)

        then:
        def e = thrown(HibernateSystemException)
        e.cause instanceof PropertyAccessException
        e.cause.message == "Exception occurred inside: '${ProviderFailingAddress.name}.street' (setter)"
        e.cause.cause.is(ProviderFailures.thrown)
    }

    def "the entity of these features is accessed through generated classes"() {
        expect:
        (datastore.sessionFactory as SessionFactoryImplementor).mappingMetamodel
                .getEntityDescriptor(ProviderFailingEntity).representationStrategy.instantiator instanceof EntityInstantiatorPojoOptimized
    }

    def "writing #values with a failure of #failing ends as it does with reflection"() {
        given:
        def accesses = standardAccesses()
        def expected = new ProviderAccessorTarget(failing: failing, failure: failure)
        def actual = new ProviderAccessorTarget(failing: failing, failure: failure)
        def properties = accesses.keySet() as List

        when:
        def expectedException = exceptionOf {
            properties.eachWithIndex { property, i -> accesses[property].setter.set(expected, values[i]) }
        }
        def actualException = exceptionOf { optimizer(accesses).accessOptimizer.setPropertyValues(actual, values as Object[]) }

        then:
        actualException?.getClass() == expectedException?.getClass()
        actualException?.message == expectedException?.message
        actualException?.cause?.getClass() == expectedException?.cause?.getClass()

        and: 'each setter was called as often'
        actual.calls == expected.calls

        where:
        failing     | failure                                  | values
        null        | null                                     | ['a', 1, 2L, 'b', 'c']
        'setFirst'  | { new EntityNotFoundException('x') }     | ['a', 1, 2L, 'b', 'c']
        'setLast'   | { new NullPointerException('x') }        | ['a', 1, 2L, 'b', 'c']
        'setLast'   | { new ClassCastException('x') }          | ['a', 1, 2L, 'b', 'c']
        'setLast'   | { new IOException('checked') }           | ['a', 1, 2L, 'b', 'c']
        'setLast'   | { new AssertionError((Object) 'x') }     | ['a', 1, 2L, 'b', 'c']
        'setHidden' | { new IllegalStateException('x') }       | ['a', 1, 2L, 'b', 'c']
        null        | null                                     | ['a', null, 2L, 'b', 'c']
        null        | null                                     | ['a', 1, null, 'b', 'c']
        null        | null                                     | ['a', 'text', 2L, 'b', 'c']
        null        | null                                     | [5, 1, 2L, 'b', 'c']
        null        | null                                     | ['a', 1, 2, 'b', 'c']
        'setLast'   | { new IllegalStateException('x') }       | ['a', 1, 2, 'b', 'c']
        'setFirst'  | { new NullPointerException('x') }        | ['a', null, 2L, 'b', 'c']
        'setFirst'  | { CREATED_BEFORE }                       | ['a', 1, 2, 'b', 'c']
        'setFirst'  | { CREATED_BEFORE }                       | ['a', null, 2L, 'b', 'c']
        'setAmount' | { CREATED_BEFORE }                       | ['a', 1, null, 'b', 'c']
        'setTotal'  | { new ClassCastException('x') }          | ['a', 1, 2, 'b', 'c']
        null        | null                                     | [null, 1, 2L, null, null]
    }

    def "reading with a failure of #failing ends as it does with reflection"() {
        given:
        def accesses = standardAccesses()
        def expected = new ProviderAccessorTarget(failing: failing, failure: failure)
        def actual = new ProviderAccessorTarget(failing: failing, failure: failure)

        when:
        def expectedException = exceptionOf { accesses.values().each { it.getter.get(expected) } }
        def actualException = exceptionOf { optimizer(accesses).accessOptimizer.getPropertyValues(actual) }

        then:
        expectedException != null
        actualException.getClass() == expectedException.getClass()
        actualException.message == expectedException.message
        actualException.cause?.getClass() == expectedException.cause?.getClass()
        actual.calls == expected.calls

        where:
        failing     | failure
        'getFirst'  | { new EntityNotFoundException('x') }
        'getLast'   | { new IllegalStateException('x') }
        'getHidden' | { new IllegalStateException('x') }
        'getLast'   | { new AssertionError((Object) 'x') }
    }

    def "a property of an enhanced class that was not fetched is left alone, with #total for a long"() {
        given:
        def target = new ProviderManagedTarget()
        def unfetched = LazyPropertyInitializer.UNFETCHED_PROPERTY

        when:
        optimizer(standardAccesses(ProviderManagedTarget), ProviderManagedTarget).accessOptimizer
                .setPropertyValues(target, [unfetched, unfetched, total, 'b', 'c'] as Object[])

        then:
        target.calls == ['setTotal', 'setHidden', 'setLast']

        where:
        total << [2L, 2]
    }

    def "an object of another class is rejected as with reflection"() {
        given:
        def accesses = standardAccesses()
        def access = optimizer(accesses).accessOptimizer

        when:
        access.setPropertyValues('other', ['a', 1, 2L, 'b', 'c'] as Object[])

        then:
        def set = thrown(PropertyAccessException)
        set.message == exceptionOf { accesses.first.setter.set('other', 'a') }.message

        when:
        access.getPropertyValues('other')

        then:
        def get = thrown(PropertyAccessException)
        get.message == exceptionOf { accesses.first.getter.get('other') }.message
    }

    def "an exception #description is wrapped, but does not tell the property"() {
        given:
        def target = new ProviderAccessorTarget(failing: 'setLast', failure: { failure })

        when:
        optimizer(standardAccesses()).accessOptimizer.setPropertyValues(target, ['a', 1, 2L, 'b', 'c'] as Object[])

        then:
        def e = thrown(PropertyAccessException)
        e.cause.is(failure)
        e.propertyName == '<unknown>'
        target.calls == ['setFirst', 'setAmount', 'setTotal', 'setHidden', 'setLast']

        where:
        description                   | failure
        'without a stack trace'       | new StacklessException()
        'created before it is thrown' | new IllegalStateException('x')
    }

    def "the property is found when a setter lets the failure of a nested instance through"() {
        given: 'a setter that writes another instance of its class, whose first setter fails'
        def access = optimizer(standardAccesses()).accessOptimizer
        Throwable failure = null
        def nested = new ProviderAccessorTarget(failing: 'setFirst', failure: { failure = new IllegalStateException('nested') })
        def target = new ProviderAccessorTarget(onSetLast: {
            try {
                access.setPropertyValues(nested, ['a', 1, 2L, 'b', 'c'] as Object[])
            } catch (PropertyAccessException e) {
                throw e.cause
            }
        })

        when:
        access.setPropertyValues(target, ['a', 1, 2L, 'b', 'c'] as Object[])

        then:
        def e = thrown(PropertyAccessException)
        e.propertyName == 'last'
        e.cause.is(failure)
    }

    private static Long save() {
        ProviderFailingEntity.withTransaction {
            new ProviderFailingEntity(title: 'Dune', amount: 1, address: new ProviderFailingAddress(street: 'Main'))
                    .save(failOnError: true, flush: true).id
        }
    }

    private static ProviderFailingEntity load(Long id) {
        ProviderFailingEntity.withNewSession { ProviderFailingEntity.get(id) }
    }

    private static Throwable exceptionOf(Closure<?> action) {
        try {
            action.call()
            null
        } catch (Throwable e) {
            e
        }
    }

    private static Map<String, PropertyAccess> standardAccesses(Class<?> type = ProviderAccessorTarget) {
        ['first', 'amount', 'total', 'hidden', 'last'].collectEntries {
            [it, PropertyAccessStrategyBasicImpl.INSTANCE.buildPropertyAccess(type, it, true)]
        }
    }

    private static ReflectionOptimizer optimizer(
            Map<String, PropertyAccess> accesses, Class<?> type = ProviderAccessorTarget) {
        def optimizer = new GrailsBytecodeProvider().getReflectionOptimizer(type, accesses)
        assert optimizer != null
        optimizer
    }
}

class ProviderFailures {
    static final Map<String, Class<? extends Throwable>> types = [:]
    static final Map<String, Throwable> instances = [:]
    static final List<String> calls = []
    static Throwable thrown

    static void check(String member) {
        calls << member
        if (instances[member] != null) {
            throw instances[member]
        }
        Class<? extends Throwable> type = types[member]
        if (type != null) {
            thrown = type.getDeclaredConstructor().newInstance()
            throw thrown
        }
    }

    static void clear() {
        types.clear()
        instances.clear()
        calls.clear()
        thrown = null
    }
}

@Entity
class ProviderFailingEntity {
    String title
    int amount
    ProviderFailingAddress address
    static embedded = ['address']

    ProviderFailingEntity() {
        ProviderFailures.check('constructor')
    }

    String getTitle() {
        ProviderFailures.check('getTitle')
        title
    }

    void setTitle(String title) {
        ProviderFailures.check('setTitle')
        this.title = title
    }
}

@Entity
class ProviderIntegerForLongEntity {
    String alpha
    long omega

    static mapping = {
        omega type: IntegerReadingType
    }

    void setAlpha(String alpha) {
        ProviderFailures.check('setAlpha')
        this.alpha = alpha
    }

    void setOmega(long omega) {
        ProviderFailures.check('setOmega')
        this.omega = omega
    }
}

@Entity
class ProviderNullForIntEntity {
    String alpha
    int omega

    static constraints = {
        omega nullable: true
    }

    void setAlpha(String alpha) {
        ProviderFailures.check('setAlpha')
        this.alpha = alpha
    }

    void setOmega(int omega) {
        ProviderFailures.check('setOmega')
        this.omega = omega
    }
}

/** Reads an Integer for a property of type long. */
class IntegerReadingType implements UserType<Object> {

    @Override
    int getSqlType() {
        Types.BIGINT
    }

    @Override
    Class returnedClass() {
        Long
    }

    @Override
    Object nullSafeGet(ResultSet rs, int position, WrapperOptions options) {
        rs.getInt(position)
    }

    @Override
    void nullSafeSet(PreparedStatement st, Object value, int position, WrapperOptions options) {
        st.setLong(position, (value as Number).longValue())
    }

    @Override
    Object deepCopy(Object value) {
        value
    }

    @Override
    boolean isMutable() {
        false
    }
}

class ProviderFailingAddress {
    String street

    void setStreet(String street) {
        ProviderFailures.check('setStreet')
        this.street = street
    }
}

class StacklessException extends RuntimeException {

    StacklessException() {
        super('stackless', null, false, false)
    }
}

class ProviderAccessorParent {
    List<String> calls = []
    String failing
    Closure<Throwable> failure

    protected String getHidden() {
        called('getHidden')
        'hidden'
    }

    protected void setHidden(String hidden) {
        called('setHidden')
    }

    void called(String accessor) {
        calls << accessor
        if (accessor == failing) {
            throw failure.call()
        }
    }

    @Override
    String toString() {
        'target'
    }
}

class ProviderAccessorTarget extends ProviderAccessorParent {
    Closure<?> onSetLast

    String getFirst() { called('getFirst'); 'first' }

    void setFirst(String first) { called('setFirst') }

    int getAmount() { called('getAmount'); 1 }

    void setAmount(int amount) { called('setAmount') }

    long getTotal() { called('getTotal'); 2L }

    void setTotal(long total) { called('setTotal') }

    String getLast() { called('getLast'); 'last' }

    void setLast(String last) {
        called('setLast')
        onSetLast?.call()
    }
}

/** Looks like a class enhanced by Hibernate. */
class ProviderManagedTarget extends ProviderAccessorTarget implements Managed {
}

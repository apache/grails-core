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
import groovy.transform.PackageScope
import jakarta.persistence.GeneratedValue
import jakarta.persistence.Id

import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.proxy.otherpackage.ProviderAccessibilityParent
import org.grails.orm.hibernate.proxy.otherpackage.ProviderMappedShipmentParent
import org.grails.orm.hibernate.proxy.otherpackage.ProviderShipmentParent
import org.grails.orm.hibernate.proxy.otherpackage.ProviderVisibleShipmentParent
import org.hibernate.PropertyAccessException
import org.hibernate.property.access.internal.PropertyAccessStrategyBasicImpl
import org.hibernate.property.access.internal.PropertyAccessStrategyFieldImpl
import org.hibernate.property.access.spi.PropertyAccess
import org.hibernate.property.access.spi.PropertyAccessStrategy
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * The class generated for an entity is in the package of the entity, and cannot use what is not accessible there.
 */
class GrailsBytecodeProviderCrossPackageSpec extends Specification {

    private static final PropertyAccessStrategy METHODS = PropertyAccessStrategyBasicImpl.INSTANCE
    private static final PropertyAccessStrategy FIELDS = PropertyAccessStrategyFieldImpl.INSTANCE

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            ProviderTicket, ProviderShipment, ProviderParcel)

    def "an entity whose superclass of another package has #description is saved and loaded"() {
        when:
        def id = type.withTransaction {
            def entity = type.newInstance(title: 'Dune')
            entity.sendWith('RAIL')
            entity.save(failOnError: true, flush: true).id
        }
        def loaded = type.withNewSession { type.get(id) }

        then:
        loaded.title == 'Dune'
        loaded.carrierName() == 'RAIL'

        where:
        type             | description
        ProviderTicket   | 'a property of a package-private type'
        ProviderShipment | 'a property of a package-private type and is a JPA mapped superclass'
        ProviderParcel   | 'a package-private superclass that declares a property'
    }

    def "there is no optimizer for a property with #description"() {
        expect:
        new GrailsBytecodeProvider().getReflectionOptimizer(
                ProviderAccessibilityTarget, accesses(strategy, property)) == null

        where:
        property                    | strategy | description
        'inaccessibleType'          | METHODS  | 'a package-private type'
        'inaccessibleArray'         | METHODS  | 'an array of a package-private type'
        'inaccessibleProtectedType' | METHODS  | 'protected accessors and a package-private type'
        'inaccessibleFieldType'     | FIELDS   | 'a protected field of a package-private type'
        'carrier'                   | METHODS  | 'public accessors of a package-private class'
        'dividedAccessors'          | METHODS  | 'protected accessors of two packages'
    }

    def "the optimizer reads and writes a property with #description"() {
        given:
        def optimizer = new GrailsBytecodeProvider().getReflectionOptimizer(
                ProviderAccessibilityTarget, accesses(strategy, property))
        def target = new ProviderAccessibilityTarget()

        when:
        optimizer.accessOptimizer.setPropertyValues(target, [value] as Object[])

        then:
        optimizer.accessOptimizer.getPropertyValues(target) as List == [value]

        where:
        property                  | strategy | description
        'publicTypeOfHiddenClass' | METHODS  | 'a public type nested in a package-private class'
        'protectedAccessors'      | METHODS  | 'protected accessors of another package'
        'protectedSetter'         | METHODS  | 'a protected setter of another package'
        'protectedField'          | FIELDS   | 'a protected field of another package'
        'ownPackageType'          | METHODS  | 'a package-private type of its own package'

        value = property == 'ownPackageType' ? ProviderPriority.HIGH : ProviderAccessibilityParent.valueFor(property)
    }

    def "a protected setter of another package that throws is reported with its property"() {
        given:
        def optimizer = new GrailsBytecodeProvider().getReflectionOptimizer(
                ProviderAccessibilityTarget, accesses(METHODS, 'title', 'protectedAccessors'))
        def failure = null
        def target = new ProviderFailingAccessibilityTarget(failure: { failure = new IllegalStateException('x') })

        when:
        optimizer.accessOptimizer.setPropertyValues(target, ['Dune', 'value'] as Object[])

        then:
        def e = thrown(PropertyAccessException)
        e.propertyName == 'protectedAccessors'
        e.cause.is(failure)
    }

    private static Map<String, PropertyAccess> accesses(PropertyAccessStrategy strategy, String... properties) {
        properties.collectEntries {
            [it, strategy.buildPropertyAccess(ProviderAccessibilityTarget, it, true)]
        }
    }
}

@Entity
class ProviderTicket extends ProviderShipmentParent {
    String title
}

/** Its fields are not private, so that they are accessed through generated classes. */
@jakarta.persistence.Entity
class ProviderShipment extends ProviderMappedShipmentParent implements HibernateEntity<ProviderShipment> {
    @Id
    @GeneratedValue
    protected Long id
    protected String title

    Long getId() { id }

    void setId(Long id) { this.id = id }

    String getTitle() { title }

    void setTitle(String title) { this.title = title }
}

@Entity
class ProviderParcel extends ProviderVisibleShipmentParent {
    String title
}

class ProviderAccessibilityTarget extends ProviderAccessibilityParent {
    String title
    ProviderPriority ownPackageType

    @Override
    protected String getDividedAccessors() { super.getDividedAccessors() }
}

class ProviderFailingAccessibilityTarget extends ProviderAccessibilityTarget {
    Closure<Throwable> failure

    @Override
    protected void setProtectedAccessors(String value) { throw failure.call() }
}

@PackageScope
enum ProviderPriority {
    LOW, HIGH
}

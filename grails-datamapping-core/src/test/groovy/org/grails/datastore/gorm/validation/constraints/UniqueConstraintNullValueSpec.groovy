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
package org.grails.datastore.gorm.validation.constraints

import spock.lang.Specification
import spock.lang.Unroll

import org.springframework.context.support.StaticMessageSource
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.Errors

import grails.gorm.MultiTenant
import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.gorm.validation.constraints.builtin.UniqueConstraint
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.MultiTenantCapableDatastore
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException

/**
 * A {@code null} value of a {@code unique} constraint that does not read nulls as values is not checked, and nothing
 * about the entity or a datastore is looked at for it: a validator that is used before GORM starts, or for a class that
 * is not a persistent entity, does not fail for it, as before the constraint had readings of a {@code null}.
 */
class UniqueConstraintNullValueSpec extends Specification {

    @Unroll
    void 'a null value of the unique constraint #description needs no entity and no datastore'() {
        given:
        UniqueNullValueTarget target = new UniqueNullValueTarget(other: 'x')
        Errors errors = new BeanPropertyBindingResult(target, 'target')

        when:
        new UniqueConstraint(UniqueNullValueTarget, 'name', parameter, new StaticMessageSource()).validate(target, null, errors)

        then:
        noExceptionThrown()
        !errors.hasErrors()

        where:
        description                       | parameter
        'with no group'                   | true
        'with a group'                    | 'other'
        'with a map and a group'          | [group: 'other']
        'that reads wildcard'             | [group: 'other', nulls: 'wildcard']
        'that reads skip'                 | [group: 'other', nulls: 'skip']
    }

    void 'a null value of the unique constraint of a multi tenant class needs no tenant'() {
        given: 'a datastore per tenant, and no tenant to resolve'
        GormRegistry.reset()
        GormRegistry.instance.registerDatastore(ConnectionSource.DEFAULT, Mock(MultiTenantCapableDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getTenantResolver() >> Stub(TenantResolver) {
                resolveTenantIdentifier() >> { throw new TenantNotFoundException('no tenant') }
            }
        })
        UniqueNullTenantTarget target = new UniqueNullTenantTarget()
        Errors errors = new BeanPropertyBindingResult(target, 'target')

        when:
        new UniqueConstraint(UniqueNullTenantTarget, 'name', true, new StaticMessageSource()).validate(target, null, errors)

        then:
        noExceptionThrown()
        !errors.hasErrors()

        cleanup:
        GormRegistry.reset()
    }
}

class UniqueNullTenantTarget implements MultiTenant<UniqueNullTenantTarget> {

    String name
}

class UniqueNullValueTarget {

    String name
    String other
}

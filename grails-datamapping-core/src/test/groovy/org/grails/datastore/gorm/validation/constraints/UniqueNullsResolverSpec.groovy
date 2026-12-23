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

import java.util.function.Function

import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.gorm.validation.constraints.builtin.UniqueNullsResolver
import org.grails.datastore.mapping.config.Entity
import org.grails.datastore.mapping.config.NullKeyStrategy
import org.grails.datastore.mapping.config.UniqueNulls
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.model.ClassMapping
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.grails.datastore.mapping.proxy.ProxyHandler

class UniqueNullsResolverSpec extends Specification {

    void 'a constraint that names its reading does not look a datastore up'() {
        given:
        Function<Class<?>, Datastore> datastores = Mock(Function)

        when:
        def strategy = new UniqueNullsResolver(Parent, UniqueNulls.SKIP, datastores).strategyFor(new Child())

        then:
        strategy == NullKeyStrategy.SKIP
        0 * datastores._
    }

    @Unroll
    void 'the class of the object is read: a parent mapped #parent with a child mapped #child gives #strategy'() {
        given:
        Datastore datastore = datastore((Parent): parent, (Child): child)

        expect:
        new UniqueNullsResolver(Parent, null, { datastore } as Function).strategyFor(new Child()) == strategy

        where:
        parent  | child   || strategy
        'skip'  | 'value' || NullKeyStrategy.VALUE
        'value' | 'skip'  || NullKeyStrategy.SKIP
        'value' | null    || NullKeyStrategy.WILDCARD
        null    | null    || NullKeyStrategy.WILDCARD
    }

    @Unroll
    void 'the database reading, from the constraint or the mapping, is the answer of the datastore (#declared)'() {
        given:
        Datastore datastore = datastore((Child): mapped)
        datastore.getDatabaseNullKeyStrategy() >> NullKeyStrategy.SKIP

        expect:
        new UniqueNullsResolver(Parent, declared, { datastore } as Function).strategyFor(new Child()) == NullKeyStrategy.SKIP

        where:
        declared             | mapped
        UniqueNulls.DATABASE | null
        null                 | 'database'
    }

    @Unroll
    void 'without a datastore (#failure.class.simpleName) the default is wildcard, and the database reading exempts an all null key'() {
        given:
        Function<Class<?>, Datastore> datastores = { throw failure } as Function

        expect:
        new UniqueNullsResolver(Parent, null, datastores).strategyFor(new Child()) == NullKeyStrategy.WILDCARD
        new UniqueNullsResolver(Parent, UniqueNulls.DATABASE, datastores).strategyFor(new Child()) ==
                NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL

        where:
        failure << [new IllegalStateException(), new IllegalArgumentException(), new TenantNotFoundException('none')]
    }

    private Datastore datastore(Map<Class, String> mapped) {
        MappingContext context = Stub(MappingContext) {
            getProxyHandler() >> Stub(ProxyHandler) {
                getProxiedClass(_) >> { args -> args[0].getClass() }
            }
            getPersistentEntity(_) >> { String name ->
                String reading = mapped.find { it.key.name == name }?.value
                Entity form = new Entity()
                if (reading) {
                    form.uniqueNulls(reading)
                }
                Stub(PersistentEntity) {
                    getMapping() >> Stub(ClassMapping) {
                        getMappedForm() >> form
                    }
                }
            }
        }
        Mock(Datastore) {
            getMappingContext() >> context
        }
    }

    private static class Parent {
    }

    private static class Child extends Parent {
    }
}

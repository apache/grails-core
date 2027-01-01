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
package org.grails.datastore.gorm.events

import spock.lang.Specification

import org.grails.datastore.gorm.timestamp.DefaultTimestampProvider
import org.grails.datastore.gorm.timestamp.TimestampProvider
import org.grails.datastore.mapping.config.Entity
import org.grails.datastore.mapping.config.Property
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.engine.EntityAccess
import org.grails.datastore.mapping.engine.event.PreInsertEvent
import org.grails.datastore.mapping.model.ClassMapping
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.PropertyMapping

class DefaultAutoTimestampEventListenerFactorySpec extends Specification {

    PersistentEntity entity = entity()

    void 'creates a new listener on every call, which handles the saves of the datastore it was created for alone'() {
        given:
        DefaultAutoTimestampEventListenerFactory factory = new DefaultAutoTimestampEventListenerFactory()
        Datastore first = datastore()
        Datastore second = datastore()

        when:
        AutoTimestampEventListener firstListener = factory.createAutoTimestampEventListener(first)
        AutoTimestampEventListener secondListener = factory.createAutoTimestampEventListener(second)
        AutoTimestampEventListener again = factory.createAutoTimestampEventListener(first)

        then:
        !firstListener.is(secondListener)
        !firstListener.is(again)
        firstListener.timestampProvider instanceof DefaultTimestampProvider

        and: 'a listener sets the timestamps of a save through its own datastore only'
        timestamped(firstListener, first)
        !timestamped(firstListener, second)
        timestamped(secondListener, second)
    }

    void 'creates every listener with the timestamp provider it is given'() {
        given:
        TimestampProvider provider = Stub(TimestampProvider) {
            supportsCreating(Date) >> true
            createTimestamp(Date) >> new Date(0)
        }
        DefaultAutoTimestampEventListenerFactory factory = new DefaultAutoTimestampEventListenerFactory(timestampProvider: provider)

        when:
        AutoTimestampEventListener first = factory.createAutoTimestampEventListener(datastore())
        AutoTimestampEventListener second = factory.createAutoTimestampEventListener(datastore())

        then:
        factory.timestampProvider.is(provider)
        first.timestampProvider.is(provider)
        second.timestampProvider.is(provider)
    }

    void 'a provider set after a listener was created is given to the listeners created after it only'() {
        given:
        DefaultAutoTimestampEventListenerFactory factory = new DefaultAutoTimestampEventListenerFactory()
        AutoTimestampEventListener before = factory.createAutoTimestampEventListener(datastore())
        TimestampProvider provider = Stub(TimestampProvider)

        when:
        factory.timestampProvider = provider

        then:
        before.timestampProvider instanceof DefaultTimestampProvider
        factory.createAutoTimestampEventListener(datastore()).timestampProvider.is(provider)
    }

    private boolean timestamped(AutoTimestampEventListener listener, Datastore source) {
        Map<String, Object> values = [:]
        EntityAccess access = Stub(EntityAccess) {
            getEntity() >> new FactoryTimestamped()
            getPropertyType(_) >> Date
            setProperty(_, _) >> { String name, Object value -> values[name] = value }
        }
        listener.onApplicationEvent(new PreInsertEvent(source, entity, access))
        values.dateCreated != null
    }

    private Datastore datastore() {
        PersistentEntity persistentEntity = entity
        Stub(Datastore) {
            getMappingContext() >> Stub(MappingContext) {
                getPersistentEntities() >> [persistentEntity]
            }
        }
    }

    private PersistentEntity entity() {
        PersistentEntity owner = Stub(PersistentEntity) {
            getName() >> FactoryTimestamped.name
            getJavaClass() >> FactoryTimestamped
        }
        PersistentProperty dateCreated = Stub(PersistentProperty) {
            getName() >> 'dateCreated'
            getType() >> Date
            getOwner() >> owner
            getMapping() >> Stub(PropertyMapping) { getMappedForm() >> new Property() }
        }
        Stub(PersistentEntity) {
            getName() >> FactoryTimestamped.name
            isInitialized() >> true
            getMapping() >> Stub(ClassMapping) { getMappedForm() >> new Entity() }
            getPersistentProperties() >> [dateCreated]
        }
    }
}

class FactoryTimestamped {

    Date dateCreated
}

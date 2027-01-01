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
package org.grails.datastore.mapping.engine.event;

import org.springframework.core.ResolvableType;
import org.springframework.core.ResolvableTypeProvider;

import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.engine.EntityAccess;
import org.grails.datastore.mapping.model.PersistentEntity;

/**
 * @author Burt Beckwith
 */
public class PostLoadEvent extends AbstractPersistenceEvent implements ResolvableTypeProvider {

    private static final long serialVersionUID = 1;

    // Spring resolves the type of every event it publishes, and these are published for every loaded entity
    private static final ResolvableType TYPE = ResolvableType.forClass(PostLoadEvent.class);

    public PostLoadEvent(final Datastore source, final PersistentEntity entity,
            final EntityAccess entityAccess) {
        super(source, entity, entityAccess);
    }

    public PostLoadEvent(final Datastore source, final Object entity) {
        super(source, entity);
    }

    public PostLoadEvent(Object source, PersistentEntity entity, EntityAccess entityAccess) {
        super(source, entity, entityAccess);
    }

    public PostLoadEvent(Object source, PersistentEntity entity) {
        super(source, entity);
    }

    @Override
    public EventType getEventType() {
        return EventType.PostLoad;
    }

    /**
     * @return the type of this event, which Spring matches listeners against
     * @since 10.0
     */
    @Override
    public ResolvableType getResolvableType() {
        return getClass() == PostLoadEvent.class ? TYPE : ResolvableType.forClass(getClass());
    }
}

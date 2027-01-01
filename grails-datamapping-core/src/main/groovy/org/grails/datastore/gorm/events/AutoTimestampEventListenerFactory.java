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
package org.grails.datastore.gorm.events;

import org.grails.datastore.mapping.core.Datastore;

/**
 * Creates the {@link AutoTimestampEventListener} of a datastore. A datastore is given a factory and asks it for the
 * listener of its own once, as it is created, and so does the datastore of each of its connections, and of each
 * tenant with a database or a schema of its own, when it is created from the first.
 *
 * <p>A listener only handles the entities saved through the datastore it was created for, and keeps what it learns of
 * their timestamp and auditor properties, so a factory creates a new listener on every call and never returns a
 * listener it returned before.</p>
 *
 * <p>GORM registers a factory bean per datastore type, such as {@code hibernateAutoTimestampEventListenerFactory},
 * and gives it to the datastore bean; an application registers a bean of its own under that name to have its
 * listeners created its own way. A datastore created without a factory uses a
 * {@link DefaultAutoTimestampEventListenerFactory}.</p>
 *
 * @since 10.0
 */
@FunctionalInterface
public interface AutoTimestampEventListenerFactory {

    /**
     * Creates the listener that sets the timestamp and auditor properties of the entities the given datastore saves.
     *
     * @param datastore The datastore the listener belongs to, which is still being created
     * @return A new listener, used by the given datastore alone
     */
    AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore);

}

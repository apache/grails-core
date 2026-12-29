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

import java.util.function.Predicate;

import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;

/**
 * An event publisher that may know which listeners receive an event, so that the publisher of a very frequent event can
 * skip creating it when nothing would act on it.
 * <p>
 * A caller reads {@link #getListenerState()} first. While it is {@code null} the listeners are unknown and every event
 * has to be published. Otherwise the same state identifies the same registered listeners. A caller may cache the
 * answer of {@link #hasListener} only if those listeners' event and source filters are stable.
 *
 * @since 10.0
 */
public interface ListenerAwareEventPublisher {

    /**
     * @return a token that is replaced whenever a listener is added or removed, or {@code null} if this publisher cannot
     *         tell which listeners receive its events
     */
    Object getListenerState();

    /**
     * Only valid while {@link #getListenerState()} is not {@code null}.
     *
     * @param event an event of the type and source that would be published; it is not delivered to any listener
     * @param predicate tested against the listeners that would receive the event
     * @return whether any of them matches
     */
    boolean hasListener(ApplicationEvent event, Predicate<? super ApplicationListener<?>> predicate);
}

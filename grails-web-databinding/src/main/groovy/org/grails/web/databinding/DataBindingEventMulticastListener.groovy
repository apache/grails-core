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
package org.grails.web.databinding

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import grails.databinding.errors.BindingError
import grails.databinding.events.DataBindingListener

/**
 * @author Jeff Brown
 * @author Graeme Rocher
 * @since 2.3
 */
@CompileStatic
@Slf4j
class DataBindingEventMulticastListener implements DataBindingListener {

    /** The listeners that are asked about every event. */
    protected final List<DataBindingListener> listeners

    /** The registered listeners, each asked about an event when it supports the class of the object the event is about. */
    protected final List<DataBindingListener> registered

    private final Map<Class<?>, List<DataBindingListener>> askedFor = new HashMap<Class<?>, List<DataBindingListener>>()

    DataBindingEventMulticastListener(List<DataBindingListener> listeners) {
        this(listeners, [])
    }

    DataBindingEventMulticastListener(List<DataBindingListener> listeners, List<DataBindingListener> registered) {
        this.listeners = listeners
        this.registered = registered
    }

    /**
     * The listeners to ask about an event on the target: the ones asked about every event, then the registered ones that
     * support the class of the target. An event is about the object that is bound, or about a map or list that it holds and
     * that a name with several indexers writes into, so a listener registered for {@code Map} is asked about the second and
     * one registered for the class of the object is not.
     */
    private List<DataBindingListener> listenersFor(Object target) {
        if (registered.isEmpty() || target == null) {
            return listeners
        }
        Class<?> type = target.getClass()
        // each registered listener is asked once for each class in one bind, not for each event
        List<DataBindingListener> found = askedFor.get(type)
        if (found == null) {
            found = new ArrayList<DataBindingListener>(listeners)
            for (DataBindingListener candidate : registered) {
                if (candidate.supports(type)) {
                    found.add(candidate)
                }
            }
            askedFor.put(type, found)
        }
        found
    }

    boolean supports(Class<?> clazz) {
        true
    }

    Boolean beforeBinding(target, errors) {
        boolean bind = true
        for (DataBindingListener listener in listenersFor(target)) {
            try {
                if (!listener.beforeBinding(target, errors)) {
                    bind = false
                }
            } catch (Exception e) {
                log.error("An error occurred invoking beforeBinding on the ${listener.getClass().getName()} listener.", e)
            }
        }
        bind
    }

    @Override
    Boolean beforeBinding(obj, String propertyName, value, errors) {
        boolean bind = true
        for (DataBindingListener listener in listenersFor(obj)) {
            try {
                if (!listener.beforeBinding(obj, propertyName, value, errors)) {
                    bind = false
                }
            } catch (Exception e) {
                log.error("An error occurred invoking beforeBinding on the ${listener.getClass().getName()} listener.", e)
            }
        }
        bind
    }

    @Override
    void afterBinding(obj, String propertyName, errors) {
        if (listeners || registered) {
            for (DataBindingListener listener : listenersFor(obj)) {
                try {
                    listener.afterBinding(obj, propertyName, errors)
                } catch (Exception e) {
                    log.error("An error occurred invoking afterBinding on the ${listener.getClass().getName()} listener.", e)
                }
            }
        }
    }

    @Override
    void afterBinding(target, errors) {
        if (listeners || registered) {
            for (DataBindingListener listener : listenersFor(target)) {
                try {
                    listener.afterBinding(target, errors)
                } catch (Exception e) {
                    log.error("An error occurred invoking afterBinding on the ${listener.getClass().getName()} listener.", e)
                }
            }
        }
    }

    @Override
    void bindingError(BindingError error, errors) {
        if (listeners || registered) {
            for (DataBindingListener listener : listenersFor(error.object)) {
                try {
                    listener.bindingError(error, errors)
                } catch (Exception e) {
                    log.error("An error occurred invoking bindingError on the ${listener.getClass().getName()} listener.", e)
                }
            }
        }
    }
}

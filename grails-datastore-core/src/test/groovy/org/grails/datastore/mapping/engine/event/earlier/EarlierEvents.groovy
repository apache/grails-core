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
package org.grails.datastore.mapping.engine.event.earlier

import org.springframework.context.ApplicationEvent

/**
 * The event class as earlier releases have it, with the parts that read the excluded listener names. Java
 * serialization requires the simple name and the serialVersionUID of the class that was written.
 */
abstract class AbstractPersistenceEvent extends ApplicationEvent {

    private static final long serialVersionUID = 299172175376368427L

    private List<String> excludedListenerNames = new ArrayList<>()

    protected AbstractPersistenceEvent(Object source) {
        super(source)
    }

    void addExcludedListenerName(String name) {
        excludedListenerNames.add(name)
    }

    boolean isListenerExcluded(String name) {
        excludedListenerNames.contains(name)
    }
}

class PostLoadEvent extends AbstractPersistenceEvent {

    private static final long serialVersionUID = 1

    PostLoadEvent(Object source) {
        super(source)
    }
}

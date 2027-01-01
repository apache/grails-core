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

import org.grails.datastore.gorm.timestamp.TimestampProvider;
import org.grails.datastore.mapping.core.Datastore;

/**
 * Creates an {@link AutoTimestampEventListener} for each datastore, which reads the auto-timestamp settings from the
 * configuration of the datastore. Given a {@link TimestampProvider}, the factory gives it to every listener it
 * creates, so that the timestamps of every connection and tenant are created by it.
 *
 * @since 10.0
 */
public class DefaultAutoTimestampEventListenerFactory implements AutoTimestampEventListenerFactory {

    private volatile TimestampProvider timestampProvider;

    @Override
    public AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
        return new AutoTimestampEventListener(datastore, timestampProvider);
    }

    /**
     * @return The provider given to the listeners this factory creates, or {@code null} when each keeps its default
     * one
     */
    public TimestampProvider getTimestampProvider() {
        return timestampProvider;
    }

    /**
     * Sets the provider given to the listeners this factory creates from now on. A listener created before keeps the
     * provider it has.
     *
     * @param timestampProvider The provider that creates the timestamps, or {@code null} for the default one
     */
    public void setTimestampProvider(TimestampProvider timestampProvider) {
        this.timestampProvider = timestampProvider;
    }

}

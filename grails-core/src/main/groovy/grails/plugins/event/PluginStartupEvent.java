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
package grails.plugins.event;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import org.springframework.context.ApplicationContext;

import grails.core.GrailsApplication;
import grails.plugins.GrailsPluginManager;

/**
 * Strongly-typed event passed to {@link grails.plugins.Plugin#onStartup(PluginStartupEvent)} when the
 * Grails application finishes starting up.
 *
 * @param application the running Grails application
 * @param applicationContext the refreshed Spring application context, if available
 * @param pluginManager the active plugin manager, if available
 * @param attributes additional startup event attributes supplied by the caller
 * @since 10.0
 */
public record PluginStartupEvent(
        @Nullable GrailsApplication application,
        @Nullable ApplicationContext applicationContext,
        @Nullable GrailsPluginManager pluginManager,
        Map<String, Object> attributes) {

    public PluginStartupEvent {
        attributes = attributes == null ?
                Collections.emptyMap() :
                Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }

    /**
     * Converts this typed event into the legacy {@code Map} representation for plugins overriding
     * {@link grails.plugins.Plugin#onStartup(Map)}.
     */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>(attributes);
        if (application != null && !map.containsKey("application")) {
            map.put("application", application);
        }
        if (applicationContext != null && !map.containsKey("ctx")) {
            map.put("ctx", applicationContext);
        }
        if (pluginManager != null && !map.containsKey("manager")) {
            map.put("manager", pluginManager);
        }
        return map;
    }
}

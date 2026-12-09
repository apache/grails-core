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

import org.jspecify.annotations.Nullable;

import org.springframework.context.ApplicationContext;

import grails.core.GrailsApplication;
import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;

/**
 * Strongly-typed event passed to {@link grails.plugins.Plugin#onChange(ResourceChangeEvent)} when a
 * watched class or resource changes during development reload.
 *
 * @param source the changed class or {@link org.springframework.core.io.Resource}
 * @param plugin the plugin receiving the change notification, if available
 * @param application the Grails application
 * @param applicationContext the Spring application context
 * @param pluginManager the active plugin manager
 * @since 10.0
 */
public record ResourceChangeEvent(
        @Nullable Object source,
        @Nullable GrailsPlugin plugin,
        @Nullable GrailsApplication application,
        @Nullable ApplicationContext applicationContext,
        @Nullable GrailsPluginManager pluginManager) {
}

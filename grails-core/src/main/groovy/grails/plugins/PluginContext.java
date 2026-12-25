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
package grails.plugins;

import org.jspecify.annotations.Nullable;

import grails.core.GrailsApplication;

/**
 * Immutable context passed to {@link Plugin} subclasses that declare a public
 * {@code Plugin(PluginContext)} constructor, enabling constructor injection of plugin metadata
 * and application handles instead of relying solely on mutable field setters.
 *
 * @param plugin the {@link GrailsPlugin} descriptor handle for this plugin
 * @param application the {@link GrailsApplication} instance, if available
 * @param pluginManager the {@link GrailsPluginManager} instance, if available
 * @since 10.0
 */
public record PluginContext(
        GrailsPlugin plugin,
        @Nullable GrailsApplication application,
        @Nullable GrailsPluginManager pluginManager) {
}

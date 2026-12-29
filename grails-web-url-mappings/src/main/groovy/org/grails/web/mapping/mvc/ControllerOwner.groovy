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
package org.grails.web.mapping.mvc

import groovy.transform.CompileStatic

import grails.core.GrailsControllerClass
import grails.plugins.GrailsVersionUtils
import org.grails.core.artefact.ControllerArtefactHandler

/**
 * Says which plugin a controller comes from, for the messages that name a controller.
 *
 * @since 9.0
 */
@CompileStatic
final class ControllerOwner {

    /** Named rather than referred to, because the module it is in is not a dependency of this one. */
    private static final String RESOURCE_ANNOTATION = 'grails.rest.Resource'

    private ControllerOwner() {
    }

    /**
     * The plugin the controller comes from, or null for one of the application. A controller generated for a domain
     * class annotated with {@code @Resource} does not name its plugin itself, and comes from that of the domain class.
     */
    static String pluginOf(GrailsControllerClass controller) {
        controller.pluginName ?: GrailsVersionUtils.getPluginName(resourceOf(controller.clazz))
    }

    /** The domain class a controller was generated for, which it is named after, or null where it was not. */
    private static Class<?> resourceOf(Class<?> controller) {
        if (!controller.name.endsWith(ControllerArtefactHandler.TYPE)) {
            return null
        }
        String name = controller.name[0..<-ControllerArtefactHandler.TYPE.length()]
        try {
            Class<?> resource = Class.forName(name, false, controller.classLoader)
            return resource.annotations.any { it.annotationType().name == RESOURCE_ANNOTATION } ? resource : null
        }
        catch (ClassNotFoundException | LinkageError ignored) {
            return null
        }
    }
}

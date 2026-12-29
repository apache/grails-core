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
package org.grails.web.beans

import groovy.transform.CompileStatic

import jakarta.servlet.ServletContext

import org.springframework.beans.PropertyEditorRegistrar
import org.springframework.beans.PropertyEditorRegistry
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.support.WebApplicationContextUtils

import grails.util.Environment
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * @author Graeme Rocher
 * @since 2.4
 */
@CompileStatic
class PropertyEditorRegistryUtils {

    private static final String PROPERTY_EDITOR_REGISTRARS = 'org.codehaus.groovy.grails.PROPERTY_EDITOR_REGISTRARS'

    /**
     * Registers all known
     *
     * @param grailsWebRequest
     * @param registry
     * @param locale
     */
    static void registerCustomEditors(GrailsWebRequest grailsWebRequest, PropertyEditorRegistry registry, Locale locale) {
        LocalizedPropertyEditorRegistry.registerDefaultEditors(registry, locale)

        ServletContext servletContext = grailsWebRequest != null ? grailsWebRequest.getServletContext() : null
        registerCustomEditorsFromContext(servletContext, registry)
    }

    /**
     * Creates the registry of a request, holding the same editors that
     * {@link #registerCustomEditors(GrailsWebRequest, PropertyEditorRegistry, Locale)} registers. The number and
     * date editors are only created once they are looked up.
     *
     * @param grailsWebRequest The web request the registry is for
     * @param locale The locale of the number and date editors
     * @return The registry
     * @since 10.0
     */
    static PropertyEditorRegistry createPropertyEditorRegistry(GrailsWebRequest grailsWebRequest, Locale locale) {
        PropertyEditorRegistry registry = new LocalizedPropertyEditorRegistry(locale)
        registerCustomEditorsFromContext(grailsWebRequest?.servletContext, registry)
        registry
    }

    /**
     * Collects all PropertyEditorRegistrars in the application context and
     * calls them to register their custom editors
     *
     * @param servletContext
     * @param registry The PropertyEditorRegistry instance
     */
    private static void registerCustomEditorsFromContext(ServletContext servletContext, PropertyEditorRegistry registry) {
        if (servletContext == null) {
            return
        }

        WebApplicationContext context = WebApplicationContextUtils.getWebApplicationContext(servletContext)
        if (context == null) {
            return
        }

        Map<String, PropertyEditorRegistrar> editors = (Map<String, PropertyEditorRegistrar>) servletContext.getAttribute(PROPERTY_EDITOR_REGISTRARS)
        if (editors == null) {
            editors = context.getBeansOfType(PropertyEditorRegistrar)
            if (!Environment.isDevelopmentMode()) {
                servletContext.setAttribute(PROPERTY_EDITOR_REGISTRARS, editors)
            }
        }
        for (PropertyEditorRegistrar editorRegistrar : editors.values()) {
            editorRegistrar.registerCustomEditors(registry)
        }
    }
}

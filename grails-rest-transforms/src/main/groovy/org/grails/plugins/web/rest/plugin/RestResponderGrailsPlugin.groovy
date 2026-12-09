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
package org.grails.plugins.web.rest.plugin

import groovy.transform.CompileStatic

import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.context.MessageSource
import org.springframework.core.env.Environment

import grails.config.Settings
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.plugins.Plugin
import grails.plugins.PluginCapabilities
import grails.plugins.event.ResourceChangeEvent
import grails.plugins.metadata.GrailsPluginDescriptor
import grails.rest.Resource
import grails.rest.render.errors.ValidationProblemDetailFactory
import org.grails.core.artefact.ControllerArtefactHandler
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.plugins.web.rest.render.DefaultRendererRegistry
import org.grails.plugins.web.rest.render.SpringMessageConverters

/**
 * @since 2.3
 * @author Graeme Rocher
 */
@CompileStatic
@GrailsPluginDescriptor(
        provides = [PluginCapabilities.REST],
        before = ['controllers'],
        observe = ['domainClass'])
class RestResponderGrailsPlugin extends Plugin {

    private static final Log LOG = LogFactory.getLog(RestResponderGrailsPlugin)

    GrailsApplication grailsApplication

    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            RestResponderGrailsPlugin.registryResourceControllers(grailsApplication)

            registry.registerBean('rendererRegistry', DefaultRendererRegistry) {
                it.lazyInit().supplier {
                    DefaultRendererRegistry rendererRegistry = new DefaultRendererRegistry()
                    rendererRegistry.modelSuffix = environment.getProperty(Settings.SCAFFOLDING_DOMAIN_SUFFIX, '')
                    return rendererRegistry
                }
            }
            // Both are infrastructure beans, which an application @Bean of the same name replaces, whereas
            // configuration classes are read after plugins register their beans, and Spring keeps an
            // application bean that is already defined.
            registry.registerBean('defaultValidationProblemDetailFactory', ValidationProblemDetailFactory) {
                // A fallback candidate: an application's own factory bean, whatever its name, is
                // the one the renderers autowire.
                it.fallback().infrastructure().supplier {
                    // Resolves each error through the application's MessageSource, so a validation
                    // response carries the message for the current locale with its arguments
                    // substituted rather than the raw default template.
                    new ValidationProblemDetailFactory(false, it.bean('messageSource', MessageSource))
                }
            }
            registry.registerBean('validationProblemDetailFactory', ValidationProblemDetailFactory) {
                // Controllers autowire by name: under this name, the factory the renderers autowire
                // by type, which this bean is left out of.
                it.notAutowirable().infrastructure().supplier { it.bean(ValidationProblemDetailFactory) }
            }
            registry.registerBean('springMessageConverters', SpringMessageConverters)
        }
    }

    @Override
    void onChange(ResourceChangeEvent event) {
        RestResponderGrailsPlugin.registryResourceControllers(grailsApplication)
    }

    @CompileStatic
    static void registryResourceControllers(GrailsApplication app) {
        for (GrailsClass grailsClass in app.getArtefacts(DomainClassArtefactHandler.TYPE)) {
            final clazz = grailsClass.clazz
            if (clazz.getAnnotation(Resource)) {
                String controllerClassName = "${clazz.name}Controller"
                if (!app.getArtefact(ControllerArtefactHandler.TYPE, controllerClassName)) {
                    try {
                        app.addArtefact(ControllerArtefactHandler.TYPE, app.classLoader.loadClass(controllerClassName))
                    } catch (ClassNotFoundException ignored) {

                    }
                }
            }
        }
    }
}

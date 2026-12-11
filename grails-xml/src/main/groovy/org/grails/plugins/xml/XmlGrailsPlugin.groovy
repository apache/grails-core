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
package org.grails.plugins.xml

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment

import grails.config.Settings
import grails.converters.XML
import grails.plugins.Plugin
import grails.plugins.PluginCapabilities
import grails.plugins.metadata.GrailsPluginDescriptor
import org.grails.web.converters.configuration.ObjectMarshallerRegisterer
import org.grails.plugins.web.rest.render.SpringMessageConverters
import org.grails.plugins.web.rest.render.xml.DefaultXmlRenderer
import org.grails.web.converters.configuration.XmlConvertersConfigurationInitializer
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.converters.marshaller.xml.ValidationErrorsMarshaller
import org.grails.web.databinding.bindingsource.HalXmlDataBindingSourceCreator
import org.grails.web.databinding.bindingsource.XmlDataBindingSourceCreator

/**
 * Provides optional XML conversion, rendering, and request binding support.
 *
 * @since 9.0
 */
@CompileStatic
@GrailsPluginDescriptor(
        provides = [PluginCapabilities.XML],
        dependsOn = ['converters:${plugin.version}', 'dataBinding:${plugin.version}', 'restResponder:${plugin.version}'])
class XmlGrailsPlugin extends Plugin {

    private static <T extends DefaultXmlRenderer> T configure(T renderer, Environment environment,
            SpringMessageConverters converters) {
        renderer.encoding = environment.getProperty('grails.converters.encoding', 'UTF-8')
        renderer.useSpringXml = environment.getProperty(Settings.WEB_RENDERING_XML_SPRING, Boolean,
                Boolean.valueOf(Settings.WEB_RENDERING_XML_SPRING_DEFAULT))
        if (converters != null) {
            renderer.springHttpMessageConvertersSupplier = converters::getConverters
        }
        return renderer
    }

    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            registry.registerBean('xmlErrorsMarshaller', ValidationErrorsMarshaller)
            registry.registerBean('xmlConvertersConfigurationInitializer', XmlConvertersConfigurationInitializer)
            registry.registerBean('xmlDataBindingSourceCreator', XmlDataBindingSourceCreator)
            registry.registerBean('halXmlDataBindingSourceCreator', HalXmlDataBindingSourceCreator)
            // Contributed as Renderer beans, which DefaultRendererRegistry autowires: registering
            // them from a bean that holds a registry reference can write into an instance nothing
            // reads, because the harness rebuilds that singleton.
            registry.registerBean('grailsXmlRenderer', XmlFallbackRenderer) {
                it.supplier {
                    XmlFallbackRenderer renderer = new XmlFallbackRenderer()
                    // Set here as well as autowired, so the bean works in a factory that does not
                    // process @Autowired, as the plugin's own spec uses.
                    renderer.groovyPageLocatorProvider = it.beanProvider(GrailsConventionGroovyPageLocator)
                    configure(renderer, environment, it.beanProvider(SpringMessageConverters).getIfAvailable())
                }
            }
            registry.registerBean('grailsXmlErrorsRenderer', XmlErrorsRenderer) {
                it.supplier {
                    configure(new XmlErrorsRenderer(), environment,
                            it.beanProvider(SpringMessageConverters).getIfAvailable())
                }
            }
            registry.registerBean('errorsXmlMarshallerRegisterer', ObjectMarshallerRegisterer) {
                it.supplier {
                    new ObjectMarshallerRegisterer(
                            marshaller: it.bean('xmlErrorsMarshaller', ValidationErrorsMarshaller),
                            converterClass: XML
                    )
                }
            }
        }
    }
}

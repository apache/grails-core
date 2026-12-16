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
package org.grails.plugins.services

import java.lang.reflect.Modifier

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.core.env.Environment

import grails.config.Settings
import grails.core.GrailsServiceClass
import grails.plugins.Plugin
import grails.plugins.PluginCapabilities
import grails.plugins.event.ResourceChangeEvent
import grails.plugins.metadata.GrailsPluginDescriptor
import org.grails.core.artefact.ServiceArtefactHandler
import org.grails.core.exceptions.GrailsConfigurationException

/**
 * Configures services in the Spring context.
 *
 * @author Graeme Rocher
 * @since 0.4
 */
@CompileStatic
@GrailsPluginDescriptor(
        provides = [PluginCapabilities.SERVICES],
        after = ['hibernate'],
        watchedResources = ['file:./grails-app/services/**/*Service.groovy',
                                'file:./plugins/*/grails-app/services/**/*Service.groovy'])
class ServicesGrailsPlugin extends Plugin  {

    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            final boolean springTransactionManagement = environment.getProperty(Settings.SPRING_TRANSACTION_MANAGEMENT, Boolean, false)
            if (springTransactionManagement) {
                throw new GrailsConfigurationException('Spring proxy-based transaction management no longer supported. Yes the @grails.gorm.transactions.Transactional annotation instead')
            }

            // Service beans autowire by name and use per-service scopes, which the BeanRegistry
            // API cannot express — their definitions are contributed by a dedicated post-processor
            registry.registerBean('serviceBeanDefinitionsPostProcessor', ServiceBeanDefinitionsPostProcessor) {
                it.infrastructure().supplier {
                    new ServiceBeanDefinitionsPostProcessor(grailsApplication, manager)
                }
            }

            registry.registerBean('serviceBeanAliasPostProcessor', ServiceBeanAliasPostProcessor)
        }
    }

    @Override
    void onChange(ResourceChangeEvent event) {
        Object source = event.source()
        if (!source || !applicationContext) {
            return
        }

        if (source instanceof Class) {
            def application = grailsApplication
            Class<?> javaClass = (Class<?>) source
            // do nothing for abstract classes
            if (Modifier.isAbstract(javaClass.modifiers)) {
                return
            }
            GrailsServiceClass serviceClass = (GrailsServiceClass) application.addArtefact(ServiceArtefactHandler.TYPE, javaClass)
            String serviceName = serviceClass.propertyName
            Object scope = serviceClass.getPropertyValue('scope')

            registerReloadedBean(serviceName, serviceClass.clazz) { GenericBeanDefinition bean ->
                bean.autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
                if (scope) {
                    bean.scope = scope.toString()
                }
            }
        }
    }

}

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
package grails.plugin.springsecurity

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.annotation.AnnotationAwareOrderComparator

import grails.plugins.Plugin
import grails.spring.BeanBuilder

/**
 * Registers the beans of a plugin the way an application's start does: the plugin's {@code doWithSpring} hook, its bean
 * registrar, and then the bean definition post-processors the registrar registered, which Spring calls by itself only
 * while it refreshes a context.
 */
@CompileStatic
final class PluginBeanRegistration {

    private PluginBeanRegistration() {
    }

    /**
     * Registers the beans of a plugin in an application context that has already been refreshed, and creates them.
     *
     * @param plugin the plugin
     * @param context the application context
     */
    static void register(Plugin plugin, ConfigurableApplicationContext context) {
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) context
        Map<String, BeanDefinition> before = definitions(registry)
        plugin.doWithSpring(new BeanBuilder(null, plugin.grailsApplication.classLoader))
        BeanRegistrar registrar = plugin.beanRegistrar()
        new BeanRegistryAdapter(registry, context.beanFactory, context.environment, registrar.getClass()).register(registrar)
        List<BeanDefinitionRegistryPostProcessor> postProcessors = registry.beanDefinitionNames.findAll { String name ->
            !before[name].is(registry.getBeanDefinition(name)) && context.beanFactory.isTypeMatch(name, BeanDefinitionRegistryPostProcessor)
        }.collect { String name -> context.beanFactory.getBean(name, BeanDefinitionRegistryPostProcessor) }
        AnnotationAwareOrderComparator.sort(postProcessors)
        postProcessors.each { BeanDefinitionRegistryPostProcessor postProcessor -> postProcessor.postProcessBeanDefinitionRegistry(registry) }
        context.beanFactory.preInstantiateSingletons()
    }

    /**
     * Registers the definitions of the beans of a plugin, and nothing else, in a registry.
     *
     * @param plugin the plugin
     * @param target the registry
     */
    static void registerDefinitions(Plugin plugin, BeanDefinitionRegistry target) {
        GenericApplicationContext scratch = new GenericApplicationContext()
        plugin.doWithSpring(new BeanBuilder(null, plugin.grailsApplication.classLoader))
        BeanRegistrar registrar = plugin.beanRegistrar()
        new BeanRegistryAdapter(scratch, scratch.beanFactory, scratch.environment, registrar.getClass()).register(registrar)
        List<BeanDefinitionRegistryPostProcessor> postProcessors = scratch.beanFactory
                .getBeansOfType(BeanDefinitionRegistryPostProcessor, true, false).values().toList()
        AnnotationAwareOrderComparator.sort(postProcessors)
        postProcessors.each { BeanDefinitionRegistryPostProcessor postProcessor -> postProcessor.postProcessBeanDefinitionRegistry(target) }
    }

    private static Map<String, BeanDefinition> definitions(BeanDefinitionRegistry registry) {
        registry.beanDefinitionNames.collectEntries { String name -> [(name): registry.getBeanDefinition(name)] }
    }
}

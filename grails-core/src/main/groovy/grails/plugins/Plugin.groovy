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
package grails.plugins

import java.util.function.Consumer

import groovy.transform.CompileStatic

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.context.ConfigurableApplicationContext

import grails.config.Config
import grails.core.GrailsApplication
import grails.core.GrailsApplicationLifeCycle
import grails.core.support.GrailsApplicationAware
import grails.plugins.event.ConfigChangeEvent
import grails.plugins.event.PluginShutdownEvent
import grails.plugins.event.PluginStartupEvent
import grails.plugins.event.ResourceChangeEvent
import grails.util.Environment
import org.grails.spring.context.support.MapBasedSmartPropertyOverrideConfigurer

/**
 * The super class of every Grails plugin. A plugin is a concrete subclass annotated with
 * {@link grails.plugins.metadata.GrailsPluginDescriptor}, which declares its name, ordering and other
 * metadata; the subclass overrides the hooks it needs ({@link #beanRegistrar()},
 * {@link #doWithApplicationContext()}, {@link #onChange(Map)} and the rest), and declares its beans with
 * {@link #beanRegistrar()} or a {@code beans} block.
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@CompileStatic
abstract class Plugin implements GrailsApplicationLifeCycle, GrailsApplicationAware, ApplicationContextAware, PluginManagerAware {

    /**
     * Default no-argument constructor.
     */
    protected Plugin() {
    }

    /**
     * Constructor-injection option for plugins that prefer receiving their {@link PluginContext}
     * at construction time rather than via mutable field setters.
     *
     * @param context the immutable plugin context
     * @since 10.0
     */
    protected Plugin(PluginContext context) {
        if (context != null) {
            this.plugin = context.plugin()
            this.grailsApplication = context.application()
            this.pluginManager = context.pluginManager()
        }
    }

    /**
     * The {@link GrailsApplication} instance
     */
    GrailsApplication grailsApplication
    /**
     * The {@link grails.plugins.GrailsPlugin} definition for this plugin
     */
    GrailsPlugin plugin
    /**
     * The {@link GrailsPluginManager} instance
     */
    GrailsPluginManager pluginManager

    /**
     * @return The current Grails {@link Environment}
     */
    Environment getEnvironment() { Environment.current }

    /**
     * @return The {@link Config} instance for this plugin
     */
    Config getConfig() { grailsApplication.config }
    /**
     * The {@link GrailsPluginManager} instance
     */
    GrailsPluginManager getManager() { pluginManager }

    /**
     * The {@link ApplicationContext} instance
     */
    private ApplicationContext applicationContext

    /**
     * @return The ApplicationContext
     */
    ConfigurableApplicationContext getApplicationContext() {
        if (applicationContext instanceof ConfigurableApplicationContext) {
            return (ConfigurableApplicationContext) applicationContext
        }
        return null
    }

    @Override
    void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext
    }
    /**
     * Sub classes should override to register beans with the Spring Framework
     * {@link org.springframework.beans.factory.BeanRegistry} using a
     * {@link org.springframework.beans.factory.BeanRegistrar}. With a {@code beans} block, which the
     * compiler turns into an auto-configuration, it is how a plugin contributes beans.
     *
     * <p>The returned registrar is applied before Spring Boot auto-configuration is processed, plugin by
     * plugin in load order, so beans registered here take precedence over Boot's
     * {@code @ConditionalOnMissingBean} defaults, and a plugin loaded later replaces a bean of the same
     * name that an earlier plugin registered. A definition the {@code BeanRegistry} API cannot express,
     * such as an abstract parent, an alias or autowiring by name, is registered by a
     * {@link org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor} that the
     * registrar registers; implementing {@link org.springframework.core.PriorityOrdered} with
     * {@link org.springframework.core.Ordered#HIGHEST_PRECEDENCE} runs it at the same point.</p>
     *
     * @return A {@link org.springframework.beans.factory.BeanRegistrar} that registers beans,
     * or {@code null} if none (the default)
     * @since 8.0
     */
    @Override
    BeanRegistrar beanRegistrar() { null }

    /**
     * Invoked once the {@link ApplicationContext} has been refreshed, for each plugin in load order. This is
     * where a plugin adds dynamic methods or properties and works with the beans of the refreshed context.
     * Subclasses should override.
     */
    @Override
    void doWithApplicationContext() {
        // no-op
    }

    /**
     * Invoked when an object this plugin is watching changes.
     * Prefer overriding {@link #onChange(ResourceChangeEvent)} in new plugins.
     *
     * @param event The event
     */
    void onChange(Map<String, Object> event) {
        // no-op
    }

    /**
     * Strongly-typed hook invoked when a watched class or resource changes.
     * Delegates to {@link #onChange(Map)} by default.
     *
     * @param event The typed resource change event
     * @since 10.0
     */
    void onChange(ResourceChangeEvent event) {
        onChange(event.toMap())
    }

    /**
     * Invoked when the application configuration changes.
     * Prefer overriding {@link #onConfigChange(ConfigChangeEvent)} in new plugins.
     *
     * @param event The event
     */
    @Override
    void onConfigChange(Map<String, Object> event) {
        // no-op
    }

    /**
     * Strongly-typed hook invoked when the application configuration changes.
     * Delegates to {@link #onConfigChange(Map)} by default.
     *
     * @param event The typed config change event
     * @since 10.0
     */
    void onConfigChange(ConfigChangeEvent event) {
        onConfigChange(event.toMap())
    }

    @Override
    void onStartup(Map<String, Object> event) {
        // no-op
    }

    /**
     * Strongly-typed hook invoked when the Grails application finishes starting up.
     * Delegates to {@link #onStartup(Map)} by default.
     *
     * @param event The typed startup event
     * @since 10.0
     */
    void onStartup(PluginStartupEvent event) {
        onStartup(event.toMap())
    }

    /**
     * Invoked when the {@link ApplicationContext} is closed.
     * Prefer overriding {@link #onShutdown(PluginShutdownEvent)} in new plugins.
     *
     * @param event The event
     */
    @Override
    void onShutdown(Map<String, Object> event) {
        // no-op
    }

    /**
     * Strongly-typed hook invoked when the {@link ApplicationContext} is closed.
     * Delegates to {@link #onShutdown(Map)} by default.
     *
     * @param event The typed shutdown event
     * @since 10.0
     */
    void onShutdown(PluginShutdownEvent event) {
        onShutdown(event.toMap())
    }

    /**
     * Registers or replaces a bean definition in the live {@link ApplicationContext} during
     * development-time reloading (for example from {@link #onChange(ResourceChangeEvent)}),
     * applying Grails configuration bean property overrides afterward.
     *
     * @param beanName the Spring bean name to register or replace
     * @param beanClass the bean implementation class
     * @param customizer optional customizer for the {@link GenericBeanDefinition}
     * @since 10.0
     */
    protected void registerReloadedBean(String beanName, Class<?> beanClass,
            Consumer<GenericBeanDefinition> customizer = null) {
        ConfigurableApplicationContext ctx = getApplicationContext()
        if (ctx instanceof BeanDefinitionRegistry) {
            GenericBeanDefinition beanDefinition = new GenericBeanDefinition()
            beanDefinition.setBeanClass(beanClass)
            if (customizer != null) {
                customizer.accept(beanDefinition)
            }
            ((BeanDefinitionRegistry) ctx).registerBeanDefinition(beanName, beanDefinition)
            new MapBasedSmartPropertyOverrideConfigurer(grailsApplication: grailsApplication)
                    .postProcessBeanFactory(ctx.beanFactory)
        }
    }
}

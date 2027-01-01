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
package org.grails.datastore.gorm.plugin.support

import java.beans.Introspector

import groovy.transform.CompileStatic

import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory

import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.ResolvableType

import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean
import org.grails.datastore.mapping.config.DatastoreServiceMethodInvokingFactoryBean
import org.grails.datastore.mapping.reflect.NameUtils
import org.grails.datastore.mapping.services.Service
import org.grails.datastore.mapping.services.ServiceDefinition
import org.grails.datastore.mapping.services.SoftServiceLoader

/**
 * Registers the beans of a GORM datastore that a configuration class cannot declare with a bean method, because their
 * names are computed, such as the bean of each data service, or because they are aliases, each only when the registry
 * has nothing under its name.
 *
 * <p>A registry has nothing under a name when it has no bean definition, no singleton and no alias of that name, the
 * test a {@code @ConditionalOnMissingBean(name = ..., search = SearchStrategy.CURRENT)} of the local bean factory
 * makes, so a bean another plugin or the application registered under the name by any route that runs before the
 * datastore's beans are registered is the one the context keeps.</p>
 *
 * @since 10.0
 */
@CompileStatic
final class DatastoreBeanDefinitions {

    private static final Log LOG = LogFactory.getLog(DatastoreBeanDefinitions)

    /** The names of the plugins of GORM for Hibernate. */
    private static final String HIBERNATE_PLUGIN_NAME = /hibernate\d*/

    private DatastoreBeanDefinitions() {
    }

    /**
     * Whether the registry has nothing under the name: no bean definition, no singleton and no alias. The singletons of
     * an application context are those of its bean factory.
     *
     * @param registry the registry, or an application context
     * @param name the name
     * @return whether the name is free
     */
    static boolean isMissing(BeanDefinitionRegistry registry, String name) {
        Object singletons = registry instanceof ConfigurableApplicationContext ? ((ConfigurableApplicationContext) registry).beanFactory : registry
        !(registry.containsBeanDefinition(name) ||
                (singletons instanceof SingletonBeanRegistry && ((SingletonBeanRegistry) singletons).containsSingleton(name)) ||
                registry.isAlias(name))
    }

    /**
     * Registers the definition under the name, when the registry has nothing under it.
     *
     * @param registry the registry
     * @param name the name
     * @param definition the definition
     * @return whether the definition was registered
     */
    static boolean registerIfMissing(BeanDefinitionRegistry registry, String name, BeanDefinition definition) {
        if (isMissing(registry, name)) {
            registry.registerBeanDefinition(name, definition)
            return true
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Keeping the bean [${name}] the context already has")
        }
        false
    }

    /**
     * Has the alias name the bean, when the registry has the bean and nothing under the alias, so that a bean another
     * plugin or the application registered under the alias is kept, and the bean stays registered under its own name.
     *
     * @param registry the registry
     * @param name the name of the bean
     * @param alias the alias
     * @return whether the alias was registered
     */
    static boolean registerAliasIfMissing(BeanDefinitionRegistry registry, String name, String alias) {
        if (isMissing(registry, alias) && !isMissing(registry, name)) {
            registry.registerAlias(name, alias)
            return true
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("Keeping the bean [${alias}] the context already has, rather than having it name [${name}]")
        }
        false
    }

    /**
     * Whether a datastore is secondary to GORM for Hibernate: the plugin manager of the registry, registered before the
     * configuration classes are read, has loaded a Hibernate plugin. A secondary datastore names its data services
     * after itself and leaves {@code grailsDomainClassMappingContext} to GORM for Hibernate.
     *
     * @param registry the registry, whose singleton the plugin manager is
     * @return whether a Hibernate plugin is loaded
     */
    static boolean isSecondaryToHibernate(BeanDefinitionRegistry registry) {
        Object singletons = registry instanceof ConfigurableApplicationContext ? ((ConfigurableApplicationContext) registry).beanFactory : registry
        Object pluginManager = singletons instanceof SingletonBeanRegistry ?
                ((SingletonBeanRegistry) singletons).getSingleton(GrailsPluginManager.BEAN_NAME) : null
        isSecondaryToHibernate(pluginManager instanceof GrailsPluginManager ? (GrailsPluginManager) pluginManager : null)
    }

    /**
     * Whether a datastore is secondary to GORM for Hibernate: the plugin manager has loaded a Hibernate plugin.
     *
     * @param pluginManager the plugin manager, or {@code null} for none
     * @return whether a Hibernate plugin is loaded
     */
    static boolean isSecondaryToHibernate(GrailsPluginManager pluginManager) {
        pluginManager != null && pluginManager.allPlugins.any { GrailsPlugin plugin -> plugin.name ==~ HIBERNATE_PLUGIN_NAME }
    }

    /**
     * The data services the class path declares, by bean name: the name the service gives itself, or its class name
     * decapitalized, after the prefix when one is given, as a datastore that is secondary to GORM for Hibernate names
     * them.
     *
     * @param classLoader the class loader the services are loaded with
     * @param prefix the prefix of each name, such as {@code mongo}, or {@code null} for none
     * @return the class of each data service, by bean name, in the order the class path declares them
     */
    static Map<String, Class<?>> dataServices(ClassLoader classLoader, String prefix) {
        Map<String, Class<?>> services = [:]
        for (ServiceDefinition<Service> serviceDefinition : SoftServiceLoader.load(Service, classLoader)) {
            if (!serviceDefinition.isPresent()) {
                continue
            }
            Class<Service> type = serviceDefinition.type
            Class<?> serviceClass = serviceClassOf(type, classLoader)
            if (serviceClass == null || serviceClass == Object) {
                continue
            }
            grails.gorm.services.Service annotation = type.getAnnotation(grails.gorm.services.Service)
            String serviceName = annotation?.name()
            if (!serviceName) {
                serviceName = Introspector.decapitalize(serviceClass.simpleName)
            }
            if (prefix) {
                serviceName = prefix + NameUtils.capitalize(serviceName)
            }
            services.put(serviceName, serviceClass)
        }
        services
    }

    /**
     * The definition of the bean of a data service, which the datastore of the given bean name implements.
     *
     * @param datastoreBeanName the name of the datastore bean
     * @param serviceClass the class of the data service
     * @return the definition
     */
    static RootBeanDefinition dataService(String datastoreBeanName, Class<?> serviceClass) {
        RootBeanDefinition definition = new RootBeanDefinition(DatastoreServiceMethodInvokingFactoryBean)
        definition.constructorArgumentValues.addIndexedArgumentValue(0, serviceClass)
        definition.propertyValues.add('targetObject', new RuntimeBeanReference(datastoreBeanName))
        definition.propertyValues.add('targetMethod', 'getService')
        definition.propertyValues.add('arguments', [serviceClass])
        definition
    }

    /**
     * A factory bean of the object the expression evaluates to. The type of the object is stated as an attribute as
     * well as by the target type, so that a lookup by type does not create the factory bean to ask it, which would
     * evaluate the expression: one that reaches the datastore while a collaborator of the datastore is being looked up
     * by type would ask for the datastore while it is being created.
     *
     * @param type the type of the object
     * @param expression the expression, such as {@code #{hibernateDatastore.sessionFactory}}
     * @return the definition
     */
    static RootBeanDefinition instanceOf(Class<?> type, String expression) {
        RootBeanDefinition definition = new RootBeanDefinition()
        definition.targetType = ResolvableType.forClassWithGenerics(InstanceFactoryBean, type)
        definition.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, type)
        definition.beanClass = InstanceFactoryBean
        ConstructorArgumentValues arguments = new ConstructorArgumentValues()
        arguments.addGenericArgumentValue(expression)
        definition.constructorArgumentValues = arguments
        definition
    }

    /** The class a generated {@code $FooImplementation} implements, or the service class itself. */
    private static Class<?> serviceClassOf(Class<Service> type, ClassLoader classLoader) {
        String simpleName = type.simpleName
        if (simpleName.startsWith('$') && simpleName.endsWith('Implementation')) {
            return classLoader.loadClass("${type.package.name}.${simpleName.substring(1, simpleName.length() - 'Implementation'.length())}".toString())
        }
        type
    }
}

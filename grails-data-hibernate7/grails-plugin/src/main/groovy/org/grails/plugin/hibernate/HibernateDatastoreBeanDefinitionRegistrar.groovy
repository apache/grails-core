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
package org.grails.plugin.hibernate

import java.beans.Introspector

import groovy.transform.CompileStatic

import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory
import org.hibernate.SessionFactory

import org.springframework.beans.factory.BeanClassLoaderAware
import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.EnvironmentAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.ResolvableType
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver
import org.springframework.core.env.PropertySource
import org.springframework.core.type.AnnotationMetadata
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.util.ClassUtils

import org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean
import org.grails.datastore.mapping.config.DatastoreServiceMethodInvokingFactoryBean
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.services.Service
import org.grails.datastore.mapping.services.ServiceDefinition
import org.grails.datastore.mapping.services.SoftServiceLoader

/**
 * Registers the beans of {@link HibernateDatastoreConfiguration} whose names are computed: the data source bean of
 * each additional data source, its session factory and its transaction manager, and one bean per data service. It
 * also has {@code autoTimestampEventListener}, the name the listener of the default data source had before, name the
 * {@code hibernateAutoTimestampEventListener} bean.
 *
 * <p>Each is registered only when the registry has no bean definition, singleton or alias under its name, the same
 * test a {@code @ConditionalOnMissingBean(name = ...)} of the local bean factory makes, so a bean another plugin or
 * the application registered under the name by any route that runs before the configuration is read is the one the
 * context keeps. The alias is registered under the same rule, once the configuration has registered the bean it
 * names; a bean method cannot give its bean an alias only where the name is free.</p>
 *
 * <p>The {@code dataSource} bean of the default data source is not registered here: the
 * {@code HibernateDatastoreConnectionSourcesRegistrar} post-processor registers it after the configuration classes
 * are read, so Spring Boot's JDBC auto-configurations do not see it while they decide on a data source of their
 * own.</p>
 *
 * <p>The names of the data sources are read from the {@link HibernateDatastoreSetup} singleton, when one is
 * registered; otherwise from the configuration of the {@code grailsApplication} singleton; otherwise from the
 * environment.</p>
 */
@CompileStatic
class HibernateDatastoreBeanDefinitionRegistrar implements ImportBeanDefinitionRegistrar, EnvironmentAware, BeanClassLoaderAware {

    private static final Log LOG = LogFactory.getLog(HibernateDatastoreBeanDefinitionRegistrar)

    static final String HIBERNATE_DATASTORE = 'hibernateDatastore'

    /** The listener of the default data source, which the configuration registers. */
    static final String AUTO_TIMESTAMP_EVENT_LISTENER = 'hibernateAutoTimestampEventListener'

    /** The name the listener of the default data source had before, an alias of {@link #AUTO_TIMESTAMP_EVENT_LISTENER}. */
    static final String AUTO_TIMESTAMP_EVENT_LISTENER_ALIAS = 'autoTimestampEventListener'

    private static final String GRAILS_APPLICATION_CLASS_NAME = 'grails.core.GrailsApplication'
    private static final String GRAILS_APPLICATION_BEAN_NAME = 'grailsApplication'

    private Environment environment
    private ClassLoader classLoader = HibernateDatastoreBeanDefinitionRegistrar.classLoader

    @Override
    void setEnvironment(Environment environment) {
        this.environment = environment
    }

    @Override
    void setBeanClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        Collection<String> dataSourceNames = dataSourceNames(registry)
        for (String dataSourceName in dataSourceNames) {
            if (dataSourceName != ConnectionSource.DEFAULT) {
                registerIfMissing(registry, "${Settings.SETTING_DATASOURCE}_${dataSourceName}".toString(), dataSourceOf(dataSourceName))
            }
        }
        for (String dataSourceName in dataSourceNames) {
            if (dataSourceName == ConnectionSource.DEFAULT || dataSourceName == Settings.SETTING_DATASOURCE) {
                continue
            }
            registerIfMissing(registry, "sessionFactory_${dataSourceName}".toString(), instanceOf(SessionFactory,
                    "#{${HIBERNATE_DATASTORE}.getDatastoreForConnection('${dataSourceName}').sessionFactory}".toString()))
            registerIfMissing(registry, "transactionManager_${dataSourceName}".toString(), instanceOf(PlatformTransactionManager,
                    "#{${HIBERNATE_DATASTORE}.getDatastoreForConnection('${dataSourceName}').transactionManager}".toString()))
        }
        dataServices().each { String serviceName, Class<?> serviceClass ->
            registerIfMissing(registry, serviceName, dataServiceOf(serviceClass))
        }
        registerAliasIfMissing(registry, AUTO_TIMESTAMP_EVENT_LISTENER, AUTO_TIMESTAMP_EVENT_LISTENER_ALIAS)
    }

    /**
     * Whether the registry has nothing under the name: no bean definition, no singleton and no alias, as a
     * {@code @ConditionalOnMissingBean(name = ..., search = SearchStrategy.CURRENT)} tests it.
     */
    static boolean isMissing(BeanDefinitionRegistry registry, String name) {
        !(registry.containsBeanDefinition(name) ||
                (registry instanceof SingletonBeanRegistry && ((SingletonBeanRegistry) registry).containsSingleton(name)) ||
                registry.isAlias(name))
    }

    private static void registerIfMissing(BeanDefinitionRegistry registry, String name, RootBeanDefinition definition) {
        if (isMissing(registry, name)) {
            registry.registerBeanDefinition(name, definition)
        }
        else if (LOG.isDebugEnabled()) {
            LOG.debug("Keeping the bean [${name}] the context already has")
        }
    }

    /**
     * Has the alias name the bean, when the registry has the bean and nothing under the alias, so that a bean another
     * plugin or the application registered under the alias is kept, and the bean stays registered under its own name.
     */
    private static void registerAliasIfMissing(BeanDefinitionRegistry registry, String name, String alias) {
        if (isMissing(registry, alias) && !isMissing(registry, name)) {
            registry.registerAlias(name, alias)
        }
        else if (LOG.isDebugEnabled()) {
            LOG.debug("Keeping the bean [${alias}] the context already has, rather than having it name [${name}]")
        }
    }

    /**
     * The names of the data sources, the default connection source first: those of the setup registered for the
     * datastore, else of the configuration of the Grails application, else of the environment.
     */
    protected Collection<String> dataSourceNames(BeanDefinitionRegistry registry) {
        Object setup = singleton(registry, HibernateDatastoreSetup.BEAN_NAME)
        if (setup instanceof HibernateDatastoreSetup) {
            return ((HibernateDatastoreSetup) setup).dataSourceNames
        }
        Object grailsApplication = singleton(registry, GRAILS_APPLICATION_BEAN_NAME)
        if (grailsApplication != null && ClassUtils.isPresent(GRAILS_APPLICATION_CLASS_NAME, classLoader)) {
            PropertyResolver config = GrailsApplicationConfiguration.of(grailsApplication)
            if (config != null) {
                return HibernateDatastoreSetup.dataSourceNames(config)
            }
        }
        Set<String> names = new LinkedHashSet<String>([ConnectionSource.DEFAULT])
        names.addAll(environmentDataSourceNames())
        names
    }

    /**
     * The names of the data sources the environment defines: those under {@code dataSources}, in the order of the
     * property sources, whether a property source holds them as properties of their own or as a map.
     */
    private Set<String> environmentDataSourceNames() {
        Set<String> names = new LinkedHashSet<String>()
        if (!(environment instanceof ConfigurableEnvironment)) {
            return names
        }
        String prefix = "${Settings.SETTING_DATASOURCES}.".toString()
        for (PropertySource<?> propertySource : ((ConfigurableEnvironment) environment).propertySources) {
            if (!(propertySource instanceof EnumerablePropertySource)) {
                continue
            }
            for (String name : ((EnumerablePropertySource<?>) propertySource).propertyNames) {
                if (name.startsWith(prefix)) {
                    names.addAll(HibernateDatastoreSetup.dataSourceNames([(name.substring(prefix.length())): (Object) null]))
                }
                else if (name == Settings.SETTING_DATASOURCES && propertySource.getProperty(name) instanceof Map) {
                    names.addAll(HibernateDatastoreSetup.dataSourceNames((Map<String, Object>) propertySource.getProperty(name)))
                }
            }
        }
        names
    }

    private static Object singleton(BeanDefinitionRegistry registry, String name) {
        registry instanceof SingletonBeanRegistry ? ((SingletonBeanRegistry) registry).getSingleton(name) : null
    }

    /**
     * The data services the class path declares, by bean name: the name the service gives itself, or its class name
     * decapitalized.
     */
    protected Map<String, Class<?>> dataServices() {
        Map<String, Class<?>> services = [:]
        for (ServiceDefinition<Service> serviceDefinition : SoftServiceLoader.load(Service, classLoader)) {
            if (!serviceDefinition.isPresent()) {
                continue
            }
            Class<Service> type = serviceDefinition.type
            Class<?> serviceClass = serviceClassOf(type)
            if (serviceClass == null || serviceClass == Object) {
                continue
            }
            grails.gorm.services.Service annotation = type.getAnnotation(grails.gorm.services.Service)
            String serviceName = annotation?.name()
            if (!serviceName) {
                serviceName = Introspector.decapitalize(serviceClass.simpleName)
            }
            services.put(serviceName, serviceClass)
        }
        services
    }

    /** The class a generated {@code $FooImplementation} implements, or the service class itself. */
    private Class<?> serviceClassOf(Class<Service> type) {
        String simpleName = type.simpleName
        if (simpleName.startsWith('$') && simpleName.endsWith('Implementation')) {
            return classLoader.loadClass("${type.package.name}.${simpleName.substring(1, simpleName.length() - 'Implementation'.length())}".toString())
        }
        type
    }

    /**
     * A factory bean of the object the expression evaluates to. The type of the object is stated as an attribute as
     * well as by the target type, so that a lookup by type does not create the factory bean to ask it, which would
     * evaluate the expression: one that reaches the datastore while a collaborator of the datastore is being looked up
     * by type would ask for the datastore while it is being created.
     */
    private static RootBeanDefinition instanceOf(Class type, String expression) {
        RootBeanDefinition definition = new RootBeanDefinition()
        definition.targetType = ResolvableType.forClassWithGenerics(InstanceFactoryBean, type)
        definition.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, type)
        definition.beanClass = InstanceFactoryBean
        ConstructorArgumentValues arguments = new ConstructorArgumentValues()
        arguments.addGenericArgumentValue(expression)
        definition.constructorArgumentValues = arguments
        definition
    }

    private static RootBeanDefinition dataSourceOf(String dataSourceName) {
        RootBeanDefinition definition = new RootBeanDefinition()
        definition.factoryBeanName = HIBERNATE_DATASTORE
        definition.factoryMethodName = 'getDataSource'
        definition.constructorArgumentValues.addIndexedArgumentValue(0, dataSourceName)
        definition
    }

    private static RootBeanDefinition dataServiceOf(Class<?> serviceClass) {
        RootBeanDefinition definition = new RootBeanDefinition(DatastoreServiceMethodInvokingFactoryBean)
        definition.constructorArgumentValues.addIndexedArgumentValue(0, serviceClass)
        definition.propertyValues.add('targetObject', new RuntimeBeanReference(HIBERNATE_DATASTORE))
        definition.propertyValues.add('targetMethod', 'getService')
        definition.propertyValues.add('arguments', [serviceClass])
        definition
    }

    /** Reads the configuration of a Grails application; loaded only where Grails is on the class path. */
    private static class GrailsApplicationConfiguration {

        static PropertyResolver of(Object grailsApplication) {
            grailsApplication instanceof grails.core.GrailsApplication ? ((grails.core.GrailsApplication) grailsApplication).config : null
        }
    }
}

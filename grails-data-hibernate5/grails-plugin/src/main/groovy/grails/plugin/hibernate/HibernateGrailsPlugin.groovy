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

package grails.plugin.hibernate

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.Environment

import grails.config.Config
import grails.core.GrailsClass
import grails.orm.bootstrap.HibernateDatastoreSpringInitializer
import grails.plugins.Plugin
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.datastore.gorm.plugin.support.ConfigSupport
import org.grails.orm.hibernate.support.HibernateDatastoreConnectionSourcesRegistrar
import org.grails.plugin.hibernate.HibernateDatastoreSetup
import org.grails.plugin.hibernate.HibernateMappingContextPreinitializer

/**
 * Plugin that integrates Hibernate into a Grails application.
 *
 * <p>The beans of GORM for Hibernate are registered by an auto-configuration that is read only while this plugin is
 * loaded, after the application's own configuration classes, and each only when the context has no bean of its
 * name. The plugin's {@code beanRegistrar()} prepares the configuration, and registers the post-processor that
 * registers the {@code dataSource} bean of the default data source and the {@code dataSource_<name>} bean of each
 * additional data source after the configuration classes are read.</p>
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@CompileStatic
class HibernateGrailsPlugin extends Plugin {

    public static final String DEFAULT_DATA_SOURCE_NAME = HibernateDatastoreSpringInitializer.DEFAULT_DATA_SOURCE_NAME

    /** The name of the post-processor that registers the data source beans. */
    static final String CONNECTION_SOURCES_REGISTRAR_BEAN_NAME = 'hibernateDatastoreConnectionSourcesRegistrar'

    def grailsVersion = '8.0.0-SNAPSHOT > *'

    def author = 'Apache Grails Team'
    def title = 'Hibernate 5 for Grails'
    def description = 'Provides integration between Grails and Hibernate 5 through GORM'
    def documentation = 'https://grails.apache.org/docs/latest/grails-data/'

    def observe = ['domainClass']
    def loadAfter = ['controllers', 'domainClass']
    def watchedResources = ['file:./grails-app/conf/hibernate/**.xml']
    def pluginExcludes = ['src/templates/**']

    def license = 'APACHE'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org']
    def issueManagement = [system: 'Github', url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']

    Set<String> dataSourceNames

    /**
     * Prepares the configuration, so that it converts a {@code String} to a {@code Class}, and registers the
     * post-processor that registers the {@code dataSource} bean of the default data source and the
     * {@code dataSource_<name>} bean of each additional data source, in that order, each when the context has no bean
     * of its name once the configuration classes have been read, as in Grails 9. So Spring Boot's JDBC
     * auto-configurations see no data source of GORM while they decide. The other beans are registered by the
     * auto-configuration this plugin enables.
     *
     * <p>The post-processor is registered as a bean definition that holds the names of the data sources, as a bean
     * definition the bean builder describes does, so that code generated ahead of time can build it. A bean another
     * plugin registered under its name before is kept.</p>
     *
     * <p>With {@code grails.gorm.hibernate.asyncBootstrap} it also starts building the mapping context of the domain
     * classes on a thread of its own with a {@link HibernateMappingContextPreinitializer}, since they are known from
     * here on.</p>
     */
    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            Config config = grailsApplication.config
            ConfigSupport.prepareConfig(config, applicationContext)
            dataSourceNames = HibernateDatastoreSetup.dataSourceNames(config)

            BeanDefinitionRegistry definitionRegistry = (BeanDefinitionRegistry) applicationContext
            if (!definitionRegistry.isBeanNameInUse(CONNECTION_SOURCES_REGISTRAR_BEAN_NAME)) {
                RootBeanDefinition definition = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
                definition.constructorArgumentValues.addIndexedArgumentValue(0, new ArrayList<String>(dataSourceNames))
                definitionRegistry.registerBeanDefinition(CONNECTION_SOURCES_REGISTRAR_BEAN_NAME, definition)
            }

            // the domain classes are known from here on, so with grails.gorm.hibernate.asyncBootstrap their mapping
            // context is built while the context goes on reading its bean definitions
            if (applicationContext instanceof ConfigurableApplicationContext) {
                List<Class> domainClasses = []
                for (GrailsClass domainClass : grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE)) {
                    domainClasses.add(domainClass.clazz)
                }
                HibernateMappingContextPreinitializer.start((ConfigurableApplicationContext) applicationContext, config, domainClasses)
            }
        } as BeanRegistrar
    }

    @Override
    void onChange(Map<String, Object> event) {
        // TODO: rewrite onChange handling
    }

}

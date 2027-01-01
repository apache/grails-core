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

package grails.plugins.mongodb

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment
import org.springframework.transaction.PlatformTransactionManager

import grails.config.Config
import grails.mongodb.bootstrap.MongoDbDataStoreSpringInitializer
import grails.plugins.GrailsPlugin
import grails.plugins.Plugin
import grails.util.Metadata
import org.grails.datastore.gorm.plugin.support.ConfigSupport
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoSettings
import org.grails.plugins.mongodb.MongoDatastoreAutoConfiguration

class MongodbGrailsPlugin extends Plugin {

    def license = 'Apache 2.0 License'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org/']
    def issueManagement = [system: 'Github', url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']
    def grailsVersion = '7.0.0-SNAPSHOT > *'
    def observe = ['services', 'domainClass']
    def loadAfter = ['domainClass', 'hibernate', 'services']
    def title = 'GORM MongoDB'
    def description = 'A plugin that integrates the MongoDB document datastore into the Grails framework, providing a GORM API onto it'
    def documentation = 'https://grails.apache.org/docs/latest/grails-data/mongodb/manual/'

    /**
     * Prepares the configuration, so that it converts a {@code String} to a {@code Class}, and names the database
     * after the application when the configuration names none. The beans of GORM for MongoDB are registered by the
     * auto-configuration this plugin enables, {@link MongoDatastoreAutoConfiguration}, which Spring Boot reads after
     * the application's own configuration classes and after the auto-configuration of GORM for Hibernate, each only
     * when the context has no bean of its name.
     */
    @Override
    @CompileStatic
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            ConfigSupport.prepareConfig(config, applicationContext)
            String applicationName = Metadata.getCurrent().getApplicationName()
            if (!applicationName.contains('@')) {
                applyDatabaseNameFallback(config, applicationName)
            }
        } as BeanRegistrar
    }

    /**
     * Names the database after the application, as {@code MongoDbDataStoreSpringInitializer} does with the database
     * name it is given, unless the configuration names one, or the name is blank or the default one.
     *
     * @param config the configuration of the application
     * @param databaseName the name of the database, usually the name of the application
     * @since 10.0
     */
    @CompileStatic
    protected static void applyDatabaseNameFallback(Config config, String databaseName) {
        if (!databaseName?.trim() || databaseName == MongoDbDataStoreSpringInitializer.DEFAULT_DATABASE_NAME ||
                config.containsProperty(MongoSettings.SETTING_DATABASE_NAME)) {
            return
        }
        config.put(MongoSettings.SETTING_DATABASE_NAME, databaseName)
    }

    @CompileStatic
    protected boolean hasHibernatePlugin() {
        manager.allPlugins.any() { GrailsPlugin plugin -> plugin.name ==~ /hibernate\d*/ }
    }

    @Override
    @CompileStatic
    void onChange(Map<String, Object> event) {

        def ctx = applicationContext
        event.application = grailsApplication
        event.ctx = applicationContext

        def mongoDatastore = ctx.getBean(MongoDatastore)
        def mongoTransactionManager = ctx.getBean('mongoTransactionManager', PlatformTransactionManager)
    }
}

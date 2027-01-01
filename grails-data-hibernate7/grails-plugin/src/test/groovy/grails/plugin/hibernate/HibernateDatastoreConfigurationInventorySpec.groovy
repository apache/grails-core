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

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration
import org.grails.plugin.hibernate.HibernateDatastoreSetup

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Judges {@link HibernateDatastoreConfiguration} against the inventory of the beans the Hibernate 7 plugin
 * registers: an application that imports the configuration, and does not load the plugin, has the same beans, of the
 * same types, as primary and destroyed the same way, and each the same object of the datastore's, as the plugin
 * registers, but for the differences {@link #expected} names.
 */
class HibernateDatastoreConfigurationInventorySpec extends Specification {

    static final String CONFIGURATION = HibernateDatastoreConfiguration.name

    ConfigurableApplicationContext context
    ConfigurableApplicationContext withoutConfiguration

    void cleanup() {
        HibernatePluginContexts.close(context)
        HibernatePluginContexts.close(withoutConfiguration)
    }

    /**
     * The inventory of the plugin with the differences of the configuration: the post-processor that registered the
     * computed names is the registrar the configuration imports, which is not a bean; the setup the datastore is built
     * from is a bean; {@code grailsDomainClassMappingContext} is lazy, as the domain class plugin declares its own; and
     * the configuration classes are beans.
     */
    static Map<String, Map<String, Object>> expected(boolean withBooks, boolean openSessionInView) {
        Map<String, Map<String, Object>> beans = HibernateBeanInventory.expected(withBooks, openSessionInView)
        beans.remove('hibernateDatastoreConnectionSourcesRegistrar')
        beans[HibernateDatastoreSetup.BEAN_NAME] = HibernateBeanInventory.bean(HibernateDatastoreSetup)
        beans.grailsDomainClassMappingContext = beans.grailsDomainClassMappingContext + [lazy: true]
        beans
    }

    static Set<String> configurationClassNames(boolean openSessionInView) {
        Set<String> names = [ImportsHibernateDatastoreConfiguration.name, CONFIGURATION,
                             "${CONFIGURATION}\$GrailsConfiguration".toString()] as Set<String>
        if (openSessionInView) {
            names << "${CONFIGURATION}\$OpenSessionInViewConfiguration".toString()
        }
        names
    }

    @Unroll
    void 'books data source #withBooks, web #web, hibernate.osiv.enabled #osiv, grailsControllerHelper #controllerHelper: the configuration registers the inventory'() {
        given:
        Map<String, Object> properties = HibernatePluginContexts.dataSourceSettings(
                "configurationInventory${withBooks}${web}${osiv}${controllerHelper}", withBooks)
        if (osiv != null) {
            properties.put('hibernate.osiv.enabled', osiv)
        }
        List<Class> plugins = controllerHelper ? [InventoryControllerHelperGrailsPlugin] : []
        def expected = expected(withBooks, openSessionInView)

        when:
        withoutConfiguration = HibernatePluginContexts.start(plugins, ConfigurationInventoryApplication, properties, false, web)
        context = HibernatePluginContexts.start(plugins, ConfigurationInventoryApplication,
                properties + [(ImportsHibernateDatastoreConfiguration.PROPERTY): 'true'], false, web)
        Set<String> added = HibernateBeanInventory.addedNames(context, withoutConfiguration)

        then: 'the configuration registers exactly these names, and its configuration classes'
        added - configurationClassNames(openSessionInView) == expected.keySet()
        added.findAll { it.contains('.') } as Set == configurationClassNames(openSessionInView)

        and: 'each is the object the datastore uses'
        HibernateBeanInventory.identities(context, withBooks, openSessionInView).findAll { !it.value }.keySet() == [] as Set

        and: 'each resolves to its type, is primary and lazy, and is destroyed as the table says'
        HibernateBeanInventory.describe(context, expected.keySet()) == expected

        where:
        withBooks | web   | osiv  | controllerHelper || openSessionInView
        false     | false | null  | false            || false
        true      | false | null  | false            || false
        false     | true  | null  | false            || true
        true      | true  | null  | false            || true
        false     | true  | false | false            || false
        false     | false | null  | true             || true
        false     | false | false | true             || false
    }
}

@Import(ImportsHibernateDatastoreConfiguration)
class ConfigurationInventoryApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [ConfigurationInventoryBook]
    }
}

/** Imports the configuration when the property is set, so the context without it differs from the one with it by that alone. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(ImportsHibernateDatastoreConfiguration.PROPERTY)
@Import(HibernateDatastoreConfiguration)
class ImportsHibernateDatastoreConfiguration {

    static final String PROPERTY = 'inventory.hibernateDatastoreConfiguration'
}

@Entity
class ConfigurationInventoryBook {

    String title
}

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

import org.springframework.context.ConfigurableApplicationContext

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.plugins.Plugin

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins every bean the Hibernate 5 plugin registers, for a single data source and with an additional one, in a web
 * application and not, with the open-session-in-view interceptor on and off: the names, the type each resolves to,
 * whether it is primary and lazy, and which object it is, and the configuration classes its auto-configuration adds.
 * {@link HibernateBeanInventory} holds the table.
 */
class HibernateBeanInventorySpec extends Specification {

    ConfigurableApplicationContext context
    ConfigurableApplicationContext withoutHibernate

    void cleanup() {
        HibernatePluginContexts.close(context)
        HibernatePluginContexts.close(withoutHibernate)
    }

    @Unroll
    void 'books data source #withBooks, web #web, hibernate.osiv.enabled #osiv, grailsControllerHelper #controllerHelper: the plugin registers the inventory'() {
        given:
        Map<String, Object> properties = HibernatePluginContexts.dataSourceSettings(
                "inventory${withBooks}${web}${osiv}${controllerHelper}", withBooks)
        if (osiv != null) {
            properties.put('hibernate.osiv.enabled', osiv)
        }
        List<Class> plugins = controllerHelper ? [InventoryControllerHelperGrailsPlugin] : []
        def expected = HibernateBeanInventory.expected(withBooks, openSessionInView)

        when:
        withoutHibernate = HibernatePluginContexts.start(plugins, InventoryApplication, properties, false, web)
        context = HibernatePluginContexts.start(plugins + [HibernateGrailsPlugin], InventoryApplication, properties, false, web)

        Set<String> added = HibernateBeanInventory.addedNames(context, withoutHibernate)
        Set<String> configurationClasses = HibernateBeanInventory.configurationClassNames(openSessionInView)

        then: 'the plugin registers exactly these names, and its configuration classes'
        added - configurationClasses == expected.keySet()
        added.findAll { it.contains('.') } as Set == configurationClasses

        and: 'each resolves to its type, is primary and lazy, and is destroyed as the table says'
        HibernateBeanInventory.describe(context, expected.keySet()) == expected

        and: 'each is the object the datastore uses'
        HibernateBeanInventory.identities(context, withBooks, openSessionInView).findAll { !it.value }.keySet() == [] as Set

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

class InventoryApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [InventoryBook]
    }
}

/** Registers the bean definition that the Hibernate plugin takes for a sign of a web application. */
class InventoryControllerHelperGrailsPlugin extends Plugin {

    def version = '1.0'

    @Override
    Closure doWithSpring() {
        { ->
            grailsControllerHelper(Object)
        }
    }
}

@Entity
class InventoryBook {

    String title
}

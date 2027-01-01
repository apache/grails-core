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
package org.grails.datastore.mapping.core.connections

import spock.lang.Specification

import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.PropertyResolver
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource

import org.grails.datastore.mapping.core.DatastoreUtils

/**
 * The connections a configuration declares below the key of its factory are created beside the default one, whether
 * the configuration holds them as a map, as a Grails configuration and a configuration built from a map do, or holds
 * each of their properties under its full name, as the environment of a Spring Boot application does.
 *
 * <p>In a Spring environment every property source that lists its properties can declare a connection, the JVM's
 * system properties among them; an environment variable cannot, because its name is not the name of the property. A
 * configuration built from a map declares the connections of its map only, as before.</p>
 */
class ConnectionSourcesInitializerSpec extends Specification {

    static final String KEY = 'test.connections'

    void 'the connections of #description are created beside the default one'() {
        when:
        ConnectionSources<Object, ConnectionSourceSettings> connectionSources =
                ConnectionSourcesInitializer.create(new NamingConnectionSourceFactory(), configuration)

        then:
        connectionSources.allConnectionSources*.name.toSet() == ([ConnectionSource.DEFAULT] + names).toSet()
        names.every { String name -> connectionSources.getConnectionSource(name)?.name == name }

        where:
        description                                                          | configuration                                                                                 || names
        'a Spring environment that holds each property under its full name' | environment(["${KEY}.one.url": 'a', "${KEY}.two.url": 'b', "${KEY}.two.options.size": '2'])  || ['one', 'two']
        'a Spring environment whose property sources name different ones'   | environment(["${KEY}.one.url": 'a'], ["${KEY}.two.url": 'b'])                                 || ['one', 'two']
        'a Spring environment that holds them as a map'                     | environment([(KEY): [one: [url: 'a'], two: [url: 'b']]])                                      || ['one', 'two']
        'a Spring environment whose system properties name one'             | systemProperties(new StandardEnvironment(), ["${KEY}.one.url": 'a'])                           || ['one']
        'a Spring environment whose variables alone name one'               | environmentVariables(['TEST_CONNECTIONS_ONE_URL': 'a'])                                       || []
        'a Spring environment that declares none'                           | environment(['test.other.url': 'a'])                                                          || []
        'a Spring environment with a property named like the key'           | environment(["${KEY}Other.one.url": 'a'])                                                     || []
        'a Spring environment that names the default data source'           | environment(["${KEY}.dataSource.url": 'a', "${KEY}.one.url": 'b'])                            || ['one']
        'a configuration map that holds them as a map'                      | DatastoreUtils.createPropertyResolver([(KEY): [one: [url: 'a'], two: [url: 'b']]])            || ['one', 'two']
        'a configuration map that holds each property under its full name'  | DatastoreUtils.createPropertyResolver([("${KEY}.one.url".toString()): 'a'])                   || ['one']
        'a configuration map that declares none'                            | DatastoreUtils.createPropertyResolver(['test.other.url': 'a'])                                || []
        'a configuration map that declares none, with system properties that name one' | systemProperties(DatastoreUtils.createPropertyResolver(['test.other.url': 'a']), ["${KEY}.one.url": 'a']) || []
    }

    private static PropertyResolver environment(Map<?, ?>... sources) {
        StandardEnvironment environment = new StandardEnvironment()
        sources.eachWithIndex { Map<?, ?> source, int i ->
            environment.propertySources.addLast(new MapPropertySource("source${i}", stringKeys(source)))
        }
        environment
    }

    /**
     * @return the configuration, with the given properties in place of the JVM's system properties
     */
    private static PropertyResolver systemProperties(PropertyResolver configuration, Map<?, ?> properties) {
        ((ConfigurableEnvironment) configuration).propertySources.replace(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
                new MapPropertySource(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, stringKeys(properties)))
        configuration
    }

    /**
     * @return a Spring environment with the given variables in place of the environment variables of the process
     */
    private static PropertyResolver environmentVariables(Map<String, Object> variables) {
        StandardEnvironment environment = new StandardEnvironment()
        environment.propertySources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables))
        environment
    }

    private static Map<String, Object> stringKeys(Map<?, ?> source) {
        source.collectEntries { key, value -> [(key.toString()): value] } as Map<String, Object>
    }

    private static class NamingConnectionSourceFactory extends AbstractConnectionSourceFactory<Object, ConnectionSourceSettings> {

        @Override
        ConnectionSource<Object, ConnectionSourceSettings> create(String name, ConnectionSourceSettings settings) {
            new DefaultConnectionSource<Object, ConnectionSourceSettings>(name, new Object(), settings)
        }

        @Override
        Serializable getConnectionSourcesConfigurationKey() {
            KEY
        }

        @Override
        protected <F extends ConnectionSourceSettings> ConnectionSourceSettings buildSettings(
                String name, PropertyResolver configuration, F fallbackSettings, boolean isDefaultDataSource) {
            fallbackSettings
        }
    }
}

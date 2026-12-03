/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.grails.testing.mongo

import java.util.regex.Pattern

import groovy.transform.CompileStatic

import org.springframework.boot.EnvironmentPostProcessor
import org.springframework.boot.SpringApplication
import org.springframework.core.Ordered
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.PropertySourcesPropertyResolver

/**
 * Points the {@code grails.mongodb.url} of the application's configuration at the MongoDB server that
 * {@link StartMongoGrailsIntegrationExtension} provides for the integration tests, and keeps the database of that URL.
 * The hosts, credentials and options of the configured URL are not used, and a placeholder in them need not be set.
 *
 * <p>An application configured without {@code grails.mongodb.url} is given the server through the
 * {@code grails.mongodb.host} and {@code grails.mongodb.port} system properties that the extension sets, and keeps
 * its database too. Outside an integration test run, when the extension provides no server, the configuration is
 * left as it is.</p>
 *
 * @since 9.0.0
 */
@CompileStatic
class MongoIntegrationTestEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    public static final String PROPERTY_SOURCE_NAME = 'grailsMongoIntegrationTest'
    public static final String URL_PROPERTY = 'grails.mongodb.url'

    // the scheme, the credentials and the hosts, then the path that names the database, up to the options
    private static final Pattern CONNECTION_STRING = ~'^mongodb(?:\\+srv)?://(?:[^@/]*@)?[^/?]*(/[^?]*)?'

    @Override
    void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        val server = StartMongoGrailsIntegrationExtension.connectionString
        // Read with the placeholders that are not set left in it: only the database of the URL is kept, so a
        // placeholder in its hosts, credentials or options, such as one set only where the application is deployed,
        // must not stop the tests. One in the database is still resolved when the application reads the URL.
        val resolver = new PropertySourcesPropertyResolver(environment.propertySources).tap {
            ignoreUnresolvableNestedPlaceholders = true
        }
        val configured = resolver.getProperty(URL_PROPERTY)
        if (!server || !configured) {
            return
        }
        val matcher = CONNECTION_STRING.matcher(configured)
        if (!matcher.find()) {
            return
        }
        val databasePath = matcher.group(1) ?: ''
        environment.propertySources.addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME,
                [(URL_PROPERTY): server + databasePath] as Map<String, Object>))
    }

    /**
     * Runs after the application's configuration has been loaded.
     */
    @Override
    int getOrder() {
        Ordered.LOWEST_PRECEDENCE
    }
}

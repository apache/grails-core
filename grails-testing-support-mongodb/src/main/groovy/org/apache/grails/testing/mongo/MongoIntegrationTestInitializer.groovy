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

import java.util.regex.Matcher
import java.util.regex.Pattern

import groovy.transform.CompileStatic

import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.Ordered
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySourcesPropertyResolver

import grails.util.Environment

/**
 * Points the {@code grails.mongodb.url} of the application's configuration at the MongoDB server that
 * {@link StartMongoGrailsIntegrationExtension} provides for the integration tests, and keeps the database of that URL.
 * The configuration includes the files that {@code grails.config.locations} names. The hosts, credentials and options
 * of the configured URL are not used, and a placeholder in them need not be set. As in the configuration of Grails, a
 * key that no source sets, not even to an empty value, is read as it is set for the environment the tests run in, such
 * as {@code environments.test.grails.mongodb.url} in {@code application.properties}. That holds for the URL and for
 * each placeholder in it, so a value set for the environment wins over the default of a placeholder.
 *
 * <p>When the integration tests use the MongoDB listening on {@code localhost:27017}, as the
 * {@code mongodbUseRunningServer} system property asks, a configured URL that names that server among its hosts, such
 * as one with the credentials the server needs, is left as it is; {@code localhost}, also as {@code localhost.},
 * {@code 127.0.0.1} in any of the forms Java reads, such as {@code 127.1}, and the IPv6 loopback address in any of its
 * spellings, such as {@code [::1]} or {@code [0:0:0:0:0:0:0:1]}, name the same server.
 * An application configured without {@code grails.mongodb.url} is then given the server through the
 * {@code grails.mongodb.host} and {@code grails.mongodb.port} system properties that the extension sets, and keeps its
 * database and credentials.</p>
 *
 * <p>A container that the extension starts has no users, so no credentials of the configuration reach it. An
 * application configured without {@code grails.mongodb.url}, or with one that is not a MongoDB connection string and
 * that GORM therefore does not read either, such as a placeholder that is not set, is given the container as a URL
 * without a database, which GORM reads in place of the host, the port, the username and the password of the
 * configuration, choosing the database as it does without a URL.</p>
 *
 * <p>Outside an integration test run, when the extension provides no server, the configuration is left as it is.</p>
 *
 * @since 9.0.0
 */
@CompileStatic
class MongoIntegrationTestInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext>, Ordered {

    public static final String PROPERTY_SOURCE_NAME = 'grailsMongoIntegrationTest'
    public static final String URL_PROPERTY = 'grails.mongodb.url'

    // the scheme and the credentials, then the hosts, then the path that names the database, up to the options
    private static final Pattern CONNECTION_STRING = ~'^mongodb(?:\\+srv)?://(?:[^@/]*@)?([^/?]*)(/[^?]*)?'

    // a host, a bracketed IPv6 address among them, and its port without the zeros it starts with, as the driver reads
    // the port as a number
    private static final Pattern HOST = ~'^(\\[[^\\]]*\\]|[^:]*)(?::0*(\\d+))?$'

    // a host that can be an IPv4 address that Java reads, such as 127.1 or 2130706433 for 127.0.0.1: one to four parts
    // of decimal digits, in at most 15 characters, as Java reads no longer host as an address
    private static final Pattern IPV4 = ~'^(?=.{1,15}$)\\d+(?:\\.\\d+){0,3}$'

    // the names of the loopback address, localhost also as the fully qualified name with its trailing dot, and the IPv6
    // one as Java writes it
    private static final Set<String> LOOPBACK = ['localhost', 'localhost.', '127.0.0.1', '[0:0:0:0:0:0:0:1]'] as Set<String>

    private static final String DEFAULT_PORT = '27017'

    private static final String PLACEHOLDER_PREFIX = '${'

    private static final char PLACEHOLDER_SUFFIX = '}' as char

    private static final char BLANK = '_' as char

    private static final String ENVIRONMENT_PROPERTY_SOURCE_NAME = 'grailsEnvironment'

    @Override
    void initialize(ConfigurableApplicationContext applicationContext) {
        val server = StartMongoGrailsIntegrationExtension.connectionString
        if (!server) {
            return
        }
        val environment = applicationContext.environment
        val containerStarted = StartMongoGrailsIntegrationExtension.dbContainer != null
        // Last, as in the configuration of Grails, the properties set for the environment: a key that no source sets,
        // not even to an empty value, such as the URL or a placeholder in it, is read as it is set for the environment,
        // before the default of a placeholder
        val sources = new MutablePropertySources(environment.propertySources)
        sources.addLast(new MapPropertySource(ENVIRONMENT_PROPERTY_SOURCE_NAME, environmentProperties(environment)))
        // Read with the placeholders that are not set left in it: only the database of the URL is kept, so a
        // placeholder in its hosts, credentials or options, such as one set only where the application is deployed,
        // must not stop the tests. One in the database is still resolved when the application reads the URL.
        val resolver = new PropertySourcesPropertyResolver(sources).tap {
            ignoreUnresolvableNestedPlaceholders = true
        }
        val url = resolver.getProperty(URL_PROPERTY, '')
        val matcher = CONNECTION_STRING.matcher(withPlaceholdersBlanked(url))
        if (!matcher.find()) {
            // GORM ignores a URL that is not a connection string, such as a placeholder that is not set, and without a
            // URL it sends the username and password of the configuration with the host and port
            if (containerStarted) {
                useUrl(environment, server)
            }
            return
        }
        if (!containerStarted && namesServer(part(url, matcher, 1), server)) {
            return
        }
        useUrl(environment, server + part(url, matcher, 2))
    }

    /**
     * The properties set for the environment the tests run in, such as {@code environments.test.grails.mongodb.url} in
     * {@code application.properties}, under their keys without the prefix, as Grails reads them: the keys that a
     * property source lists, other than the default configuration of a plugin, each with the value of the first
     * property source that has it, which can be one that does not list it, such as the environment variable
     * {@code ENVIRONMENTS_TEST_GRAILS_MONGODB_URL}. Grails reads these keys only when it builds its configuration, after
     * this initializer has run, unlike an {@code environments} block of {@code application.yml} or
     * {@code application.groovy}, which is read without the prefix when the file is loaded.
     */
    private static Map<String, Object> environmentProperties(ConfigurableEnvironment environment) {
        val prefix = "environments.${Environment.current.name}." as String
        val properties = [:] as Map<String, Object>
        for (source in environment.propertySources) {
            if (source instanceof EnumerablePropertySource && !source.name.contains('plugin')) {
                for (name in source.propertyNames) {
                    if (name.startsWith(prefix)) {
                        properties.computeIfAbsent(name.substring(prefix.length())) {
                            environment.propertySources.findResult { it.getProperty(name) }
                        }
                    }
                }
            }
        }
        properties
    }

    /**
     * The URL with each placeholder in it, such as {@code ${mongodb/host}}, blanked out, so that a slash, an at sign
     * or a question mark in a placeholder that is not set ends no part of the URL. The URL keeps its length, so the
     * parts found in it are taken from the URL itself, with their placeholders.
     */
    private static String withPlaceholdersBlanked(String url) {
        val blanked = new StringBuilder(url)
        var depth = 0
        for (var i = 0; i < url.length(); i++) {
            if (url.startsWith(PLACEHOLDER_PREFIX, i)) {
                depth++
            }
            if (depth > 0) {
                if (url.charAt(i) == PLACEHOLDER_SUFFIX) {
                    depth--
                }
                blanked.setCharAt(i, BLANK)
            }
        }
        blanked.toString()
    }

    /**
     * A part of the URL that a group of the matcher found in it with its placeholders blanked, or an empty string
     * when the URL has no such part.
     */
    private static String part(String url, Matcher matcher, int group) {
        matcher.start(group) < 0 ? '' : url.substring(matcher.start(group), matcher.end(group))
    }

    private static void useUrl(ConfigurableEnvironment environment, String url) {
        environment.propertySources.addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME,
                [(URL_PROPERTY): url] as Map<String, Object>))
    }

    /**
     * Whether the hosts of a URL, such as {@code db1.example.com:27018,db2.example.com}, include the server, given as
     * a connection string such as {@code mongodb://localhost:27017}.
     */
    private static boolean namesServer(String hosts, String server) {
        val serverMatcher = CONNECTION_STRING.matcher(server)
        if (!serverMatcher.find()) {
            return false
        }
        val serverAddress = address(serverMatcher.group(1))
        return hosts.split(',').any { String host -> address(host) == serverAddress }
    }

    /**
     * A host with its port, MongoDB's default port when it has none, and with {@code localhost} for each name of the
     * loopback address.
     */
    private static String address(String host) {
        val name = host.trim().toLowerCase(Locale.ROOT)
        val matcher = HOST.matcher(name)
        if (!matcher.matches()) {
            return name
        }
        val hostName = ipAddress(matcher.group(1))
        return (LOOPBACK.contains(hostName) ? 'localhost' : hostName) + ':' + (matcher.group(2) ?: DEFAULT_PORT)
    }

    /**
     * A host in brackets, an IPv6 address, as Java writes it, such as {@code [0:0:0:0:0:0:0:1]} for {@code [::1]} and
     * for {@code [0000::0001]}, or, for an IPv4-mapped address such as {@code [::ffff:127.0.0.1]}, the IPv4 address
     * that Java, and so the driver, connects to. An IPv4 address in another form that Java reads, such as
     * {@code 127.1}, {@code 127.0.1} or {@code 2130706433}, is written as Java writes it too, here {@code 127.0.0.1}.
     * Java reads both without a lookup, an address in brackets that it cannot read is left as it is, and so is any
     * other host.
     */
    private static String ipAddress(String host) {
        if (!host.startsWith('[') && !isIpv4Address(host)) {
            return host
        }
        try {
            val address = InetAddress.getByName(host)
            return address instanceof Inet6Address ? '[' + address.hostAddress + ']' : address.hostAddress
        }
        catch (UnknownHostException ignored) {
            return host
        }
    }

    /**
     * Whether Java reads a host as an IPv4 address, which it then does without a lookup: one to four parts of decimal
     * digits, each part but the last a byte, and the last the bytes the others leave, so that {@code 127.1} is
     * {@code 127.0.0.1}. Java looks up a host of digits that it does not read as an address, as any other host name.
     */
    private static boolean isIpv4Address(String host) {
        if (!IPV4.matcher(host).matches()) {
            return false
        }
        val parts = host.split('\\.')*.toLong()
        return parts.init().every { it <= 0xff } && parts.last() < 1L << 8 * (5 - parts.size())
    }

    /**
     * Runs once the run listeners have prepared the environment, so after Grails has loaded the files that
     * {@code grails.config.locations} names, which it does after the environment post-processors have run, and before
     * the other initializers, such as one that starts an embedded MongoDB for the URL. Grails builds its configuration
     * from the environment later, when the context is refreshed.
     */
    @Override
    int getOrder() {
        Ordered.HIGHEST_PRECEDENCE
    }
}

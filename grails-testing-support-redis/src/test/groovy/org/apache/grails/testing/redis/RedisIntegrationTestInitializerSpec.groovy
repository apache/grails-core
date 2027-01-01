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
package org.apache.grails.testing.redis

import org.testcontainers.DockerClientFactory
import spock.lang.Requires
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.MapPropertySource

import org.grails.config.PropertySourcesConfig

@RestoreSystemProperties
class RedisIntegrationTestInitializerSpec extends Specification {

    private static final Map<String, Object> CONFIGURATION = [
            'grails.redis.host': 'redis.example.com',
            'grails.redis.port': 6390,
            'grails.redis.password': 'secret',
            'grails.redis.useSSL': true,
            'grails.redis.sentinels[0]': 'sentinel1.example.com:26379',
            'grails.redis.sentinels[1]': 'sentinel2.example.com:26379',
            'grails.redis.masterName': 'mymaster',
            'grails.redis.database': 5,
            'grails.redis.poolConfig.maxTotal': 10,
            'grails.redis.connections.cache.host': 'cache.example.com'
    ]

    StartRedisGrailsIntegrationExtension extension = new StartRedisGrailsIntegrationExtension()
    GenericApplicationContext applicationContext = new GenericApplicationContext()

    void setup() {
        System.setProperty('is.grails.integration.test', 'true')
        applicationContext.environment.propertySources.addFirst(new MapPropertySource('application', CONFIGURATION))
    }

    void cleanup() {
        extension.stop()
    }

    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
    void 'the default connection is pointed at the container and keeps the settings that do not name a server'() {
        given:
        extension.start()

        when:
        new RedisIntegrationTestInitializer().initialize(applicationContext)

        then: 'the container is used, without the credentials, TLS and sentinels of the configured server'
        final container = StartRedisGrailsIntegrationExtension.redisContainer
        with(redisConfig()) {
            host == container.redisHost
            port == container.redisPort
            !password
            !useSSL
            !sentinels
        }

        and: 'the other settings and the named connections are kept'
        with(redisConfig()) {
            database == 5
            poolConfig.maxTotal == 10
            connections.cache.host == 'cache.example.com'
        }
    }

    void 'the configuration is left as it is without a container'() {
        given:
        System.setProperty('redisUseRunningServer', 'true')
        extension.start()

        when:
        new RedisIntegrationTestInitializer().initialize(applicationContext)

        then:
        with(redisConfig()) {
            host == 'redis.example.com'
            port == 6390
            password == 'secret'
            useSSL
            sentinels == ['sentinel1.example.com:26379', 'sentinel2.example.com:26379']
        }
    }

    /**
     * The configuration as the Redis plugin reads it
     */
    private Map redisConfig() {
        new PropertySourcesConfig(applicationContext.environment.propertySources).get('grails.redis') as Map
    }
}

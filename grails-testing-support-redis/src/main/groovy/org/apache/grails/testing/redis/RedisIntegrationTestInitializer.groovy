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

import groovy.transform.CompileStatic

import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.Ordered
import org.springframework.core.env.MapPropertySource

/**
 * Points the default connection of the Redis plugin, {@code grails.redis}, at the container that
 * {@link StartRedisGrailsIntegrationExtension} starts for the integration tests. The container has no password, TLS or
 * sentinels, so those of the application's configuration are not used. The other settings, such as the database, the
 * timeout and the pool configuration, are kept, and so are the named connections under
 * {@code grails.redis.connections}.
 *
 * <p>When no container is running, the configuration is left as it is.</p>
 *
 * @since 9.0.0
 */
@CompileStatic
class RedisIntegrationTestInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext>, Ordered {

    static final String PROPERTY_SOURCE_NAME = 'grailsRedisIntegrationTest'

    @Override
    void initialize(ConfigurableApplicationContext applicationContext) {
        val container = StartRedisGrailsIntegrationExtension.redisContainer
        if (!container) {
            return
        }
        applicationContext.environment.propertySources.addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, [
                'grails.redis.host': container.redisHost,
                'grails.redis.port': container.redisPort,
                // the plugin reads an empty value as one that is not set
                'grails.redis.password': '',
                'grails.redis.sentinels': '',
                'grails.redis.useSSL': false
        ] as Map<String, Object>))
    }

    /**
     * Runs after Grails has loaded the files that {@code grails.config.locations} names, and before the context is
     * refreshed, which is when Grails builds its configuration from the environment.
     */
    @Override
    int getOrder() {
        Ordered.HIGHEST_PRECEDENCE
    }
}

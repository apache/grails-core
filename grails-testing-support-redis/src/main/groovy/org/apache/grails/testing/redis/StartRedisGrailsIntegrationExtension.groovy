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

import com.redis.testcontainers.RedisContainer
import org.slf4j.LoggerFactory
import org.spockframework.runtime.extension.IGlobalExtension
import org.spockframework.runtime.model.SpecInfo
import org.testcontainers.containers.output.Slf4jLogConsumer
import org.testcontainers.utility.DockerImageName

/**
 * Starts one Redis container for an integration test run and stops it when the run ends. The application is given the
 * container by {@link RedisIntegrationTestInitializer}, in place of the Redis server that its configuration names.
 *
 * <p>A container is started even when a Redis server listens on {@code localhost:6379}, as that server can hold data
 * the tests must not change. When the {@code redisUseRunningServer} system property is {@code true}, no container is
 * started, and the application uses the Redis server of its configuration.</p>
 *
 * <p>If the container cannot be started, for example because Docker is not available, the specifications annotated
 * with {@code @Integration}, and those that extend one, fail with the reason, and the other specifications still
 * run.</p>
 *
 * @since 9.0.0
 */
class StartRedisGrailsIntegrationExtension implements IGlobalExtension {

    /**
     * The version of the Redis image that is used when {@link #REDIS_VERSION_PROPERTY} is not set.
     */
    static final String DEFAULT_REDIS_VERSION = '7.4'

    /**
     * The system property that sets the version of the Redis image.
     */
    static final String REDIS_VERSION_PROPERTY = 'redisContainerVersion'

    /**
     * The system property that, set to {@code true}, has the integration tests use the Redis server of the
     * application's configuration instead of a container.
     */
    static final String USE_RUNNING_SERVER_PROPERTY = 'redisUseRunningServer'

    private static RedisContainer redisContainer

    // why the container could not be started, for the integration specifications
    private Exception containerFailure

    /**
     * The container that the integration tests use, or {@code null} when none is running.
     */
    static RedisContainer getRedisContainer() {
        redisContainer
    }

    @Override
    void start() {
        // the Grails Gradle plugin sets this system property for the integration tests
        if (!Boolean.getBoolean('is.grails.integration.test')) {
            return
        }
        if (Boolean.getBoolean(USE_RUNNING_SERVER_PROPERTY)) {
            System.out.println("Using the Redis server of the application's configuration, as the ${USE_RUNNING_SERVER_PROPERTY} system property is true")
            return
        }

        try {
            val image = DockerImageName.parse("redis:${System.getProperty(REDIS_VERSION_PROPERTY, DEFAULT_REDIS_VERSION)}")
            System.out.println("Starting a Redis container from the image ${image}")
            val container = new RedisContainer(image)
            container.start()
            container.followOutput(new Slf4jLogConsumer(LoggerFactory.getLogger('testcontainers')))
            redisContainer = container
        }
        catch (Exception e) {
            // thrown here, it would fail the discovery of every specification, also of those that need no Redis
            containerFailure = e
            System.err.println("The Redis container could not be started, so the @Integration specifications fail: ${e.message}")
        }
    }

    /**
     * Fails a specification annotated with {@code @Integration}, or one that extends such a specification, when the
     * Redis container could not be started. Spock reports the exception as the failure of that specification only.
     */
    @Override
    void visitSpec(SpecInfo spec) {
        // @Integration is not inherited, so a subclass of an annotated specification does not carry it itself
        if (containerFailure && spec.specsTopToBottom.any { isIntegrationSpec(it) }) {
            throw new IllegalStateException("The Redis container for the integration tests could not be started. Make Docker available, or set the ${USE_RUNNING_SERVER_PROPERTY} system property to true to use the Redis server of the application's configuration.", containerFailure)
        }
    }

    @Override
    void stop() {
        redisContainer?.stop()
        redisContainer = null
    }

    private static boolean isIntegrationSpec(SpecInfo spec) {
        // by name, as this module does not depend on the one that holds the annotation
        spec.annotations.any { it.annotationType().name == 'grails.testing.mixin.integration.Integration' }
    }
}

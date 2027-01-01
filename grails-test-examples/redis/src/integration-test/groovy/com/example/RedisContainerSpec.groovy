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
package com.example

import org.springframework.beans.factory.annotation.Autowired
import redis.clients.jedis.Jedis
import spock.lang.Requires
import spock.lang.Specification

import grails.plugins.redis.RedisService
import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.redis.StartRedisGrailsIntegrationExtension

@Integration
@Requires({ !Boolean.getBoolean('redisUseRunningServer') })
class RedisContainerSpec extends Specification {

    @Autowired
    RedisService redisService

    void 'the application uses the container, with the database of its own configuration'() {
        given: 'a direct connection to the container that the extension started'
        final container = StartRedisGrailsIntegrationExtension.redisContainer
        var jedis = new Jedis(container.redisHost, container.redisPort)

        when: 'the application writes to Redis'
        redisService.set('written-by', 'the application')

        then: 'the value is in the database that application.yml sets for the test environment'
        jedis.select(5)
        jedis.get('written-by') == 'the application'

        cleanup:
        redisService.del('written-by')
        jedis?.close()
    }
}

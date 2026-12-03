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

import org.springframework.boot.Banner
import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.util.PlaceholderResolutionException
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

@RestoreSystemProperties
class MongoIntegrationTestEnvironmentPostProcessorSpec extends Specification {

    StartMongoGrailsIntegrationExtension extension = new StartMongoGrailsIntegrationExtension()
    ServerSocket listener

    void cleanup() {
        extension.stop()
        listener?.close()
    }

    void 'the configured URL #configured is pointed at the server of the integration tests, with its database'() {
        given: 'an integration test run that uses the MongoDB on localhost:27017'
        startIntegrationTestRun()

        expect:
        runApplication(['grails.mongodb.url': configured]).getProperty('grails.mongodb.url') == expected

        where:
        configured                                                                                       || expected
        'mongodb://db.example.com/app3'                                                                  || 'mongodb://localhost:27017/app3'
        'mongodb://user:secret@db1.example.com:27018,db2.example.com:27019/app3?replicaSet=rs0&w=1'      || 'mongodb://localhost:27017/app3'
        'mongodb+srv://cluster0.example.com/app3?retryWrites=true'                                       || 'mongodb://localhost:27017/app3'
        'mongodb://${grails.mongodb.host:db.example.com}:${grails.mongodb.port:27018}/app3'              || 'mongodb://localhost:27017/app3'
        'mongodb://${PRODUCTION_MONGO_HOST}:27018/app3'                                                  || 'mongodb://localhost:27017/app3'
        'mongodb://${PRODUCTION_MONGO_USER}:${PRODUCTION_MONGO_PASSWORD}@db.example.com/app3'            || 'mongodb://localhost:27017/app3'
        'mongodb://db.example.com/app3?authSource=${PRODUCTION_MONGO_AUTH_SOURCE}'                       || 'mongodb://localhost:27017/app3'
        'mongodb://${PRODUCTION_MONGO_HOST}/${MONGO_DATABASE:app3}'                                      || 'mongodb://localhost:27017/app3'
        'mongodb://db.example.com:27018'                                                                 || 'mongodb://localhost:27017'
        'mongodb://db.example.com:27018/?tls=true'                                                       || 'mongodb://localhost:27017/'
    }

    void 'a placeholder that is not set in the database of the configured URL still stops the application'() {
        given: 'an integration test run that uses the MongoDB on localhost:27017'
        startIntegrationTestRun()

        when: 'GORM reads the URL'
        runApplication(['grails.mongodb.url': 'mongodb://${PRODUCTION_MONGO_HOST}/${PRODUCTION_MONGO_DATABASE}']).getProperty('grails.mongodb.url')

        then: 'the tests use that database, so it has to be set, unlike the host'
        val e = thrown(PlaceholderResolutionException)
        e.message.contains("'PRODUCTION_MONGO_DATABASE'")
        !e.message.contains('PRODUCTION_MONGO_HOST')
    }

    void 'without a configured URL the application is left to GORM, which reads the host and port of the server'() {
        given: 'an integration test run that uses the MongoDB on localhost:27017'
        startIntegrationTestRun()

        when:
        val environment = runApplication(['grails.mongodb.databaseName': 'app3'])

        then:
        environment.getProperty('grails.mongodb.url') == null
        environment.getProperty('grails.mongodb.host') == 'localhost'
        environment.getProperty('grails.mongodb.port') == '27017'
        environment.getProperty('grails.mongodb.databaseName') == 'app3'
    }

    void 'a URL that is not a MongoDB connection string is left as it is'() {
        given: 'an integration test run that uses the MongoDB on localhost:27017'
        startIntegrationTestRun()

        expect:
        runApplication(['grails.mongodb.url': 'localhost:27017/app3']).getProperty('grails.mongodb.url') == 'localhost:27017/app3'
    }

    void 'outside an integration test run the configured URL is left as it is'() {
        given: 'a unit test run'
        System.clearProperty('is.grails.integration.test')
        extension.start()

        expect:
        runApplication(['grails.mongodb.url': 'mongodb://db.example.com/app3']).getProperty('grails.mongodb.url') == 'mongodb://db.example.com/app3'
    }

    /**
     * Starts the extension as Spock does for an integration test run, with something listening on localhost:27017 as
     * a running MongoDB does, so that no container is needed
     */
    private void startIntegrationTestRun() {
        System.setProperty('is.grails.integration.test', 'true')
        try {
            listener = new ServerSocket(AbstractMongoGrailsExtension.DEFAULT_MONGO_PORT)
        }
        catch (BindException ignored) {
            // a MongoDB, or something else, listens there already
        }
        extension.start()
    }

    /**
     * Runs an application with the given configuration, as Spring Boot runs the application of the integration tests
     *
     * @return the environment the application was given
     */
    private static ConfigurableEnvironment runApplication(Map<String, Object> configuration) {
        val application = new SpringApplication(Application)
        application.webApplicationType = WebApplicationType.NONE
        application.bannerMode = Banner.Mode.OFF
        application.defaultProperties = configuration
        val context = application.run()
        context.close()
        context.environment
    }

    static class Application {}
}

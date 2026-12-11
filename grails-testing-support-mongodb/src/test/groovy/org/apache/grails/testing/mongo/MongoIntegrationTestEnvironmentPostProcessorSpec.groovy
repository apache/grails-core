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
import org.testcontainers.DockerClientFactory
import spock.lang.Requires
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

@RestoreSystemProperties
class MongoIntegrationTestEnvironmentPostProcessorSpec extends Specification {

    StartMongoGrailsIntegrationExtension extension = new StartMongoGrailsIntegrationExtension()

    void cleanup() {
        extension.stop()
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
        'mongodb://${mongodb/host}/app3'                                                                 || 'mongodb://localhost:27017/app3'
        'mongodb://${PRODUCTION_MONGO_HOST:${vault/mongodb/host}}/app3'                                  || 'mongodb://localhost:27017/app3'
        'mongodb://db.example.com:27018'                                                                 || 'mongodb://localhost:27017'
        'mongodb://db.example.com:27018/?tls=true'                                                       || 'mongodb://localhost:27017/'
        'mongodb://root:secret@localhost:27018/app3?authSource=admin'                                    || 'mongodb://localhost:27017/app3'
    }

    void 'a URL #configured set only for the environment of the tests, as in application.properties, is pointed at the server of the integration tests'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when: 'the configuration sets the URL for the test environment and for another one'
        val environment = runApplication(['environments.test.grails.mongodb.url': configured,
                                          'environments.development.grails.mongodb.url': 'mongodb://db.example.com/development'])

        then: 'the URL of the test environment is pointed at the server, with its database'
        environment.getProperty('grails.mongodb.url') == expected

        where:
        configured                                                       || expected
        'mongodb://db.example.com/app3'                                  || 'mongodb://localhost:27017/app3'
        'mongodb://${PRODUCTION_MONGO_HOST}/app3?authSource=admin'       || 'mongodb://localhost:27017/app3'
    }

    void 'a URL set only for the environment of the tests that names the MongoDB already running on localhost:27017 is left to Grails'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when:
        val environment = runApplication(['environments.test.grails.mongodb.url': 'mongodb://root:secret@localhost/app3?authSource=admin'])

        then: 'no URL is put in front of it, so Grails reads it as it is'
        environment.getProperty('grails.mongodb.url') == null
    }

    void 'a URL set for every environment is pointed at the server in place of the one set for the environment of the tests, as Grails reads the first'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        expect:
        runApplication(['grails.mongodb.url': 'mongodb://db.example.com/app3',
                        'environments.test.grails.mongodb.url': 'mongodb://db.example.com/other'])
                .getProperty('grails.mongodb.url') == 'mongodb://localhost:27017/app3'
    }

    void 'a configured URL #configured that names the MongoDB already running on localhost:27017 is left as it is'() {
        given: 'an integration test run that uses the MongoDB on localhost:27017'
        startIntegrationTestRun()

        expect: 'with the credentials and options that server needs'
        runApplication(['grails.mongodb.url': configured]).getProperty('grails.mongodb.url') == configured

        where:
        configured << [
                'mongodb://root:secret@localhost:27017/app3?authSource=admin',
                'mongodb://root:secret@LOCALHOST/app3?authSource=admin',
                'mongodb://root:secret@127.0.0.1:27017/app3?authSource=admin',
                'mongodb://root:secret@[::1]/app3?authSource=admin',
                'mongodb://root:secret@localhost:027017/app3?authSource=admin',
                'mongodb://localhost:27017,localhost:27018/app3?replicaSet=rs0',
        ]
    }

    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
    void 'a container started for the integration tests gets no credentials of the configuration'() {
        given: 'an integration test run that starts a container'
        System.setProperty('is.grails.integration.test', 'true')
        extension.start()
        val server = StartMongoGrailsIntegrationExtension.connectionString

        expect: 'a URL that names localhost:27017 with credentials is pointed at the container, without them'
        runApplication(['grails.mongodb.url': 'mongodb://root:secret@localhost:27017/app3?authSource=admin'])
                .getProperty('grails.mongodb.url') == "${server}/app3"

        when: 'the configuration has a username and a password, and no URL'
        val environment = runApplication(['grails.mongodb.username': 'someone', 'grails.mongodb.password': 'secret',
                                          'grails.mongodb.databaseName': 'app3'])

        then: 'the container is given as a URL, which GORM reads in place of the host, the port and the credentials'
        environment.getProperty('grails.mongodb.url') == server

        and: 'the URL names no database, so GORM still uses the configured one'
        environment.getProperty('grails.mongodb.databaseName') == 'app3'

        when: 'the URL is a placeholder that is not set, which GORM ignores, and the configuration has a username and a password'
        val unset = runApplication(['grails.mongodb.url': '${PRODUCTION_MONGO_URL}', 'grails.mongodb.username': 'someone',
                                    'grails.mongodb.password': 'secret'])

        then: 'the container is given as a URL, as without one'
        unset.getProperty('grails.mongodb.url') == server

        when: 'the URL is set only for the environment of the tests, as in application.properties'
        System.setProperty('grails.env', 'test')
        val forTests = runApplication(['environments.test.grails.mongodb.url': 'mongodb://root:secret@localhost:27017/app3?authSource=admin'])

        then: 'the container is given with the database of that URL'
        forTests.getProperty('grails.mongodb.url') == "${server}/app3"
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

    void 'without a configured URL the application is left to GORM, which reads the host and port of the MongoDB already running'() {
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

    void 'a URL that is not a MongoDB connection string is left as it is for the MongoDB already running'() {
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
     * Starts the extension as Spock does for an integration test run that uses the MongoDB on localhost:27017, so that
     * no container is needed. The application is only configured and never connects, so nothing needs to listen there.
     */
    private void startIntegrationTestRun() {
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty('mongodbUseRunningServer', 'true')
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

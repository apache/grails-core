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

import java.nio.file.Files
import java.nio.file.Path

import org.springframework.boot.Banner
import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.util.PlaceholderResolutionException
import org.testcontainers.DockerClientFactory
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

@RestoreSystemProperties
class MongoIntegrationTestInitializerSpec extends Specification {

    StartMongoGrailsIntegrationExtension extension = new StartMongoGrailsIntegrationExtension()

    @TempDir
    Path directory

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
        'mongodb://root:secret@127.0.0.2/app3?authSource=admin'                                          || 'mongodb://localhost:27017/app3'
        'mongodb://root:secret@127.2/app3?authSource=admin'                                              || 'mongodb://localhost:27017/app3'
        'mongodb://root:secret@0177.0.0.1/app3?authSource=admin'                                         || 'mongodb://localhost:27017/app3'
        'mongodb://root:secret@127.1:27018/app3?authSource=admin'                                        || 'mongodb://localhost:27017/app3'
        'mongodb://root:secret@[::ffff:127.0.0.2]/app3?authSource=admin'                                 || 'mongodb://localhost:27017/app3'
        'mongodb://root:secret@[0:0:0:0:0:0:0:2]/app3?authSource=admin'                                  || 'mongodb://localhost:27017/app3'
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

    void 'a placeholder in the URL under #key is resolved with the value set for the environment of the tests before its default, as Grails resolves it'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when: 'the URL has placeholders with defaults, and the configuration sets the database only for the test environment, as in application.properties'
        val environment = runApplication([(key): 'mongodb://${db.host:db.example.com}/${db.name:development}',
                                          'environments.test.db.name': 'integration'])

        then: 'the URL is pointed at the server, with the database of the test environment'
        environment.getProperty('grails.mongodb.url') == 'mongodb://localhost:27017/integration'

        where:
        key << ['grails.mongodb.url', 'environments.test.grails.mongodb.url']
    }

    void 'a value that an environment variable, #variables, sets for the environment of the tests wins over the one of the configuration, as Grails reads it'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when: 'the configuration sets the URL or a placeholder in it for the test environment, as in application.properties, and an environment variable sets it too'
        val environment = runApplication(configuration, variables)

        then: 'the URL is pointed at the server, with the database of the environment variable'
        environment.getProperty('grails.mongodb.url') == 'mongodb://localhost:27017/integration'

        where:
        configuration                                                                                                        | variables
        ['environments.test.grails.mongodb.url': 'mongodb://db.example.com/development']                                     | ['ENVIRONMENTS_TEST_GRAILS_MONGODB_URL': 'mongodb://db2.example.com/integration']
        ['grails.mongodb.url': 'mongodb://db.example.com/${db.name:development}', 'environments.test.db.name': 'development'] | ['ENVIRONMENTS_TEST_DB_NAME': 'integration']
    }

    void 'a URL that an environment variable sets for the environment of the tests to the MongoDB already running on localhost:27017 is left to Grails'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when:
        val environment = runApplication(['environments.test.grails.mongodb.url': 'mongodb://db.example.com/development'],
                                         ['ENVIRONMENTS_TEST_GRAILS_MONGODB_URL': 'mongodb://localhost:27017/integration'])

        then: 'no URL is put in front of it, so Grails reads the URL of the environment variable'
        !environment.propertySources.contains(MongoIntegrationTestInitializer.PROPERTY_SOURCE_NAME)
    }

    void 'an environment variable for a key that the configuration does not set for the environment of the tests is not read, as Grails does not read it'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when:
        val environment = runApplication(['grails.mongodb.databaseName': 'app3'],
                                         ['ENVIRONMENTS_TEST_GRAILS_MONGODB_URL': 'mongodb://db2.example.com/integration'])

        then:
        !environment.propertySources.contains(MongoIntegrationTestInitializer.PROPERTY_SOURCE_NAME)
    }

    void 'a URL under #key whose host the configuration sets for the environment of the tests to the MongoDB already running on localhost:27017 is left to Grails'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when: 'the URL has placeholders with defaults and credentials, and the configuration sets the host and the database only for the test environment'
        val environment = runApplication([(key): 'mongodb://root:secret@${db.host:db.example.com}/${db.name:development}?authSource=admin',
                                          'environments.test.db.host': 'localhost',
                                          'environments.test.db.name': 'integration'])

        then: 'no URL is put in front of it, so Grails reads it with the credentials and with the values of the test environment'
        !environment.propertySources.contains(MongoIntegrationTestInitializer.PROPERTY_SOURCE_NAME)

        where:
        key << ['grails.mongodb.url', 'environments.test.grails.mongodb.url']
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
                'mongodb://root:secret@[0:0:0:0:0:0:0:1]/app3?authSource=admin',
                'mongodb://root:secret@[0000:0000:0000:0000:0000:0000:0000:0001]:27017/app3?authSource=admin',
                'mongodb://root:secret@[::FFFF:127.0.0.1]/app3?authSource=admin',
                'mongodb://root:secret@localhost:027017/app3?authSource=admin',
                'mongodb://user:password@127.1:27017/app3?authSource=admin',
                'mongodb://root:secret@127.0.1/app3?authSource=admin',
                'mongodb://root:secret@2130706433/app3?authSource=admin',
                'mongodb://root:secret@127.000.000.001/app3?authSource=admin',
                'mongodb://root:secret@localhost./app3?authSource=admin',
                'mongodb://localhost:27017,localhost:27018/app3?replicaSet=rs0',
        ]
    }

    void 'an empty URL is the configured one, not the URL set for the environment of the tests, as Grails reads it'() {
        given: 'an integration test run in the test environment that uses the MongoDB on localhost:27017'
        System.setProperty('grails.env', 'test')
        startIntegrationTestRun()

        when: 'the configuration sets an empty URL, a URL for the test environment and a database name'
        val environment = runApplication(['grails.mongodb.url': '',
                                          'environments.test.grails.mongodb.url': 'mongodb://db.example.com/envdb',
                                          'grails.mongodb.databaseName': 'appdb'])

        then: 'the URL is left empty, which GORM ignores, so it uses the configured database name'
        environment.getProperty('grails.mongodb.url') == ''
        environment.getProperty('grails.mongodb.databaseName') == 'appdb'
    }

    void 'a URL whose host is #host in a file that grails.config.locations names is read with that host'() {
        given: 'an integration test run that uses the MongoDB on localhost:27017'
        startIntegrationTestRun()

        and: 'a file that sets the host of the configured URL, which Grails loads after the configuration of the application'
        val file = Files.writeString(directory.resolve('mongodb.properties'), "mongodb.host=${host}\n")

        expect:
        runApplication(['grails.config.locations': file.toUri().toString(),
                        'grails.mongodb.url': 'mongodb://root:secret@${mongodb.host}/app3?authSource=admin'])
                .getProperty('grails.mongodb.url') == expected

        where:
        host             || expected
        'localhost'      || 'mongodb://root:secret@localhost/app3?authSource=admin'
        'db.example.com' || 'mongodb://localhost:27017/app3'
    }

    void 'a URL set in a file that grails.config.locations names is pointed at the server of the integration tests'() {
        given: 'an integration test run that uses the MongoDB on localhost:27017'
        startIntegrationTestRun()

        and: 'a file that sets the URL, which Grails reads in place of the one of the application'
        val file = Files.writeString(directory.resolve('mongodb.properties'), 'grails.mongodb.url=mongodb://db.example.com/app3\n')

        expect:
        runApplication(['grails.config.locations': file.toUri().toString(),
                        'grails.mongodb.url': 'mongodb://db.example.com/other'])
                .getProperty('grails.mongodb.url') == 'mongodb://localhost:27017/app3'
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

        when: 'the URL has placeholders with defaults, and the configuration sets their values only for the test environment'
        val placeholders = runApplication(['environments.test.grails.mongodb.url': 'mongodb://${db.host:db.example.com}/${db.name:development}',
                                           'environments.test.db.host': 'localhost',
                                           'environments.test.db.name': 'integration'])

        then: 'the container is given with the database of the test environment'
        placeholders.getProperty('grails.mongodb.url') == "${server}/integration"

        when: 'an environment variable sets the URL for the test environment too, which Grails reads before the configuration'
        val variable = runApplication(['environments.test.grails.mongodb.url': 'mongodb://db.example.com/development'],
                                      ['ENVIRONMENTS_TEST_GRAILS_MONGODB_URL': 'mongodb://localhost:27017/integration'])

        then: 'the container is given with the database of the environment variable'
        variable.getProperty('grails.mongodb.url') == "${server}/integration"

        when: 'the configuration sets an empty URL next to a URL for the test environment, which Grails does not read'
        val empty = runApplication(['grails.mongodb.url': '',
                                    'environments.test.grails.mongodb.url': 'mongodb://root:secret@localhost:27017/envdb?authSource=admin',
                                    'grails.mongodb.databaseName': 'appdb'])

        then: 'the container is given as a URL without a database, as without a URL, so GORM uses the configured database name'
        empty.getProperty('grails.mongodb.url') == server
        empty.getProperty('grails.mongodb.databaseName') == 'appdb'

        when: 'a file that grails.config.locations names sets the URL'
        val file = Files.writeString(directory.resolve('mongodb.properties'),
                'grails.mongodb.url=mongodb://root:secret@localhost:27017/app3?authSource=admin\n')
        val external = runApplication(['grails.config.locations': file.toUri().toString()])

        then: 'that URL is pointed at the container too'
        external.getProperty('grails.mongodb.url') == "${server}/app3"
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
     * no container is needed. The application is only configured and never connects, so nothing needs to listen there:
     * the extension then fails only the specifications annotated with {@code @Integration}, which these are not.
     */
    private void startIntegrationTestRun() {
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty('mongodbUseRunningServer', 'true')
        extension.start()
    }

    /**
     * Runs an application with the given configuration, as Spring Boot runs the application of the integration tests,
     * with the given environment variables in addition to those of the process
     *
     * @return the environment the application was given
     */
    private static ConfigurableEnvironment runApplication(Map<String, Object> configuration, Map<String, Object> variables = [:]) {
        val application = new SpringApplication(Application)
        application.webApplicationType = WebApplicationType.NONE
        application.bannerMode = Banner.Mode.OFF
        application.defaultProperties = configuration
        if (variables) {
            val processEnvironment = new HashMap<String, Object>(System.getenv())
            processEnvironment.putAll(variables)
            val environment = new StandardEnvironment()
            environment.propertySources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, processEnvironment))
            application.environment = environment
        }
        val context = application.run()
        context.close()
        context.environment
    }

    static class Application {}
}

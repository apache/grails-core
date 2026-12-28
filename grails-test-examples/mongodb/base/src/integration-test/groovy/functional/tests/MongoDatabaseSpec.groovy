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

package functional.tests

import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.mongo.StartMongoGrailsIntegrationExtension
import spock.lang.Specification

/**
 * The integration tests run against the MongoDB server that grails-testing-support-mongodb provides, a container or,
 * with the mongodbUseRunningServer system property, the MongoDB on localhost:27017, with the database of the
 * configured grails.mongodb.url. The test environment takes that URL from externalMongoConfig.yml, a file that
 * grails.config.locations names, which Grails loads after the rest of the configuration, and which names the database
 * externaldb, not the mydb of application.yml.
 */
@Integration(applicationClass = Application)
class MongoDatabaseSpec extends Specification {

    void 'the tests use the database of the configuration, on the server of the test run'() {
        given: 'a book with a title of its own'
        var title = "MongoDatabaseSpec ${UUID.randomUUID()}" as String

        when: 'GORM saves it'
        new Book(title: title).save(flush: true)

        then: 'a client of the server that grails-testing-support-mongodb provides finds it in the database of grails.mongodb.url in externalMongoConfig.yml'
        countBooks(StartMongoGrailsIntegrationExtension.connectionString, 'externaldb', title) == 1

        cleanup:
        Book.findByTitle(title)?.delete(flush: true)
    }

    private static long countBooks(String server, String database, String title) {
        MongoClients.create(server).withCloseable {
            it.getDatabase(database).getCollection('book').countDocuments(Filters.eq('title', title))
        }
    }
}

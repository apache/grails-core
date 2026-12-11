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
import org.springframework.beans.factory.annotation.Value
import spock.lang.Specification

/**
 * The integration tests run against the MongoDB server that grails-testing-support-mongodb provides, a container or,
 * with the mongodbUseRunningServer system property, the MongoDB on localhost:27017, with the database of the
 * grails.mongodb.url in application.yml.
 */
@Integration(applicationClass = Application)
class MongoDatabaseSpec extends Specification {

    @Value('${grails.mongodb.url}')
    String url

    void 'the tests use the database of the configuration, on the server of the test run'() {
        given: 'a book with a title of its own'
        var title = "MongoDatabaseSpec ${UUID.randomUUID()}" as String

        when: 'GORM saves it'
        new Book(title: title).save(flush: true)

        then: 'a client of the server that grails-testing-support-mongodb provides finds it in the database of grails.mongodb.url in application.yml'
        countBooks(StartMongoGrailsIntegrationExtension.connectionString, 'mydb', title) == 1

        and: 'the application is given the URL of that database on that server'
        url == "${StartMongoGrailsIntegrationExtension.connectionString}/mydb"

        cleanup:
        Book.findByTitle(title)?.delete(flush: true)
    }

    private static long countBooks(String server, String database, String title) {
        MongoClients.create(server).withCloseable {
            it.getDatabase(database).getCollection('book').countDocuments(Filters.eq('title', title))
        }
    }
}

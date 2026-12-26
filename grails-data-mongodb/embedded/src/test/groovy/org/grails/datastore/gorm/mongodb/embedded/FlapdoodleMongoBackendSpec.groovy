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
package org.grails.datastore.gorm.mongodb.embedded

import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients

import org.bson.Document

import spock.lang.Specification

/**
 * Only covers behaviour that does not start a real mongod: FlapdoodleMongoBackend.start()
 * downloads and launches an actual MongoDB binary as a child process, which is functional/
 * integration territory (already exercised by EmbeddedMongoLifecycleSpec/
 * EmbeddedMongoInitializerSpec), not something a unit spec should trigger.
 */
class FlapdoodleMongoBackendSpec extends Specification {

    FlapdoodleMongoBackend backend = new FlapdoodleMongoBackend()

    void 'the backend is named flapdoodle'() {
        expect:
        backend.name == FlapdoodleMongoBackend.NAME
        backend.name == 'flapdoodle'
    }

    void 'the backend is available, since flapdoodle is a test dependency of this module'() {
        expect:
        backend.isAvailable()
    }

    void 'starting with the unrecognised version #version fails before any mongod is started'() {
        given: 'a version string that is neither a Version.Main constant nor an exact version'
        EmbeddedMongoSettings settings = new EmbeddedMongoSettings(0, version, null)

        when:
        backend.start(settings)

        then:
        IllegalStateException ex = thrown(IllegalStateException)
        ex.message == "${EmbeddedMongoInitializer.VERSION}=$version is neither a Version.Main constant nor an exact version. " +
                'Use a name such as V8_0 or V7_0, or a full version number such as 9.0.9.'

        where:
        version << ['not-a-real-version', '9.0', '9', '9.0.x']
    }

    void 'MongoDB #version is run when asked for by its number'() {
        when:
        RunningEmbeddedMongo running = backend.start(new EmbeddedMongoSettings(port, version, null, replicaSet))
        MongoClient client = MongoClients.create("mongodb://$running.host:$running.port")
        client.getDatabase('bookstore').getCollection('books').insertOne(new Document('title', 'Grails in Action'))

        then:
        client.getDatabase('admin').runCommand(new Document('buildInfo', 1)).version == version
        client.getDatabase('admin').runCommand(new Document('hello', 1)).setName == replicaSet
        client.getDatabase('bookstore').getCollection('books').countDocuments() == 1

        cleanup:
        client?.close()
        running?.stop()

        where: 'the first is a release flapdoodle lists, the second is one it has no line for'
        version  | port  | replicaSet
        '8.0.23' | 27967 | null
        '9.0.9'  | 27966 | 'rs0'
    }

    void 'a release MongoDB does not offer for this platform is reported as such'() {
        when:
        backend.start(new EmbeddedMongoSettings(27965, '9.0.999', null))

        then: 'rather than as a port something else is using'
        IllegalStateException ex = thrown(IllegalStateException)
        ex.message.startsWith("${EmbeddedMongoInitializer.VERSION}=9.0.999 could not be downloaded")
    }
}

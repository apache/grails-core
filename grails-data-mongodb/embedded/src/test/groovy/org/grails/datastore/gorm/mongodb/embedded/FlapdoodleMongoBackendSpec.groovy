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

import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

import com.mongodb.client.ClientSession
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer

import de.flapdoodle.os.Architecture
import de.flapdoodle.os.CommonArchitecture
import de.flapdoodle.os.CommonOS
import de.flapdoodle.os.ImmutablePlatform
import de.flapdoodle.os.Platform
import de.flapdoodle.os.linux.AlmaVersion
import de.flapdoodle.os.linux.AlpineVersion
import de.flapdoodle.os.linux.AmazonVersion
import de.flapdoodle.os.linux.ArchVersion
import de.flapdoodle.os.linux.CentosVersion
import de.flapdoodle.os.linux.DebianVersion
import de.flapdoodle.os.linux.FedoraVersion
import de.flapdoodle.os.linux.KdeNeonVersion
import de.flapdoodle.os.linux.LinuxDistribution
import de.flapdoodle.os.linux.LinuxMintVersion
import de.flapdoodle.os.linux.ManjaroVersion
import de.flapdoodle.os.linux.OracleVersion
import de.flapdoodle.os.linux.PopOSVersion
import de.flapdoodle.os.linux.RedhatVersion
import de.flapdoodle.os.linux.RockyVersion
import de.flapdoodle.os.linux.UbuntuVersion

import org.bson.Document

import spock.lang.Isolated
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * Covers {@link FlapdoodleMongoBackend} availability, version validation, exact-version startup,
 * and download failure reporting.
 */
@Isolated
class FlapdoodleMongoBackendSpec extends Specification {

    @TempDir
    Path artifactsDir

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
        version << [
                'not-a-real-version',
                '9.0',
                '9',
                '9.0.x',
                '9.0.2200000000',
                '2200000000.0.0',
                '9.2200000000.0',
                '7.0.27-rc0',
        ]
    }

    void 'MongoDB 8.0.23 is run when asked for by its number'() {
        when: 'a release flapdoodle lists is requested by its exact version'
        RunningEmbeddedMongo running = backend.start(new EmbeddedMongoSettings(27967, '8.0.23', null, null))
        MongoClient client = MongoClients.create("mongodb://$running.host:$running.port")
        client.getDatabase('bookstore').getCollection('books').insertOne(new Document('title', 'Grails in Action'))

        then:
        client.getDatabase('admin').runCommand(new Document('buildInfo', 1)).version == '8.0.23'
        client.getDatabase('admin').runCommand(new Document('hello', 1)).setName == null
        client.getDatabase('bookstore').getCollection('books').countDocuments() == 1

        cleanup:
        client?.close()
        running?.stop()
    }

    @Requires({ FlapdoodleMongoBackendSpec.mongo9ArchiveAvailableForCurrentPlatform() })
    void 'MongoDB 9.0.9 is run when asked for by its number on platforms with published 9.0 archives'() {
        when: 'a release flapdoodle has no line for is requested as a replica set'
        RunningEmbeddedMongo running = backend.start(new EmbeddedMongoSettings(27966, '9.0.9', null, 'rs0'))
        MongoClient client = MongoClients.create("mongodb://$running.host:$running.port")
        ClientSession session = client.startSession()
        session.startTransaction()
        client.getDatabase('bookstore').getCollection('books')
                .insertOne(session, new Document('title', 'Grails in Action'))
        client.getDatabase('bookstore').getCollection('authors')
                .insertOne(session, new Document('name', 'Glen Smith'))
        session.commitTransaction()

        then:
        client.getDatabase('admin').runCommand(new Document('buildInfo', 1)).version == '9.0.9'
        client.getDatabase('admin').runCommand(new Document('hello', 1)).setName == 'rs0'
        client.getDatabase('bookstore').getCollection('books').countDocuments() == 1
        client.getDatabase('bookstore').getCollection('authors').countDocuments() == 1

        cleanup:
        session?.close()
        client?.close()
        running?.stop()
    }

    @Unroll
    void 'MongoDB 9.0.9 live-test guard is #expected on #label'() {
        expect:
        mongo9ArchiveAvailableFor(platform) == expected

        where:
        label                       | platform                                                                  || expected
        'Ubuntu 20.04 x86_64'       | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Ubuntu, UbuntuVersion.Ubuntu_20_04) || false
        'Ubuntu 20.04 ARM64'        | linuxPlatform(CommonArchitecture.ARM_64, LinuxDistribution.Ubuntu, UbuntuVersion.Ubuntu_20_04) || false
        'unidentified Linux x86_64' | unidentifiedLinux(CommonArchitecture.X86_64)                              || false
        'unidentified Linux ARM64'  | unidentifiedLinux(CommonArchitecture.ARM_64)                              || false
        'Linux Mint 20.3 x86_64'    | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.LinuxMint, LinuxMintVersion.LINUX_MINT_20_3) || false
        'Debian 11 x86_64'          | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Debian, DebianVersion.DEBIAN_11) || false
        'Amazon Linux 2 x86_64'     | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Amazon, AmazonVersion.AmazonLinux2) || false
        'Alpine Linux x86_64'       | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Alpine, AlpineVersion.ALPINE_3_20) || false
        'Ubuntu 22.04 x86_64'       | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Ubuntu, UbuntuVersion.Ubuntu_22_04) || true
        'Ubuntu 24.04 x86_64'       | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Ubuntu, UbuntuVersion.Ubuntu_24_04) || true
        'Debian 12 x86_64'          | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Debian, DebianVersion.DEBIAN_12) || true
        'Amazon Linux 2023 x86_64'  | linuxPlatform(CommonArchitecture.X86_64, LinuxDistribution.Amazon, AmazonVersion.AmazonLinux2023) || true
        'Amazon Linux 2023 ARM64'   | linuxPlatform(CommonArchitecture.ARM_64, LinuxDistribution.Amazon, AmazonVersion.AmazonLinux2023) || true
        'Ubuntu 24.04 x86_32'       | linuxPlatform(CommonArchitecture.X86_32, LinuxDistribution.Ubuntu, UbuntuVersion.Ubuntu_24_04) || false
        'Debian 12 x86_32'          | linuxPlatform(CommonArchitecture.X86_32, LinuxDistribution.Debian, DebianVersion.DEBIAN_12) || false
        'Amazon Linux 2023 ARM32'   | linuxPlatform(CommonArchitecture.ARM_32, LinuxDistribution.Amazon, AmazonVersion.AmazonLinux2023) || false
        'macOS x86_64'              | ImmutablePlatform.builder().operatingSystem(CommonOS.OS_X).architecture(CommonArchitecture.X86_64).build() || true
        'macOS ARM64'               | ImmutablePlatform.builder().operatingSystem(CommonOS.OS_X).architecture(CommonArchitecture.ARM_64).build() || true
        'Windows x86_64'            | ImmutablePlatform.builder().operatingSystem(CommonOS.Windows).architecture(CommonArchitecture.X86_64).build() || true
    }

    void 'a release MongoDB does not offer for this platform is reported as such'() {
        given: 'a local HTTP server returning 403 and an isolated artifact store'
        List<String> requestedPaths = new CopyOnWriteArrayList<>()
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName('127.0.0.1'), 0), 0)
        server.createContext('/') { HttpExchange exchange ->
            requestedPaths.add(exchange.requestURI.rawPath)
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
        }
        server.start()
        String baseUrl = "http://127.0.0.1:${server.address.port}"
        String previousBaseUrl = System.getProperty('de.flapdoodle.embed.mongo.baseUrl')
        String previousArtifacts = System.getProperty('de.flapdoodle.embed.mongo.artifacts')
        System.setProperty('de.flapdoodle.embed.mongo.baseUrl', baseUrl)
        System.setProperty('de.flapdoodle.embed.mongo.artifacts', artifactsDir.toAbsolutePath().toString())

        when:
        backend.start(new EmbeddedMongoSettings(27965, '9.0.999', null))

        then: 'rather than as a port something else is using'
        IllegalStateException ex = thrown(IllegalStateException)
        requestedPaths.size() == 1
        requestedPaths[0].contains('9.0.999')
        ex.message.startsWith("${EmbeddedMongoInitializer.VERSION}=9.0.999 could not be downloaded")
        ex.message.contains(baseUrl + requestedPaths[0])

        cleanup:
        restoreSystemProperty('de.flapdoodle.embed.mongo.baseUrl', previousBaseUrl)
        restoreSystemProperty('de.flapdoodle.embed.mongo.artifacts', previousArtifacts)
        server?.stop(0)
    }

    static boolean mongo9ArchiveAvailableForCurrentPlatform() {
        mongo9ArchiveAvailableFor(Platform.detect(CommonOS.list()))
    }

    static boolean mongo9ArchiveAvailableFor(Platform platform) {
        if (platform.operatingSystem() == CommonOS.OS_X) {
            return platform.architecture() == CommonArchitecture.X86_64 ||
                    platform.architecture() == CommonArchitecture.ARM_64
        }
        if (platform.operatingSystem() == CommonOS.Windows) {
            return platform.architecture() == CommonArchitecture.X86_64
        }
        if (platform.operatingSystem() != CommonOS.Linux || platform.version().isEmpty()) {
            return false
        }
        if (platform.architecture() != CommonArchitecture.X86_64 &&
                platform.architecture() != CommonArchitecture.ARM_64) {
            return false
        }
        de.flapdoodle.os.Version version = platform.version().get()
        if (version instanceof UbuntuVersion) {
            return version.ordinal() >= UbuntuVersion.Ubuntu_22_04.ordinal()
        }
        if (version instanceof LinuxMintVersion) {
            return version.ordinal() >= LinuxMintVersion.LINUX_MINT_21_0.ordinal()
        }
        if (version instanceof PopOSVersion || version instanceof KdeNeonVersion ||
                version instanceof ManjaroVersion || version instanceof ArchVersion ||
                version instanceof RockyVersion || version instanceof AlmaVersion ||
                version instanceof FedoraVersion) {
            return true
        }
        if (version instanceof DebianVersion) {
            return version.ordinal() >= DebianVersion.DEBIAN_12.ordinal()
        }
        if (version instanceof AmazonVersion) {
            return version == AmazonVersion.AmazonLinux2023
        }
        if (version instanceof RedhatVersion) {
            return version.ordinal() >= RedhatVersion.Redhat_8.ordinal()
        }
        if (version instanceof OracleVersion) {
            return version.ordinal() >= OracleVersion.Oracle_8.ordinal()
        }
        if (version instanceof CentosVersion) {
            return version.ordinal() >= CentosVersion.CentOS_8.ordinal()
        }
        false
    }

    private static Platform linuxPlatform(Architecture architecture, LinuxDistribution distribution,
            de.flapdoodle.os.Version version) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Linux)
                .architecture(architecture)
                .distribution(distribution)
                .version(version)
                .build()
    }

    private static Platform unidentifiedLinux(Architecture architecture) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Linux)
                .architecture(architecture)
                .build()
    }

    private static void restoreSystemProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key)
        }
        else {
            System.setProperty(key, previous)
        }
    }
}

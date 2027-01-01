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

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer

import de.flapdoodle.embed.mongo.distribution.Version

import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.MapPropertySource

import spock.lang.Isolated
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * Verifies MongoDB version parsing, package resolution, archive metadata handling, and named
 * defaults through the public {@link EmbeddedMongoInitializer} API across platforms using
 * Flapdoodle's OS override, an isolated artifact cache, and a local HTTP stub.
 */
@Isolated
class ExactVersionPackageResolverSpec extends Specification {

    private static final String OS_OVERRIDE_PROPERTY = 'de.flapdoodle.os.override'
    private static final String BASE_URL_PROPERTY = 'de.flapdoodle.embed.mongo.baseUrl'
    private static final String ARTIFACTS_PROPERTY = 'de.flapdoodle.embed.mongo.artifacts'
    private static final int TEST_PORT = 27950

    @Shared
    HttpServer server

    @Shared
    String baseUrl

    @Shared
    List<String> recordedPaths = new CopyOnWriteArrayList<>()

    @Shared
    volatile byte[] responseBody

    @Shared
    volatile int responseStatus = 403

    @TempDir
    Path artifactsDir

    private String previousOsOverride
    private String previousBaseUrl
    private String previousArtifacts

    void setupSpec() {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName('127.0.0.1'), 0), 0)
        server.createContext('/') { HttpExchange exchange ->
            recordedPaths.add(exchange.requestURI.rawPath)
            byte[] body = responseBody
            if (responseStatus == 200 && body != null) {
                exchange.sendResponseHeaders(200, body.length)
                exchange.responseBody.withCloseable { OutputStream out ->
                    out.write(body)
                }
            }
            else {
                exchange.sendResponseHeaders(responseStatus, -1)
            }
            exchange.close()
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    void cleanupSpec() {
        server?.stop(0)
    }

    void setup() {
        recordedPaths.clear()
        responseStatus = 403
        responseBody = null
        previousOsOverride = System.getProperty(OS_OVERRIDE_PROPERTY)
        previousBaseUrl = System.getProperty(BASE_URL_PROPERTY)
        previousArtifacts = System.getProperty(ARTIFACTS_PROPERTY)
        System.setProperty(BASE_URL_PROPERTY, baseUrl)
        System.setProperty(ARTIFACTS_PROPERTY, artifactsDir.toAbsolutePath().toString())
    }

    void cleanup() {
        restoreSystemProperty(OS_OVERRIDE_PROPERTY, previousOsOverride)
        restoreSystemProperty(BASE_URL_PROPERTY, previousBaseUrl)
        restoreSystemProperty(ARTIFACTS_PROPERTY, previousArtifacts)
    }

    @Unroll
    void 'omitted intermediate patch #version retains the #label same-line platform template through the initializer'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then:
        recordedPaths == [expectedPath]
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$version could not be downloaded")
        ex.message.contains(baseUrl + expectedPath)
        !ex.message.contains('something else may already be using')

        where:
        label                       | version  | osOverride                        || expectedPath
        'Amazon Linux 2023 x86_64'  | '7.0.33' | 'Linux|X86_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-x86_64-amazon2023-7.0.33.tgz'
        'Amazon Linux 2023 ARM64'   | '7.0.33' | 'Linux|ARM_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-aarch64-amazon2023-7.0.33.tgz'
        'Debian 12 x86_64'          | '7.0.33' | 'Linux|X86_64|Debian|DEBIAN_12'   || '/linux/mongodb-linux-x86_64-debian12-7.0.33.tgz'
        'RHEL 8 x86_64 (7.0.10)'    | '7.0.10' | 'Linux|X86_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-x86_64-rhel80-7.0.10.tgz'
        'RHEL 8 ARM64 (7.0.10)'     | '7.0.10' | 'Linux|ARM_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-aarch64-rhel82-7.0.10.tgz'
        'RHEL 8 x86_64 (7.0.13)'    | '7.0.13' | 'Linux|X86_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-x86_64-rhel80-7.0.13.tgz'
        'RHEL 8 ARM64 (7.0.13)'     | '7.0.13' | 'Linux|ARM_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-aarch64-rhel82-7.0.13.tgz'
        'RHEL 8 x86_64 (7.0.27)'    | '7.0.27' | 'Linux|X86_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-x86_64-rhel8-7.0.27.tgz'
        'RHEL 8 ARM64 (7.0.27)'     | '7.0.27' | 'Linux|ARM_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-aarch64-rhel8-7.0.27.tgz'
        'RHEL 8 x86_64 (7.0.33)'    | '7.0.33' | 'Linux|X86_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-x86_64-rhel8-7.0.33.tgz'
        'RHEL 8 ARM64 (7.0.33)'     | '7.0.33' | 'Linux|ARM_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-aarch64-rhel8-7.0.33.tgz'
        'RHEL 8 x86_64 (7.3.3)'     | '7.3.3'  | 'Linux|X86_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-x86_64-rhel80-7.3.3.tgz'
        'RHEL 8 ARM64 (7.3.3)'      | '7.3.3'  | 'Linux|ARM_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-aarch64-rhel82-7.3.3.tgz'
        'RHEL 8 x86_64 (7.3.4)'     | '7.3.4'  | 'Linux|X86_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-x86_64-rhel8-7.3.4.tgz'
        'RHEL 8 ARM64 (7.3.4)'      | '7.3.4'  | 'Linux|ARM_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-aarch64-rhel8-7.3.4.tgz'
        'RHEL 8 x86_64 (7.3.5)'     | '7.3.5'  | 'Linux|X86_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-x86_64-rhel8-7.3.5.tgz'
        'RHEL 8 ARM64 (7.3.5)'      | '7.3.5'  | 'Linux|ARM_64|Redhat|Redhat_8'    || '/linux/mongodb-linux-aarch64-rhel8-7.3.5.tgz'
        'Rocky 8 x86_64 (7.3.4)'    | '7.3.4'  | 'Linux|X86_64|Rocky|Rocky_8'      || '/linux/mongodb-linux-x86_64-rhel8-7.3.4.tgz'
        'Rocky 8 ARM64 (7.3.4)'     | '7.3.4'  | 'Linux|ARM_64|Rocky|Rocky_8'      || '/linux/mongodb-linux-aarch64-rhel8-7.3.4.tgz'
        'RHEL 9 x86_64 (7.3.4)'     | '7.3.4'  | 'Linux|X86_64|Redhat|Redhat_9'    || '/linux/mongodb-linux-x86_64-rhel90-7.3.4.tgz'
        'RHEL 9 x86_64 (8.0.2)'     | '8.0.2'  | 'Linux|X86_64|Redhat|Redhat_9'    || '/linux/mongodb-linux-x86_64-rhel93-8.0.2.tgz'
        'Ubuntu 24.04 x86_64 (8.0)' | '8.0.22' | 'Linux|X86_64|Ubuntu|Ubuntu_24_04' || '/linux/mongodb-linux-x86_64-ubuntu2404-8.0.22.tgz'
        'Amazon Linux 2023 (newer)' | '7.0.35' | 'Linux|X86_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-x86_64-amazon2023-7.0.35.tgz'
    }

    @Unroll
    void 'unlisted release line #version retains historical #label archive identifiers through the initializer'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then:
        recordedPaths == [expectedPath]
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$version could not be downloaded")
        ex.message.contains(baseUrl + expectedPath)

        where:
        label                      | version | osOverride                            || expectedPath
        'RHEL 8 x86_64'            | '7.2.0' | 'Linux|X86_64|Redhat|Redhat_8'        || '/linux/mongodb-linux-x86_64-rhel80-7.2.0.tgz'
        'RHEL 8 ARM64'             | '7.2.0' | 'Linux|ARM_64|Redhat|Redhat_8'        || '/linux/mongodb-linux-aarch64-rhel82-7.2.0.tgz'
        'Amazon Linux 2023 x86_64' | '7.2.0' | 'Linux|X86_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-x86_64-amazon2023-7.2.0.tgz'
        'Amazon Linux 2023 ARM64'  | '7.2.0' | 'Linux|ARM_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-aarch64-amazon2023-7.2.0.tgz'
        'Ubuntu 24.04 x86_64'      | '7.2.0' | 'Linux|X86_64|Ubuntu|Ubuntu_24_04'    || '/linux/mongodb-linux-x86_64-ubuntu2204-7.2.0.tgz'
        'Debian 12 x86_64 (7.2.0)' | '7.2.0' | 'Linux|X86_64|Debian|DEBIAN_12'       || '/linux/mongodb-linux-x86_64-debian12-7.2.0.tgz'
        'Debian 12 x86_64 (7.2.1)' | '7.2.1' | 'Linux|X86_64|Debian|DEBIAN_12'       || '/linux/mongodb-linux-x86_64-debian12-7.2.1.tgz'
        'Debian 12 x86_64 (7.2.2)' | '7.2.2' | 'Linux|X86_64|Debian|DEBIAN_12'       || '/linux/mongodb-linux-x86_64-debian12-7.2.2.tgz'
        'Debian 13 x86_64 (7.2.0)' | '7.2.0' | 'Linux|X86_64|Debian|DEBIAN_13'       || '/linux/mongodb-linux-x86_64-debian12-7.2.0.tgz'
        'Debian 11 x86_64 (7.2.0)' | '7.2.0' | 'Linux|X86_64|Debian|DEBIAN_11'       || '/linux/mongodb-linux-x86_64-debian11-7.2.0.tgz'
        'Debian 11 x86_64 (7.2.1)' | '7.2.1' | 'Linux|X86_64|Debian|DEBIAN_11'       || '/linux/mongodb-linux-x86_64-debian11-7.2.1.tgz'
        'Debian 11 x86_64 (7.2.2)' | '7.2.2' | 'Linux|X86_64|Debian|DEBIAN_11'       || '/linux/mongodb-linux-x86_64-debian11-7.2.2.tgz'
        'RHEL 8 x86_64'            | '6.1.0' | 'Linux|X86_64|Redhat|Redhat_8'        || '/linux/mongodb-linux-x86_64-rhel80-6.1.0.tgz'
        'RHEL 8 ARM64'             | '6.1.0' | 'Linux|ARM_64|Redhat|Redhat_8'        || '/linux/mongodb-linux-aarch64-rhel82-6.1.0.tgz'
        'RHEL 8 x86_64'            | '6.2.0' | 'Linux|X86_64|Redhat|Redhat_8'        || '/linux/mongodb-linux-x86_64-rhel80-6.2.0.tgz'
        'RHEL 8 ARM64'             | '6.2.0' | 'Linux|ARM_64|Redhat|Redhat_8'        || '/linux/mongodb-linux-aarch64-rhel82-6.2.0.tgz'
    }

    @Unroll
    void 'published Amazon Linux 2023 MongoDB #version on #label resolves amazon2023 through the initializer'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then:
        recordedPaths == [expectedPath]
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$version could not be downloaded")
        ex.message.contains(baseUrl + expectedPath)

        where:
        label    | version  | osOverride                            || expectedPath
        'x86_64' | '6.0.28' | 'Linux|X86_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-x86_64-amazon2023-6.0.28.tgz'
        'ARM64'  | '6.0.28' | 'Linux|ARM_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-aarch64-amazon2023-6.0.28.tgz'
        'x86_64' | '6.0.15' | 'Linux|X86_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-x86_64-amazon2023-6.0.15.tgz'
        'ARM64'  | '6.0.15' | 'Linux|ARM_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-aarch64-amazon2023-6.0.15.tgz'
    }

    void 'falls back to the closest earlier line when the requested major/minor line has no template for the platform'() {
        when: 'Debian 11 has 7.x templates in Flapdoodle but no 8.0 template'
        IllegalStateException ex = initializeExpectingFailure('Linux|X86_64|Debian|DEBIAN_11', '8.0.22')

        then:
        recordedPaths == ['/linux/mongodb-linux-x86_64-debian11-8.0.22.tgz']
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=8.0.22 could not be downloaded")
        ex.message.contains(baseUrl + '/linux/mongodb-linux-x86_64-debian11-8.0.22.tgz')
    }

    @Unroll
    void 'direct catalog compatibility downgrades upgrade to published native archives on #label (#version) through the initializer'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then:
        recordedPaths == [expectedPath]
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$version could not be downloaded")
        ex.message.contains(baseUrl + expectedPath)
        !ex.message.contains('something else may already be using')

        where:
        label                      | version  | osOverride                         || expectedPath
        'Debian 12 x86_64'         | '7.0.3'  | 'Linux|X86_64|Debian|DEBIAN_12'    || '/linux/mongodb-linux-x86_64-debian12-7.0.3.tgz'
        'Debian 12 x86_64'         | '7.0.4'  | 'Linux|X86_64|Debian|DEBIAN_12'    || '/linux/mongodb-linux-x86_64-debian12-7.0.4.tgz'
        'Debian 12 x86_64'         | '7.0.5'  | 'Linux|X86_64|Debian|DEBIAN_12'    || '/linux/mongodb-linux-x86_64-debian12-7.0.5.tgz'
        'Debian 13 x86_64'         | '7.0.3'  | 'Linux|X86_64|Debian|DEBIAN_13'    || '/linux/mongodb-linux-x86_64-debian12-7.0.3.tgz'
        'Debian 13 x86_64'         | '7.0.4'  | 'Linux|X86_64|Debian|DEBIAN_13'    || '/linux/mongodb-linux-x86_64-debian12-7.0.4.tgz'
        'Debian 12 x86_64 (older)' | '7.0.2'  | 'Linux|X86_64|Debian|DEBIAN_12'    || '/linux/mongodb-linux-x86_64-debian11-7.0.2.tgz'
        'Debian 12 x86_64 (older)' | '7.0.0'  | 'Linux|X86_64|Debian|DEBIAN_12'    || '/linux/mongodb-linux-x86_64-debian11-7.0.0.tgz'
        'Debian 12 x86_64 (7.1)'   | '7.1.1'  | 'Linux|X86_64|Debian|DEBIAN_12'    || '/linux/mongodb-linux-x86_64-debian11-7.1.1.tgz'
        'Debian 12 x86_64 (6.0)'   | '6.0.28' | 'Linux|X86_64|Debian|DEBIAN_12'    || '/linux/mongodb-linux-x86_64-debian11-6.0.28.tgz'
        'Debian 13 x86_64 (older)' | '7.0.2'  | 'Linux|X86_64|Debian|DEBIAN_13'    || '/linux/mongodb-linux-x86_64-debian11-7.0.2.tgz'
        'Debian 11 x86_64'         | '7.0.3'  | 'Linux|X86_64|Debian|DEBIAN_11'    || '/linux/mongodb-linux-x86_64-debian11-7.0.3.tgz'
        'Debian 11 x86_64'         | '7.0.4'  | 'Linux|X86_64|Debian|DEBIAN_11'    || '/linux/mongodb-linux-x86_64-debian11-7.0.4.tgz'
        'RHEL 9 x86_64'            | '6.0.3'  | 'Linux|X86_64|Redhat|Redhat_9'     || '/linux/mongodb-linux-x86_64-rhel90-6.0.3.tgz'
        'RHEL 9 x86_64 (older)'    | '6.0.2'  | 'Linux|X86_64|Redhat|Redhat_9'     || '/linux/mongodb-linux-x86_64-rhel80-6.0.2.tgz'
        'Rocky 9 x86_64'           | '6.0.3'  | 'Linux|X86_64|Rocky|Rocky_9'       || '/linux/mongodb-linux-x86_64-rhel90-6.0.3.tgz'
        'RHEL 9 ARM64'             | '6.0.4'  | 'Linux|ARM_64|Redhat|Redhat_9'     || '/linux/mongodb-linux-aarch64-rhel90-6.0.4.tgz'
        'RHEL 9 ARM64'             | '6.0.6'  | 'Linux|ARM_64|Redhat|Redhat_9'     || '/linux/mongodb-linux-aarch64-rhel90-6.0.6.tgz'
        'RHEL 9 ARM64 (older)'     | '6.0.3'  | 'Linux|ARM_64|Redhat|Redhat_9'     || '/linux/mongodb-linux-aarch64-rhel82-6.0.3.tgz'
        'RHEL 9 ARM64 (6.3)'       | '6.3.1'  | 'Linux|ARM_64|Redhat|Redhat_9'     || '/linux/mongodb-linux-aarch64-rhel90-6.3.1.tgz'
        'RHEL 9 ARM64 (6.3)'       | '6.3.2'  | 'Linux|ARM_64|Redhat|Redhat_9'     || '/linux/mongodb-linux-aarch64-rhel90-6.3.2.tgz'
        'RHEL 8 x86_64 (control)'  | '6.0.3'  | 'Linux|X86_64|Redhat|Redhat_8'     || '/linux/mongodb-linux-x86_64-rhel80-6.0.3.tgz'
        'RHEL 8 ARM64 (control)'   | '6.0.4'  | 'Linux|ARM_64|Redhat|Redhat_8'     || '/linux/mongodb-linux-aarch64-rhel82-6.0.4.tgz'
        'RHEL 8 ARM64 (control)'   | '6.3.1'  | 'Linux|ARM_64|Redhat|Redhat_8'     || '/linux/mongodb-linux-aarch64-rhel82-6.3.1.tgz'
    }

    @Unroll
    void 'listed patch #version resolves directly on #label through the initializer'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then:
        recordedPaths == [expectedPath]
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$version could not be downloaded")
        ex.message.contains(baseUrl + expectedPath)

        where:
        label                      | version  | osOverride                            || expectedPath
        'Ubuntu 22.04 x86_64'      | '6.0.28' | 'Linux|X86_64|Ubuntu|Ubuntu_22_04'    || '/linux/mongodb-linux-x86_64-ubuntu2204-6.0.28.tgz'
        'Ubuntu 24.04 x86_64'      | '8.0.23' | 'Linux|X86_64|Ubuntu|Ubuntu_24_04'    || '/linux/mongodb-linux-x86_64-ubuntu2404-8.0.23.tgz'
        'Amazon Linux 2023 x86_64' | '8.0.23' | 'Linux|X86_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-x86_64-amazon2023-8.0.23.tgz'
        'Amazon Linux 2023 ARM64'  | '8.0.23' | 'Linux|ARM_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-aarch64-amazon2023-8.0.23.tgz'
        'Debian 12 x86_64'         | '8.0.23' | 'Linux|X86_64|Debian|DEBIAN_12'       || '/linux/mongodb-linux-x86_64-debian12-8.0.23.tgz'
        'macOS x86_64'             | '8.0.23' | 'OS_X|X86_64'                         || '/osx/mongodb-macos-x86_64-8.0.23.tgz'
        'macOS ARM64'              | '8.0.23' | 'OS_X|ARM_64'                         || '/osx/mongodb-macos-arm64-8.0.23.tgz'
        'Windows x86_64'           | '8.0.23' | 'Windows|X86_64'                      || '/windows/mongodb-windows-x86_64-8.0.23.zip'
    }

    @Unroll
    void 'release #version newer than the catalog resolves on #label through the initializer'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then:
        recordedPaths == [expectedPath]
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$version could not be downloaded")
        ex.message.contains(baseUrl + expectedPath)

        where:
        label                       | version | osOverride                            || expectedPath
        'Ubuntu 24.04 x86_64'       | '9.0.9' | 'Linux|X86_64|Ubuntu|Ubuntu_24_04'    || '/linux/mongodb-linux-x86_64-ubuntu2404-9.0.9.tgz'
        'Ubuntu 22.04 x86_64'       | '9.0.9' | 'Linux|X86_64|Ubuntu|Ubuntu_22_04'    || '/linux/mongodb-linux-x86_64-ubuntu2204-9.0.9.tgz'
        'Ubuntu 20.04 x86_64'       | '9.0.9' | 'Linux|X86_64|Ubuntu|Ubuntu_20_04'    || '/linux/mongodb-linux-x86_64-ubuntu2004-9.0.9.tgz'
        'unidentified Linux x86_64' | '9.0.9' | 'Linux|X86_64'                        || '/linux/mongodb-linux-x86_64-ubuntu2004-9.0.9.tgz'
        'Debian 12 x86_64'          | '9.0.9' | 'Linux|X86_64|Debian|DEBIAN_12'       || '/linux/mongodb-linux-x86_64-debian12-9.0.9.tgz'
        'Amazon Linux 2023 x86_64'  | '9.0.9' | 'Linux|X86_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-x86_64-amazon2023-9.0.9.tgz'
        'Amazon Linux 2023 ARM64'   | '9.0.9' | 'Linux|ARM_64|Amazon|AmazonLinux2023' || '/linux/mongodb-linux-aarch64-amazon2023-9.0.9.tgz'
        'macOS x86_64'              | '9.0.9' | 'OS_X|X86_64'                         || '/osx/mongodb-macos-x86_64-9.0.9.tgz'
        'macOS ARM64'               | '9.0.9' | 'OS_X|ARM_64'                         || '/osx/mongodb-macos-arm64-9.0.9.tgz'
        'Windows x86_64'            | '9.0.9' | 'Windows|X86_64'                      || '/windows/mongodb-windows-x86_64-9.0.9.zip'
    }

    @Unroll
    void 'named release line #label resolves through Flapdoodle standard catalog on #osOverride'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then:
        recordedPaths == [expectedPath]
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$expectedVersionLabel could not be downloaded")
        ex.message.contains(baseUrl + expectedPath)

        where:
        label          | version | expectedVersionLabel | osOverride                         || expectedPath
        'default V8_0' | null    | 'V8_0'               | 'Linux|X86_64|Ubuntu|Ubuntu_24_04' || "/linux/mongodb-linux-x86_64-ubuntu2404-${Version.Main.V8_0.asInDownloadPath()}.tgz"
        'V8_0'         | 'V8_0'  | 'V8_0'               | 'OS_X|ARM_64'                      || "/osx/mongodb-macos-arm64-${Version.Main.V8_0.asInDownloadPath()}.tgz"
        'V7_0'         | 'V7_0'  | 'V7_0'               | 'Linux|X86_64|Debian|DEBIAN_12'    || "/linux/mongodb-linux-x86_64-debian12-${Version.Main.V7_0.asInDownloadPath()}.tgz"
    }

    void 'named Version.Main bypasses the exact-version package resolver and reports unresolved packages clearly'() {
        when: 'V6_0 is requested on Amazon Linux 2023 where Flapdoodle does not catalog 6.0'
        IllegalStateException ex = initializeExpectingFailure('Linux|X86_64|Amazon|AmazonLinux2023', 'V6_0')

        then: 'Flapdoodle standard catalog rejects it directly without invoking fallback or blaming the port'
        recordedPaths.isEmpty()
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=V6_0: no MongoDB package could be resolved for platform")
        ex.message.contains('AmazonLinux2023')
        !ex.message.contains('could not be downloaded')
        !ex.message.contains('something else may already be using')
        ex.cause != null
    }

    @Unroll
    void 'unavailable Amazon Linux 2023 #label MongoDB #version fails package resolution through the initializer'() {
        when:
        IllegalStateException ex = initializeExpectingFailure(osOverride, version)

        then: 'fails before any HTTP download attempt, naming version and platform rather than a port conflict'
        recordedPaths.isEmpty()
        ex.message.contains("${EmbeddedMongoInitializer.VERSION}=$version: no MongoDB package could be resolved for platform")
        ex.message.contains('AmazonLinux2023')
        !ex.message.contains('could not be downloaded')
        !ex.message.contains('something else may already be using')

        where:
        label    | version  | osOverride
        'ARM64'  | '6.0.0'  | 'Linux|ARM_64|Amazon|AmazonLinux2023'
        'x86_64' | '6.0.0'  | 'Linux|X86_64|Amazon|AmazonLinux2023'
        'ARM64'  | '6.0.14' | 'Linux|ARM_64|Amazon|AmazonLinux2023'
        'x86_64' | '6.0.14' | 'Linux|X86_64|Amazon|AmazonLinux2023'
    }

    @Unroll
    void 'template-resolved #version on #label preserves archive format and executable file set through the initializer'() {
        given: 'a minimal valid archive served by the local HTTP stub'
        responseStatus = 200
        responseBody = archiveBytes

        when: 'the initializer downloads and extracts the archive before attempting to launch the stub binary'
        initializeExpectingFailure(osOverride, version)

        then: 'the expected archive URL was downloaded and Flapdoodle extracted the expected executable entry'
        recordedPaths == [expectedPath]
        extractedFiles(artifactsDir).any { Path extracted -> extracted.fileName.toString() == expectedExecutable }

        where:
        label                 | version  | osOverride                         | archiveBytes                                           || expectedPath                                       | expectedExecutable
        'Windows x86_64 ZIP'  | '9.0.9'  | 'Windows|X86_64'                   | minimalZip('mongodb-windows-x86_64-9.0.9/bin/mongod.exe') || '/windows/mongodb-windows-x86_64-9.0.9.zip'     | 'mongod.exe'
        'Ubuntu 24.04 TGZ'    | '9.0.9'  | 'Linux|X86_64|Ubuntu|Ubuntu_24_04' | minimalTgz('mongodb-linux-x86_64-ubuntu2404-9.0.9/bin/mongod') || '/linux/mongodb-linux-x86_64-ubuntu2404-9.0.9.tgz' | 'mongod'
        'Debian 12 7.0.3 TGZ'  | '7.0.3'  | 'Linux|X86_64|Debian|DEBIAN_12'   | minimalTgz('mongodb-linux-x86_64-debian12-7.0.3/bin/mongod')  || '/linux/mongodb-linux-x86_64-debian12-7.0.3.tgz'   | 'mongod'
        'Debian 12 7.0.33 TGZ' | '7.0.33' | 'Linux|X86_64|Debian|DEBIAN_12'   | minimalTgz('mongodb-linux-x86_64-debian12-7.0.33/bin/mongod') || '/linux/mongodb-linux-x86_64-debian12-7.0.33.tgz'  | 'mongod'
        'Debian 12 7.2.0 TGZ'  | '7.2.0'  | 'Linux|X86_64|Debian|DEBIAN_12'   | minimalTgz('mongodb-linux-x86_64-debian12-7.2.0/bin/mongod')  || '/linux/mongodb-linux-x86_64-debian12-7.2.0.tgz'   | 'mongod'
        'RHEL 8 7.3.4 TGZ'     | '7.3.4'  | 'Linux|X86_64|Redhat|Redhat_8'    | minimalTgz('mongodb-linux-x86_64-rhel8-7.3.4/bin/mongod')     || '/linux/mongodb-linux-x86_64-rhel8-7.3.4.tgz'      | 'mongod'
    }

    private IllegalStateException initializeExpectingFailure(String osOverride, String version) {
        System.setProperty(OS_OVERRIDE_PROPERTY, osOverride)
        Map<String, Object> properties = [
                (EmbeddedMongoInitializer.BACKEND): FlapdoodleMongoBackend.NAME,
                'grails.mongodb.url'              : "mongodb://embedded:$TEST_PORT/bookstore",
        ]
        if (version != null) {
            properties[EmbeddedMongoInitializer.VERSION] = version
        }
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('test', properties))
        try {
            new EmbeddedMongoInitializer().initialize(context)
            throw new AssertionError("Expected EmbeddedMongoInitializer to fail for $version on $osOverride")
        }
        catch (IllegalStateException ex) {
            return ex
        }
        finally {
            if (context.beanFactory.containsBean(EmbeddedMongoLifecycle.BEAN_NAME)) {
                context.beanFactory.getBean(EmbeddedMongoLifecycle.BEAN_NAME, EmbeddedMongoLifecycle).stop()
            }
            context.close()
        }
    }

    private static List<Path> extractedFiles(Path baseDir) {
        Path fileSetsDir = baseDir.resolve('fileSets')
        if (!Files.isDirectory(fileSetsDir)) {
            return []
        }
        Files.walk(fileSetsDir).withCloseable { stream ->
            stream.filter { Path p -> Files.isRegularFile(p) }.toList()
        }
    }

    private static final byte[] STUB_EXECUTABLE =
            '#!/bin/sh\necho "ERROR: stub archive executable"\nexit 1\n'.getBytes(StandardCharsets.UTF_8)

    private static byte[] minimalZip(String entryName) {
        ByteArrayOutputStream out = new ByteArrayOutputStream()
        new ZipOutputStream(out).withCloseable { ZipOutputStream zip ->
            zip.putNextEntry(new ZipEntry(entryName))
            zip.write(STUB_EXECUTABLE)
            zip.closeEntry()
        }
        out.toByteArray()
    }

    private static byte[] minimalTgz(String entryName) {
        byte[] content = STUB_EXECUTABLE
        byte[] header = new byte[512]
        byte[] nameBytes = entryName.getBytes(StandardCharsets.UTF_8)
        System.arraycopy(nameBytes, 0, header, 0, nameBytes.length)
        writeAscii(header, 100, '0000755\0')
        writeAscii(header, 108, '0000000\0')
        writeAscii(header, 116, '0000000\0')
        writeAscii(header, 124, String.format('%011o\0', content.length))
        writeAscii(header, 136, '00000000000\0')
        Arrays.fill(header, 148, 156, (byte) ' ')
        header[156] = (byte) '0'
        writeAscii(header, 257, 'ustar\0')
        writeAscii(header, 263, '00')
        int checksum = 0
        for (byte b : header) {
            checksum += (b & 0xFF)
        }
        writeAscii(header, 148, String.format('%06o\0 ', checksum))

        ByteArrayOutputStream out = new ByteArrayOutputStream()
        new GZIPOutputStream(out).withCloseable { GZIPOutputStream gzip ->
            gzip.write(header)
            gzip.write(content)
            int padding = (512 - (content.length % 512)) % 512
            if (padding > 0) {
                gzip.write(new byte[padding])
            }
            gzip.write(new byte[1024])
        }
        out.toByteArray()
    }

    private static void writeAscii(byte[] target, int offset, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII)
        System.arraycopy(bytes, 0, target, offset, bytes.length)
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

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
package grails.init

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir
import uk.org.webcompere.systemstubs.properties.SystemProperties

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class GrailsUpdaterSpec extends Specification {

    private static final String VERSION = '7.0.0'
    private static final byte[] JAR_CONTENT = ('wrapper jar content ' * 1000).getBytes(StandardCharsets.UTF_8)

    @TempDir
    Path grailsHome

    @AutoCleanup
    ServerSocket repository = new ServerSocket(0, 10, InetAddress.loopbackAddress)

    @AutoCleanup
    ServerSocket unreachable = new ServerSocket(0, 10, InetAddress.loopbackAddress)

    def "a wrapper jar that is downloaded completely is installed"() {
        given:
        serve(JAR_CONTENT.length)

        when:
        boolean updated = update()

        then:
        updated
        installedJar().toFile().bytes == JAR_CONTENT
    }

    def "a wrapper jar whose download ends early is not installed"() {
        given:
        serve(JAR_CONTENT.length.intdiv(4))

        when:
        boolean updated = update()

        then:
        !updated
        !Files.exists(installedJar())
    }

    private boolean update() {
        boolean updated = false
        // the default repositories are consulted after the overridden one; a closed local port keeps them off the network
        int closedPort = unreachable.localPort
        unreachable.close()
        new SystemProperties(
                'grails.repo.url', "http://127.0.0.1:${repository.localPort}".toString(),
                'https.proxyHost', '127.0.0.1',
                'https.proxyPort', closedPort as String
        ).execute {
            GrailsVersion version = new GrailsVersion(VERSION)
            updated = new GrailsUpdater([version.releaseType] as LinkedHashSet<GrailsReleaseType>, version, grailsHome.toString()).update()
        }
        updated
    }

    private Path installedJar() {
        grailsHome.resolve("wrapper/${VERSION}/grails-cli-${VERSION}-all.jar")
    }

    /**
     * Answers every request with a Content-Length of the whole jar, sends the given number of bytes and closes the connection.
     */
    private void serve(int bytesToSend) {
        Thread.startDaemon {
            while (!repository.closed) {
                try (Socket socket = repository.accept()) {
                    BufferedReader request = new BufferedReader(new InputStreamReader(socket.inputStream, StandardCharsets.ISO_8859_1))
                    while (request.readLine()) {
                        // skip the request line and headers
                    }
                    OutputStream response = socket.outputStream
                    response.write("HTTP/1.1 200 OK\r\nContent-Type: application/java-archive\r\nContent-Length: ${JAR_CONTENT.length}\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1))
                    response.write(JAR_CONTENT, 0, bytesToSend)
                    response.flush()
                } catch (IOException ignored) {
                    // the server socket was closed, or the client went away
                }
            }
        }
    }
}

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

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ThreadLocalRandom

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir
import uk.org.webcompere.systemstubs.properties.SystemProperties
import uk.org.webcompere.systemstubs.stream.SystemErr

import org.apache.grails.version.GrailsReleaseType
import org.apache.grails.version.GrailsVersion

class GrailsUpdaterDownloadSpec extends Specification {

    private static final byte[] JAR_CONTENT = ('wrapper jar content ' * 1000).getBytes(StandardCharsets.UTF_8)
    private static final byte[] LOCAL_JAR_CONTENT = ('local wrapper jar content ' * 1000).getBytes(StandardCharsets.UTF_8)

    private static final String HOST = '127.0.0.1'

    @TempDir
    Path grailsHome

    @TempDir
    Path localRepository

    @AutoCleanup
    ServerSocket repository = new ServerSocket(0, 10, InetAddress.getByName(HOST))

    @AutoCleanup
    ServerSocket proxy = new ServerSocket(0, 10, InetAddress.getByName(HOST))

    /**
     * A version of its own for every feature, so the downloads another wrapper or test run leaves in the shared
     * temporary directory are not taken for the downloads of this one.
     */
    String version = "8.0.${ThreadLocalRandom.current().nextInt(1_000_000, Integer.MAX_VALUE)}"

    String errors

    Set<String> downloadsBefore

    def setup() {
        downloadsBefore = downloadsInTempDirectory()
        refuseConnections()
    }

    def "a wrapper jar that is downloaded completely is installed (Content-Length announced: #announceLength)"() {
        given:
        serve(JAR_CONTENT.length, announceLength)

        when:
        boolean updated = update()

        then:
        updated
        installedJar().toFile().bytes == JAR_CONTENT
        downloadsInTempDirectory() == downloadsBefore

        where:
        announceLength << [true, false]
    }

    def "a wrapper jar whose download ends early is not installed"() {
        given:
        serve(JAR_CONTENT.length.intdiv(4))

        when:
        boolean updated = update()

        then:
        !updated
        !Files.exists(installedJar())
        newUpdater().needsUpdating()
        downloadsInTempDirectory() == downloadsBefore
        errors.contains("There was an error downloading the wrapper jar from [${repositoryUrl()}/org/apache/grails/grails-cli]")
        incompleteDownloadReported()
    }

    def "a wrapper jar whose download ends early is downloaded from the next repository"() {
        given:
        serve(JAR_CONTENT.length.intdiv(4))
        publishToLocalRepository()

        when:
        boolean updated = update("${repositoryUrl()};${localRepository}")

        then:
        updated
        installedJar().toFile().bytes == LOCAL_JAR_CONTENT
        downloadsInTempDirectory() == downloadsBefore
        errors.contains("There was an error downloading the wrapper jar from [${repositoryUrl()}/org/apache/grails/grails-cli]")
        incompleteDownloadReported()
    }

    def "a wrapper jar in a local repository is installed"() {
        given:
        publishToLocalRepository()

        when:
        boolean updated = update(localRepository.toString())

        then:
        updated
        installedJar().toFile().bytes == LOCAL_JAR_CONTENT
    }

    /**
     * Whether the download that ended early was reported: by the updater, which compares the size it received with the
     * announced one, or by the JDK, which on newer versions (25 for one) fails the read of a response that ends before
     * its Content-Length, so the updater never gets to compare the sizes.
     */
    private boolean incompleteDownloadReported() {
        errors.contains("java.io.IOException: Download size mismatch for the Grails wrapper jar: received ${JAR_CONTENT.length.intdiv(4)} of ${JAR_CONTENT.length} bytes") ||
                errors.contains('java.io.IOException: Premature EOF')
    }

    private void publishToLocalRepository() {
        Path jar = localRepository.resolve("org/apache/grails/grails-cli/${version}/grails-cli-${version}-all.jar")
        Files.createDirectories(jar.parent)
        Files.write(jar, LOCAL_JAR_CONTENT)
    }

    /**
     * A remote repository has to be an HTTPS one, so the test repository is addressed over HTTPS and
     * {@link #openConnection(URL)} answers it over plain HTTP.
     */
    private String repositoryUrl() {
        "https://${HOST}:${repository.localPort}"
    }

    private HttpURLConnection openConnection(URL url) {
        URL target = url.host == HOST && url.port == repository.localPort ? new URL('http', url.host, url.port, url.file) : url
        target.openConnection() as HttpURLConnection
    }

    private boolean update(String repositoryUrls = repositoryUrl()) {
        boolean updated = false
        SystemErr systemErr = new SystemErr()
        systemErr.execute {
            // the default repositories are consulted after the overridden one; a proxy that refuses every connection,
            // and that only the test repository bypasses, keeps them off the network
            new SystemProperties(
                    'grails.repo.url', repositoryUrls,
                    'https.proxyHost', HOST,
                    'https.proxyPort', proxy.localPort as String,
                    'http.nonProxyHosts', HOST
            ).execute {
                GrailsUpdater updater = newUpdater()
                updater.wrapperJarConnectionFactory = { URL url -> openConnection(url) }
                updated = updater.update()
            }
        }
        errors = systemErr.text
        updated
    }

    /**
     * An updater as the next run of the wrapper creates it: the installed versions are read from the wrapper home.
     */
    private GrailsUpdater newUpdater() {
        GrailsVersion grailsVersion = GrailsVersion.parseStrict(version)
        new GrailsUpdater([grailsVersion.releaseType] as LinkedHashSet<GrailsReleaseType>, grailsVersion, grailsHome.toString())
    }

    private Path installedJar() {
        grailsHome.resolve("wrapper/${version}/grails-cli-${version}-all.jar")
    }

    /**
     * The files the updater has downloaded for the version of this feature to the temporary directory of the JVM and
     * neither installed nor deleted.
     */
    private Set<String> downloadsInTempDirectory() {
        new File(System.getProperty('java.io.tmpdir')).list().findAll { it.startsWith("grails-cli-${version}-all") } as Set<String>
    }

    /**
     * Closes every connection to the proxy as soon as it is accepted. The port stays bound, so nothing else can listen on it.
     */
    private void refuseConnections() {
        Thread.startDaemon {
            while (!proxy.closed) {
                try {
                    proxy.accept().close()
                } catch (IOException ignored) {
                    // the server socket was closed
                }
            }
        }
    }

    /**
     * Answers every request, with a Content-Length of the whole jar if it is announced, sends the given number of bytes
     * and closes the connection, which ends a response without a Content-Length.
     */
    private void serve(int bytesToSend, boolean announceLength = true) {
        Thread.startDaemon {
            while (!repository.closed) {
                try (Socket socket = repository.accept()) {
                    BufferedReader request = new BufferedReader(new InputStreamReader(socket.inputStream, StandardCharsets.ISO_8859_1))
                    while (request.readLine()) {
                        // skip the request line and headers
                    }
                    OutputStream response = socket.outputStream
                    String contentLength = announceLength ? "Content-Length: ${JAR_CONTENT.length}\r\n" : ''
                    response.write("HTTP/1.1 200 OK\r\nContent-Type: application/java-archive\r\n${contentLength}Connection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1))
                    response.write(JAR_CONTENT, 0, bytesToSend)
                    response.flush()
                } catch (IOException ignored) {
                    // the server socket was closed, or the client went away
                }
            }
        }
    }
}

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

import java.util.concurrent.TimeUnit

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll
import uk.org.webcompere.systemstubs.SystemStubs

/**
 * A download of the command line that ends before the end of the jar: nothing of it is installed, and the next
 * repository is asked. The wrapper runs in a JVM of its own, as {@code grailsw} runs it, and the remote
 * repositories are behind a proxy that answers for them, so nothing is asked of the network.
 */
class GrailsUpdaterDownloadSpec extends Specification {

    private static final String VERSION = '9.0.0'
    private static final String JAR = "org/apache/grails/grails-cli/${VERSION}/grails-cli-${VERSION}-all.jar"
    private static final String CENTRAL = 'https://repo1.maven.org/maven2/org/apache/grails/grails-cli'
    private static final String STARTED = "${CliJars.STARTED}help"
    private static final String ASF = 'https://repository.apache.org/content/groups/public/org/apache/grails/grails-cli'

    @TempDir
    File dir

    @AutoCleanup
    RepositoryProxy proxy

    File home
    File central
    File asf
    Process process

    void setup() {
        home = new File(dir, 'home')
        home.mkdirs()
        central = new File(dir, 'central')
        central.mkdirs()
        asf = new File(dir, 'asf')
        asf.mkdirs()
        proxy = new RepositoryProxy(dir).serve(RepositoryProxy.CENTRAL, central).serve(RepositoryProxy.ASF, asf)
    }

    void cleanup() {
        process?.destroyForcibly()?.waitFor()
    }

    def "a wrapper jar that is downloaded completely is installed"() {
        given:
        publish(central, 'the jar of Maven Central')

        when:
        Map result = runWrapper()

        then:
        result.status == 0
        result.out.readLines() == [STARTED]
        CliJars.marker(installedJar()) == 'the jar of Maven Central'
        versionDirectory().list() == [installedJar().name]
        proxy.requestedHosts.every { String host -> host == RepositoryProxy.CENTRAL }
    }

    @Unroll
    def "a wrapper jar whose download ends early is not installed (#ending)"() {
        given: 'Maven Central sends the length of the jar and half of it, and the ASF repository does not have it'
        long length = publish(central, 'the jar of Maven Central').length()
        cutOff(RepositoryProxy.CENTRAL, tlsFails)

        when:
        Map result = runWrapper()

        then: 'both repositories were asked, and the one whose download ended early is named with why'
        result.status == 1
        result.out.empty
        result.err.contains('Unable to execute Grails Wrapper: Could not find the Grails CLI in any repository:')
        result.err.contains("  [${CENTRAL}]: ${cutOffAfter(length)}")
        result.err.contains("  [${ASF}]: HTTP 404 for ")
        result.err.contains("The Grails CLI could not be taken from the repository [${CENTRAL}]: ${cutOffAfter(length)}")
        proxy.requests == ["${RepositoryProxy.CENTRAL} ${JAR}".toString(), "${RepositoryProxy.ASF} ${JAR}".toString()]

        and: 'neither the jar nor the file it was downloaded to is in the home, and the next run downloads again'
        new File(home, 'wrapper').list().length == 0
        needsUpdating()

        where:
        ending                | tlsFails
        'the connection ends' | false
        'its TLS fails'       | true
    }

    @Unroll
    def "a wrapper jar whose download ends early is downloaded from the next repository (#ending)"() {
        given: 'Maven Central sends the length of the jar and half of it, and the ASF repository has the jar'
        long length = publish(central, 'the jar of Maven Central').length()
        CliJars.writeChecksums(publish(asf, 'the jar of the ASF repository'), ['sha1'])
        cutOff(RepositoryProxy.CENTRAL, tlsFails)

        when:
        Map result = runWrapper()

        then: 'the jar of the next repository is installed, and nothing is left of the download that ended early'
        result.status == 0
        result.out.readLines() == [STARTED]
        CliJars.marker(installedJar()) == 'the jar of the ASF repository'
        versionDirectory().list() == [installedJar().name]

        and: 'the repository whose download ended early is named in one line, without a stack trace'
        result.err.readLines().findAll { String said -> said.contains(CENTRAL) } ==
                ["The Grails CLI could not be taken from the repository [${CENTRAL}]: ${cutOffAfter(length)}".toString()]
        !result.err.contains('\tat ')

        and: 'the checksum files of Maven Central were not asked for: its download did not come to its end'
        proxy.requests.findAll { String request -> request.startsWith(RepositoryProxy.CENTRAL) } == ["${RepositoryProxy.CENTRAL} ${JAR}".toString()]

        where:
        ending                | tlsFails
        'the connection ends' | false
        'its TLS fails'       | true
    }

    def "a wrapper jar whose download from a named repository ends early is downloaded from the next named repository"() {
        given: 'a remote repository that was named sends half of the jar, and a directory named after it has the jar'
        long length = publish(central, 'the jar of the remote repository').length()
        cutOff(RepositoryProxy.CENTRAL, false)
        File local = new File(dir, 'local')
        publish(local, 'the jar of the local repository')

        when:
        Map result = runWrapper(['https://repo1.maven.org/maven2', local.path])

        then:
        result.status == 0
        result.out.readLines() == [STARTED]
        CliJars.marker(installedJar()) == 'the jar of the local repository'
        versionDirectory().list() == [installedJar().name]
        result.err.contains("The Grails CLI could not be taken from the repository [${CENTRAL}]: ${cutOffAfter(length)}")
        proxy.requests == ["${RepositoryProxy.CENTRAL} ${JAR}".toString()]
    }

    def "a wrapper jar in a local repository is installed"() {
        given:
        File local = new File(dir, 'local')
        publish(local, 'the jar of the local repository')

        when:
        Map result = runWrapper([local.path])

        then:
        result.status == 0
        result.out.readLines() == [STARTED]
        CliJars.marker(installedJar()) == 'the jar of the local repository'
        proxy.requestedHosts.empty
    }

    def "a download that takes a while says how far it got and how fast, on standard error"() {
        given: 'Maven Central sends half of the jar at once and the rest after a pause'
        publish(central, 'the jar of Maven Central', padding())
        proxy.slow(RepositoryProxy.CENTRAL, JAR)

        when:
        Map result = runWrapper()

        then: 'standard output has what the command line writes, and nothing else'
        result.status == 0
        result.out.readLines() == [STARTED]
        CliJars.marker(installedJar()) == 'the jar of Maven Central'

        and: 'the progress is the share of the jar that arrived and the speed, on a line that each report writes over'
        (result.err =~ /\r\.\.\. +\d{1,3}% \(\d+[.,]\d\d (KiB|MiB)\/s\)/).find()
    }

    def "a download whose length the repository does not say ends with the connection, and the progress is the size that arrived"() {
        given: 'Maven Central sends the jar without its length'
        long length = publish(central, 'the jar of Maven Central', padding()).length()
        proxy.withoutLength(RepositoryProxy.CENTRAL, JAR)

        when:
        Map result = runWrapper()

        then:
        result.status == 0
        result.out.readLines() == [STARTED]
        CliJars.marker(installedJar()) == 'the jar of Maven Central'
        versionDirectory().list() == [installedJar().name]

        and: 'the last report is the size of the whole jar, since no share of it can be told'
        result.err.contains("\r... ${String.format('%.2f KiB', (length / 1024) as double)}\n")
        proxy.requestedHosts.every { String host -> host == RepositoryProxy.CENTRAL }
    }

    def "a download whose length the repository does not say and that breaks off is passed over, and the next repository is asked"() {
        given: 'Maven Central sends half of the jar without its length and then breaks its TLS, and the ASF repository has the jar'
        publish(central, 'the jar of Maven Central', padding())
        proxy.withoutLength(RepositoryProxy.CENTRAL, JAR).breakTls(RepositoryProxy.CENTRAL, JAR)
        CliJars.writeChecksums(publish(asf, 'the jar of the ASF repository'), ['sha1'])

        when:
        Map result = runWrapper()

        then: 'the jar of the next repository is installed, and nothing is left of the download that broke off'
        result.status == 0
        result.out.readLines() == [STARTED]
        CliJars.marker(installedJar()) == 'the jar of the ASF repository'
        versionDirectory().list() == [installedJar().name]

        and: 'the repository whose download broke off is named in a line of its own, after the progress, with what broke and without a stack trace'
        List<String> named = result.err.readLines().findAll { String said -> said.contains(CENTRAL) }
        named.size() == 1
        named[0].startsWith("The Grails CLI could not be taken from the repository [${CENTRAL}]: the download failed: SSLException: ")
        !result.err.contains('\tat ')
    }

    /**
     * What is said of a download that ended early, whichever layer found the end: the wrapper, which compares the
     * size it received with the announced one, the HTTP stream of the JDK, or TLS.
     */
    private static String cutOffAfter(long length) {
        "the download failed: IOException: it was cut off after ${length.intdiv(2)} of ${length} bytes"
    }

    private void cutOff(String host, boolean tlsFails) {
        if (tlsFails) {
            proxy.breakTls(host, JAR)
        } else {
            proxy.cutOff(host, JAR)
        }
    }

    private static File publish(File repository, String marker, byte[] padding = null) {
        File jar = new File(repository, JAR)
        jar.parentFile.mkdirs()
        jar.bytes = CliJars.jar(marker, padding)
        jar
    }

    // bytes that make a jar some KiB large, so that what is said of its download is said in KiB
    private static byte[] padding() {
        byte[] padding = new byte[64 * 1024]
        new Random(16348).nextBytes(padding)
        padding
    }

    private File versionDirectory() {
        new File(home, "wrapper/${VERSION}")
    }

    private File installedJar() {
        new File(versionDirectory(), "grails-cli-${VERSION}-all.jar")
    }

    /**
     * Whether the next run of the wrapper, which reads the installed versions from the wrapper home, downloads.
     */
    private boolean needsUpdating() {
        boolean needsUpdating = false
        SystemStubs.withEnvironmentVariable('GRAILS_WRAPPER_HOME', home.path).execute {
            needsUpdating = new GrailsUpdater(new LinkedHashSet<>([GrailsReleaseType.RELEASE]), new GrailsVersion(VERSION)).needsUpdating()
        }
        needsUpdating
    }

    /**
     * Runs the wrapper in a JVM of its own, as {@code grailsw} does, in a directory that is no project, with the
     * given repositories as the ones the user named and the proxy for the remote repositories.
     *
     * @return status, and what was written to out and err
     */
    private Map runWrapper(List<String> named = []) {
        File workingDirectory = new File(dir, 'working')
        workingDirectory.mkdirs()
        File out = new File(dir, 'out.txt')
        File err = new File(dir, 'err.txt')
        List<String> command = [new File(System.getProperty('java.home'), 'bin/java').path]
        command.addAll(StartedJvmCoverage.jvmArguments())
        command.addAll(proxy.systemProperties.collect { String name, String value -> "-D${name}=${value}".toString() })
        command.add("-Duser.home=${new File(dir, 'user').path}".toString())
        command.addAll(['-cp', new File(GrailsUpdater.protectionDomain.codeSource.location.toURI()).path, 'grails.init.Start', 'help'])
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(workingDirectory)
                .redirectOutput(out)
                .redirectError(err)
        ['GRAILS_REPO_URL', 'PREFERRED_GRAILS_VERSION', 'GRAILS_WRAPPER_ALLOWED_TYPES', 'JAVA_TOOL_OPTIONS'].each { String name ->
            builder.environment().remove(name)
        }
        builder.environment().put('GRAILS_WRAPPER_HOME', home.path)
        builder.environment().put('PREFERRED_GRAILS_VERSION', VERSION)
        if (named) {
            builder.environment().put('GRAILS_REPO_URL', named.join(';'))
        }
        process = builder.start()
        assert process.waitFor(5, TimeUnit.MINUTES)
        [status: process.exitValue(), out: out.text, err: err.text]
    }
}

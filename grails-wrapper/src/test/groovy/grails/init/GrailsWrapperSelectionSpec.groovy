/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package grails.init

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

import javax.tools.ToolProvider

import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * Which build of the Grails CLI the wrapper runs, observed as its users observe it: the wrapper jar is started in a
 * JVM of its own, with the environment variables, the system properties and the working directory a user gives it,
 * against a local repository and a wrapper home of the spec's making. The CLI it starts is a stand-in that prints
 * which build it is.
 */
class GrailsWrapperSelectionSpec extends Specification {

    private static final String HOST = '127.0.0.1'

    private static final String CLI_CLASS = 'org.apache.grails.cli.DelegatingShellApplication'

    private static final List<String> ALL_TYPES = ['RELEASE', 'RC', 'MILESTONE', 'SNAPSHOT']

    /**
     * Versions across several major, minor and patch versions, of every release type, in no particular order.
     */
    private static final List<String> MIXED = [
            '7.0.0-RC1', '6.2.0', '7.0.0-M1', '7.0.2', '7.0.0', '7.1.0-SNAPSHOT', '7.0.1-SNAPSHOT', '7.1.0-M2',
            '8.0.0-SNAPSHOT', '7.1.0-RC1', '8.0.0-M1',
    ]

    @Shared
    @TempDir
    Path shared

    @Shared
    Path cliClasses

    @TempDir
    Path work

    @AutoCleanup
    ServerSocket proxy = new ServerSocket(0, 10, InetAddress.getByName(HOST))

    Path home

    Path repository

    Path project

    def setupSpec() {
        cliClasses = compileCli()
    }

    def setup() {
        home = Files.createDirectories(work.resolve('home'))
        repository = Files.createDirectories(work.resolve('repository'))
        project = Files.createDirectories(work.resolve('project'))
        refuseConnections()
    }

    @Unroll
    def "with GRAILS_WRAPPER_ALLOWED_TYPES=#allowedTypes the newest published version of those types is run: #expected"(String allowedTypes, String expected) {
        given:
        publish(MIXED)

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: allowedTypes])

        then:
        run.ran(expected)

        where:
        allowedTypes                     || expected
        'RELEASE'                        || 'repository 7.0.2'
        'RC'                             || 'repository 7.1.0-RC1'
        'MILESTONE'                      || 'repository 8.0.0-M1'
        'SNAPSHOT'                       || 'repository 8.0.0-20260102.000000-2'
        'RELEASE,RC'                     || 'repository 7.1.0-RC1'
        'RELEASE,RC,MILESTONE'           || 'repository 8.0.0-M1'
        'RELEASE,RC,MILESTONE,SNAPSHOT'  || 'repository 8.0.0-M1'
        'SNAPSHOT,RC'                    || 'repository 8.0.0-20260102.000000-2'
        'SNAPSHOT, MILESTONE'            || 'repository 8.0.0-M1'
        ' RELEASE '                      || 'repository 7.0.2'
    }

    @Unroll
    def "a wrapper of version #wrapperVersion, without GRAILS_WRAPPER_ALLOWED_TYPES, runs the newest published version it allows: #expected"(String wrapperVersion, String expected) {
        given:
        publish(MIXED)

        when:
        Run run = wrapper(wrapperVersion: wrapperVersion)

        then:
        run.ran(expected)

        where:
        wrapperVersion   || expected
        '9.0.0'          || 'repository 7.0.2'
        '9.0.0-RC2'      || 'repository 7.1.0-RC1'
        '9.0.0-M3'       || 'repository 8.0.0-M1'
        '9.0.0-SNAPSHOT' || 'repository 8.0.0-M1'
        null             || 'repository 8.0.0-20260102.000000-2'
    }

    @Unroll
    def "among versions with the same numbers, #allowedTypes selects #expected"(String allowedTypes, String expected) {
        given:
        publish(['7.1.0-M2', '7.1.0-SNAPSHOT', '7.1.0-RC1', '7.1.0-RC10', '7.1.0-RC9', '7.0.9'])

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: allowedTypes])

        then:
        run.ran(expected)

        where:
        allowedTypes                    || expected
        'RELEASE,RC,MILESTONE,SNAPSHOT' || 'repository 7.1.0-RC10'
        'SNAPSHOT,RC'                   || 'repository 7.1.0-RC10'
        'SNAPSHOT,MILESTONE'            || 'repository 7.1.0-M2'
        'SNAPSHOT'                      || 'repository 7.1.0-20260102.000000-2'
        'RELEASE'                       || 'repository 7.0.9'
    }

    def "a version written without a hyphen before its qualifier is a version of that release type"() {
        given:
        publish(['7.0.0', '7.1.0RC1'])

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE,RC'])

        then:
        run.ran('repository 7.1.0RC1')
    }

    @Unroll
    def "a version the wrapper cannot read in the repository metadata stops it: #version"(String version) {
        given:
        publish(['7.0.0', version])

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE'])

        then:
        run.exitCode == 1
        run.output.contains('Unable to fetch latest Grails CLI from [')
        !run.output.contains('Fake Grails CLI')

        where:
        version << ['7.0.0.RC1', '7.0.0-rc1', '7.0.0-RC', '7.0', '7.0.0-Final', '7.0.0-RC1-SNAPSHOT']
    }

    def "the version in gradle.properties is run, whatever is newer"() {
        given:
        publish(MIXED)
        write(project.resolve('gradle.properties'), 'grailsVersion=7.0.0-RC1\n')

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [PREFERRED_GRAILS_VERSION: '7.0.2'])

        then:
        run.ran('repository 7.0.0-RC1')
    }

    def "outside a project the version in PREFERRED_GRAILS_VERSION is run"() {
        given:
        publish(MIXED)

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [PREFERRED_GRAILS_VERSION: ' 7.0.0-M1 '])

        then:
        run.ran('repository 7.0.0-M1')
    }

    @Unroll
    def "the version #version in gradle.properties is read the way the wrapper always read it"(String version, String expected) {
        given:
        publish([version])
        write(project.resolve('gradle.properties'), "grailsVersion=${version}\n")

        when:
        Run run = wrapper(wrapperVersion: '9.0.0')

        then:
        run.ran(expected)
        Files.exists(home.resolve("wrapper/${version}/grails-cli-${version}-all.jar"))

        where:
        version    || expected
        '7.0.0'    || 'repository 7.0.0'
        '7.0.0RC1' || 'repository 7.0.0RC1'
        '7.0.0M2'  || 'repository 7.0.0M2'
        '7.0.0-'   || 'repository 7.0.0-'
    }

    @Unroll
    def "a version the wrapper cannot read in gradle.properties stops it: #version"(String version) {
        given:
        write(project.resolve('gradle.properties'), "grailsVersion=${version}\n")

        when:
        Run run = wrapper(wrapperVersion: '9.0.0')

        then:
        run.exitCode == 1
        run.output.contains("An invalid Grails Version [${version}] was specified in gradle.properties")

        where:
        version << ['7.0', '7.0.0.RC1', '7.0.0-rc1', '7.0.0-RC', '7.0.0-Final', 'v7.0.0', '7.0.0-RC1-SNAPSHOT']
    }

    def "an installed version that is asked for is run without updating"() {
        given:
        install('7.0.0-RC1', '7.0.2')
        write(project.resolve('gradle.properties'), 'grailsVersion=7.0.0-RC1\n')

        when:
        Run run = wrapper(wrapperVersion: '9.0.0')

        then:
        run.ran('installed 7.0.0-RC1')
        !run.output.contains('Updating Grails wrapper')
    }

    def "an installed snapshot that is asked for is updated to the latest snapshot build, the last jar the metadata lists"() {
        given:
        install('7.1.0-SNAPSHOT')
        publish(['7.1.0-SNAPSHOT'])
        write(project.resolve('gradle.properties'), 'grailsVersion=7.1.0-SNAPSHOT\n')

        when:
        Run run = wrapper(wrapperVersion: '9.0.0')

        then:
        run.ran('repository 7.1.0-20260102.000000-2')
        run.output.contains('Updated wrapper to version: 7.1.0-SNAPSHOT')
    }

    def "a snapshot whose metadata lists no snapshot jar is taken from the jar named after its version"() {
        given:
        publish(['7.1.0-SNAPSHOT'], false)
        write(project.resolve('gradle.properties'), 'grailsVersion=7.1.0-SNAPSHOT\n')

        when:
        Run run = wrapper(wrapperVersion: '9.0.0')

        then:
        run.ran('repository 7.1.0-SNAPSHOT')
    }

    @Unroll
    def "with #installed installed and GRAILS_WRAPPER_ALLOWED_TYPES=#allowedTypes, the installed #expected is run"(List<String> installed, String allowedTypes, String expected) {
        given:
        install(*installed)

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: allowedTypes])

        then:
        run.ran("installed ${expected}")
        !run.output.contains('Updating Grails wrapper')

        where:
        installed                                          | allowedTypes                    || expected
        ['7.0.2']                                          | 'RELEASE'                       || '7.0.2'
        ['7.0.0', '7.0.10', '7.0.9']                       | 'RELEASE'                       || '7.0.0'
        ['7.0.0', '7.0.5', '7.0.5-RC1', '8.0.0-M1']        | 'RELEASE,RC,MILESTONE,SNAPSHOT' || '7.0.0'
        ['8.0.0', '7.0.0-RC1', '9.0.0-M1']                 | 'RELEASE,RC,MILESTONE,SNAPSHOT' || '7.0.0-RC1'
        ['7.0.0-RC2', '7.0.0-RC1', '7.1.0-M1', '7.0.0']    | 'RC,MILESTONE'                  || '7.0.0-RC1'
        ['7.1.0-SNAPSHOT', '7.0.0-SNAPSHOT', '7.0.0']      | 'SNAPSHOT'                      || '7.0.0-SNAPSHOT'
        ['7.1.0-SNAPSHOT', '7.1.0-RC1', '7.1.0-M1']        | 'RELEASE,RC,MILESTONE,SNAPSHOT' || '7.1.0-SNAPSHOT'
        ['7.0.0-M1', '7.0.0-M3', '7.0.0-M2']               | 'MILESTONE'                     || '7.0.0-M1'
    }

    def "a wrapper home without an installed version of the allowed types is updated"() {
        given:
        install('7.0.0-RC1')
        publish(MIXED)

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE'])

        then:
        run.ran('repository 7.0.2')
        run.output.contains('Updated wrapper to version: 7.0.2')
    }

    def "update-wrapper updates to the newest published version and passes the other arguments on"() {
        given:
        install('7.0.0')
        publish(MIXED)

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE'], args: ['update-wrapper', '--version'])

        then:
        run.ran('repository 7.0.2 --version')
    }

    def "an installed directory that is not a version stops the wrapper"() {
        given:
        install('7.0.0')
        Files.createDirectories(home.resolve('wrapper/not-a-version'))

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE'])

        then:
        run.exitCode == 1
        run.output.contains('Grails Version [not-a-version] at [')
    }

    @Unroll
    def "a qualifier after a dot, in #version, is not a version the wrapper reads in gradle.properties"(String version, String qualifier) {
        given:
        write(project.resolve('gradle.properties'), "grailsVersion=${version}\n")

        when:
        Run run = wrapper(wrapperVersion: '9.0.0')

        then:
        run.exitCode == 1
        run.output.contains("An invalid Grails Version [${version}] was specified in gradle.properties")
        run.output.contains("java.lang.IllegalArgumentException: Invalid Candidate Version: ${qualifier}")

        where:
        version          || qualifier
        '7.0.0.M1'       || '.M1'
        '7.0.0.SNAPSHOT' || '.SNAPSHOT'
    }

    @Unroll
    def "a qualifier after a dot, in #version, is not a version the wrapper reads in PREFERRED_GRAILS_VERSION"(String version, String qualifier) {
        given:
        publish(['7.0.0'])

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [PREFERRED_GRAILS_VERSION: version])

        then:
        run.exitCode == 1
        run.output.contains("An invalid Grails Version [${version}] was specified in PREFERRED_GRAILS_VERSION")
        run.output.contains("java.lang.IllegalArgumentException: Invalid Candidate Version: ${qualifier}")

        where:
        version          || qualifier
        '7.0.0.M1'       || '.M1'
        '7.0.0.SNAPSHOT' || '.SNAPSHOT'
    }

    @Unroll
    def "a qualifier after a dot, in #version, is not a version the wrapper reads in the repository metadata"(String version, String qualifier) {
        given:
        publish(['7.0.0', version])

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE'])

        then:
        run.exitCode == 1
        run.output.contains('Unable to fetch latest Grails CLI from [')
        run.output.contains("java.lang.IllegalStateException: Failed to parse version '${version}' from maven repository.")
        run.output.contains("Caused by: java.lang.IllegalArgumentException: Invalid Candidate Version: ${qualifier}")
        !run.output.contains('Fake Grails CLI')

        where:
        version          || qualifier
        '7.0.0.M1'       || '.M1'
        '7.0.0.SNAPSHOT' || '.SNAPSHOT'
    }

    @Unroll
    def "a qualifier after a dot, in #version, is not a version the wrapper reads in the wrapper home"(String version) {
        given:
        install('7.0.0')
        Files.createDirectories(home.resolve("wrapper/${version}"))

        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE'])

        then:
        run.exitCode == 1
        run.output.contains("Grails Version [${version}] at [")
        run.output.contains('is not a valid Grails version.')
        !run.output.contains('Fake Grails CLI')

        where:
        version << ['7.0.0.M1', '7.0.0.SNAPSHOT']
    }

    def "an unknown release type in GRAILS_WRAPPER_ALLOWED_TYPES stops the wrapper"() {
        when:
        Run run = wrapper(wrapperVersion: '9.0.0', env: [GRAILS_WRAPPER_ALLOWED_TYPES: 'RELEASE,FINAL'])

        then:
        run.exitCode == 1
        run.output.contains('Invalid Value in GRAILS_WRAPPER_ALLOWED_TYPES: FINAL')
    }

    /**
     * Starts the wrapper jar, with the Implementation-Version of its manifest set to the given wrapper version, or
     * removed for a wrapper that is not a released one.
     */
    private Run wrapper(Map<String, Object> options) {
        Path jar = wrapperJar(options.wrapperVersion as String)
        String java = Path.of(System.getProperty('java.home'), 'bin', 'java').toString()
        List<String> command = [
                java, '-cp', jar.toString(),
                "-Dgrails.repo.url=${repository}".toString(),
                "-Duser.home=${work.resolve('user-home')}".toString(),
                // the default repositories are consulted after the local one; a proxy that refuses every connection
                // keeps them off the network
                "-Dhttps.proxyHost=${HOST}".toString(),
                "-Dhttps.proxyPort=${proxy.localPort}".toString(),
                'grails.init.Start',
        ] + ((options.args ?: []) as List<String>)
        ProcessBuilder builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
        Map<String, String> environment = builder.environment()
        ['GRAILS_WRAPPER_ALLOWED_TYPES', 'PREFERRED_GRAILS_VERSION', 'GRAILS_REPO_URL', 'GRAILS_WRAPPER_HOME'].each { environment.remove(it) }
        environment.put('GRAILS_WRAPPER_HOME', home.toString())
        environment.putAll((options.env ?: [:]) as Map<String, String>)
        // the output goes to a file, so that a wrapper that never ends cannot block reading it past the timeout
        Path output = Files.createTempFile(work, 'wrapper-output-', '.txt')
        builder.redirectOutput(output.toFile())
        Process process = builder.start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(30, TimeUnit.SECONDS)
            throw new AssertionError("the wrapper did not finish within 60 seconds and was stopped; its output was:\n${Files.readString(output, StandardCharsets.UTF_8)}" as Object)
        }
        new Run(process.exitValue(), Files.readString(output, StandardCharsets.UTF_8))
    }

    private Path wrapperJar(String implementationVersion) {
        Path built = Path.of(System.getProperty('grailsWrapperJar'))
        Path jar = work.resolve("grails-wrapper-${implementationVersion ?: 'development'}.jar")
        if (Files.exists(jar)) {
            return jar
        }
        new JarFile(built.toFile()).withCloseable { JarFile source ->
            Manifest manifest = new Manifest(source.manifest)
            if (implementationVersion) {
                manifest.mainAttributes.put(Attributes.Name.IMPLEMENTATION_VERSION, implementationVersion)
            } else {
                manifest.mainAttributes.remove(Attributes.Name.IMPLEMENTATION_VERSION)
            }
            new JarOutputStream(Files.newOutputStream(jar), manifest).withCloseable { JarOutputStream out ->
                source.entries().findAll { JarEntry entry -> entry.name != JarFile.MANIFEST_NAME }.each { JarEntry entry ->
                    out.putNextEntry(new JarEntry(entry.name))
                    if (!entry.directory) {
                        source.getInputStream(entry).withCloseable { InputStream input -> out << input }
                    }
                    out.closeEntry()
                }
            }
        }
        jar
    }

    /**
     * Publishes the versions to the local repository: the root metadata lists them in the given order, and every
     * version has a jar printing {@code repository <version>}. A snapshot also has metadata listing two snapshot
     * builds and a POM after them, each build with a jar of its own, or only the POM.
     */
    private void publish(List<String> versions, boolean snapshotBuilds = true) {
        Path artifact = Files.createDirectories(repository.resolve('org/apache/grails/grails-cli'))
        String versionElements = versions.collect { "<version>${it}</version>" }.join('')
        write(artifact.resolve('maven-metadata-local.xml'), '<?xml version="1.0" encoding="UTF-8"?><metadata>' +
                '<groupId>org.apache.grails</groupId><artifactId>grails-cli</artifactId>' +
                "<versioning><versions>${versionElements}</versions></versioning></metadata>")
        for (String version : versions) {
            Path versionDirectory = Files.createDirectories(artifact.resolve(version))
            cliJar(versionDirectory.resolve("grails-cli-${version}-all.jar"), "repository ${version}")
            if (version.endsWith('-SNAPSHOT')) {
                String base = version - '-SNAPSHOT'
                List<String> builds = snapshotBuilds ? ["${base}-20260101.000000-1", "${base}-20260102.000000-2"]*.toString() : []
                String snapshotVersions = builds.collect { String build ->
                    "<snapshotVersion><classifier>all</classifier><extension>jar</extension><value>${build}</value></snapshotVersion>"
                }.join('') + "<snapshotVersion><extension>pom</extension><value>${base}-20260103.000000-3</value></snapshotVersion>"
                write(versionDirectory.resolve('maven-metadata-local.xml'), '<?xml version="1.0" encoding="UTF-8"?><metadata>' +
                        "<version>${version}</version><versioning><snapshotVersions>${snapshotVersions}</snapshotVersions></versioning></metadata>")
                for (String build : builds) {
                    cliJar(versionDirectory.resolve("grails-cli-${build}-all.jar"), "repository ${build}")
                }
            }
        }
    }

    /**
     * Installs the versions in the wrapper home, each with a jar printing {@code installed <version>}.
     */
    private void install(String... versions) {
        for (String version : versions) {
            Path directory = Files.createDirectories(home.resolve("wrapper/${version}"))
            cliJar(directory.resolve("grails-cli-${version}-all.jar"), "installed ${version}")
        }
    }

    private void cliJar(Path jar, String build) {
        new JarOutputStream(Files.newOutputStream(jar)).withCloseable { JarOutputStream out ->
            String classFile = CLI_CLASS.replace('.', '/') + '.class'
            out.putNextEntry(new JarEntry(classFile))
            out.write(Files.readAllBytes(cliClasses.resolve(classFile)))
            out.closeEntry()
            out.putNextEntry(new JarEntry('fake-cli.txt'))
            out.write(build.getBytes(StandardCharsets.UTF_8))
            out.closeEntry()
        }
    }

    /**
     * Compiles a stand-in for the Grails CLI, which prints the build named in its jar and its arguments.
     */
    private Path compileCli() {
        Path sources = Files.createDirectories(shared.resolve('cli-sources/org/apache/grails/cli'))
        Path source = sources.resolve('DelegatingShellApplication.java')
        write(source, '''
            package org.apache.grails.cli;

            import java.io.InputStream;
            import java.nio.charset.StandardCharsets;

            public class DelegatingShellApplication {
                public static void main(String[] args) throws Exception {
                    try (InputStream in = DelegatingShellApplication.class.getResourceAsStream("/fake-cli.txt")) {
                        String build = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        System.out.println("Fake Grails CLI " + build + (args.length > 0 ? " " + String.join(" ", args) : ""));
                    }
                }
            }
        ''')
        Path classes = Files.createDirectories(shared.resolve('cli-classes'))
        int result = ToolProvider.systemJavaCompiler.run(null, null, null, '-d', classes.toString(), source.toString())
        assert result == 0: 'the stand-in for the Grails CLI did not compile'
        classes
    }

    private static void write(Path file, Object text) {
        Files.writeString(file, text.toString())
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

    static class Run {

        final int exitCode
        final String output

        Run(int exitCode, String output) {
            this.exitCode = exitCode
            this.output = output
        }

        boolean ran(String build) {
            assert exitCode == 0: output
            assert output.readLines().contains("Fake Grails CLI ${build}".toString()): output
            true
        }
    }
}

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
package org.apache.grails.core

import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir

import grails.config.Settings
import grails.util.Environment

/**
 * Verifies that an application turns off Groovy's lookup of custom metaclasses while it runs, unless
 * the class path has a custom metaclass or {@code grails.groovy.customMetaClassLookup} keeps the
 * lookup on, and turns it back on when it closes.
 *
 * <p>Each case runs in a JVM of its own, in a Groovy runtime loaded by a class loader that records
 * every custom metaclass Groovy asks it for (see {@link CustomMetaClassLookupProbe}), so the lookups
 * are counted where they happen and the switch, which belongs to the Groovy runtime, starts from
 * Groovy's default in every case. A custom metaclass is compiled into a directory only the cases
 * that want one add to that class path, so this JVM's class path, which every other spec shares,
 * never has one.</p>
 */
class CustomMetaClassLookupSpec extends Specification {

    private static final String CUSTOM_METACLASS = "groovy.runtime.metaclass.${CustomMetaClassLookupTarget.name}MetaClass"

    @Shared
    @TempDir
    File customMetaClassDirectory

    @TempDir
    File jarDirectory

    void setupSpec() {
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: customMetaClassDirectory))
        unit.addSource('CustomMetaClassLookupTargetMetaClass.groovy', """
            package groovy.runtime.metaclass.${CustomMetaClassLookupTarget.package.name}

            class CustomMetaClassLookupTargetMetaClass extends groovy.lang.DelegatingMetaClass {
                CustomMetaClassLookupTargetMetaClass(MetaClass delegate) {
                    super(delegate)
                }
            }
        """)
        unit.compile()
    }

    void 'an application turns the lookup off while it runs when the class path has no custom metaclass'() {
        when:
        Map<String, String> probe = probe('one')

        then: 'Groovy looked, as it does by default, until the application started'
        probe.lookupOffBefore == 'false'

        and: 'a metaclass created while the application runs is not looked up'
        probe.lookupOffWhileRunning == 'true'
        probe.targetLookedUp == 'false'
        probe.targetMetaClass == MetaClassImpl.name

        and: 'the lookup is back on once the application closes'
        probe.lookupOffAfterClose == 'false'
    }

    void 'a custom metaclass on the class path keeps the lookup on, and Groovy uses it'() {
        when:
        Map<String, String> probe = probe('one', [], [customMetaClassDirectory])

        then:
        probe.lookupOffWhileRunning == 'false'
        probe.targetLookedUp == 'true'
        probe.targetMetaClass == CUSTOM_METACLASS
        probe.lookupOffAfterClose == 'false'
    }

    void 'a custom metaclass in a jar with directory entries keeps the lookup on'() {
        given: 'a jar as Gradle and Maven build one'
        File jar = jarOfCustomMetaClass('with-directories.jar', true)

        when:
        Map<String, String> probe = probe('one', [], [jar])

        then:
        probe.lookupOffWhileRunning == 'false'
        probe.targetMetaClass == CUSTOM_METACLASS
    }

    void 'a custom metaclass in a jar without directory entries is not seen, and the setting keeps it'() {
        given:
        File jar = jarOfCustomMetaClass('without-directories.jar', false)

        when:
        Map<String, String> unseen = probe('one', [], [jar])
        Map<String, String> kept = probe('one', ["-D${Settings.GROOVY_CUSTOM_METACLASS_LOOKUP}=true"], [jar])

        then: 'the package cannot be found without its directory entry'
        unseen.lookupOffWhileRunning == 'true'
        unseen.targetMetaClass == MetaClassImpl.name

        and:
        kept.lookupOffWhileRunning == 'false'
        kept.targetMetaClass == CUSTOM_METACLASS
    }

    void 'grails.groovy.customMetaClassLookup set to true keeps the lookup on'() {
        when:
        Map<String, String> probe = probe('one', ["-D${Settings.GROOVY_CUSTOM_METACLASS_LOOKUP}=true"])

        then:
        probe.lookupOffWhileRunning == 'false'
        probe.targetLookedUp == 'true'
        probe.targetMetaClass == MetaClassImpl.name
    }

    void 'grails.groovy.customMetaClassLookup set to false turns the lookup off though the class path has a custom metaclass'() {
        when:
        Map<String, String> probe = probe('one', ["-D${Settings.GROOVY_CUSTOM_METACLASS_LOOKUP}=false"], [customMetaClassDirectory])

        then:
        probe.lookupOffWhileRunning == 'true'
        probe.targetLookedUp == 'false'
        probe.targetMetaClass == MetaClassImpl.name
        probe.lookupOffAfterClose == 'false'
    }

    void 'starting an application looks up fewer custom metaclasses with the lookup off'() {
        when:
        int lookupsOff = probe('one').startupLookups as int
        int lookupsOn = probe('one', ["-D${Settings.GROOVY_CUSTOM_METACLASS_LOOKUP}=true"]).startupLookups as int
        println "Custom metaclasses looked up while an application started: ${lookupsOn} with the lookup on, ${lookupsOff} with it off"

        then: 'the lookups that remain are those made before the configuration files are read'
        lookupsOff < lookupsOn
    }

    void 'the lookup stays off until the last of two applications closes'() {
        when:
        Map<String, String> probe = probe('two')

        then:
        probe.lookupOffWhileBothRun == 'true'
        probe.lookupOffWhileSecondRuns == 'true'
        probe.lookupOffAfterBothClose == 'false'
    }

    void 'the lookup is back on after an application fails to start'() {
        when:
        Map<String, String> probe = probe('failed')

        then:
        probe.started == 'false'
        probe.lookupOffAfterFailure == 'false'
    }

    /**
     * Packs the compiled custom metaclass into a jar, with an entry for each of its directories or
     * with the class file alone.
     */
    private File jarOfCustomMetaClass(String name, boolean directoryEntries) {
        File jar = new File(jarDirectory, name)
        new JarOutputStream(new FileOutputStream(jar)).withCloseable { JarOutputStream out ->
            customMetaClassDirectory.eachFileRecurse { File file ->
                String entry = customMetaClassDirectory.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/' as char)
                if (file.directory) {
                    if (directoryEntries) {
                        out.putNextEntry(new JarEntry("${entry}/"))
                        out.closeEntry()
                    }
                }
                else {
                    out.putNextEntry(new JarEntry(entry))
                    out.write(file.bytes)
                    out.closeEntry()
                }
            }
        }
        jar
    }

    /**
     * Runs a scenario of {@link CustomMetaClassLookupScenario} in a JVM of its own and returns what it
     * reported.
     */
    private static Map<String, String> probe(String scenario, List<String> systemProperties = [], List<File> classPath = []) {
        String java = ProcessHandle.current().info().command().orElse(new File(System.getProperty('java.home'), 'bin/java').path)
        List<String> command = [java, '-Xmx512m']
        command.addAll(ManagementFactory.runtimeMXBean.inputArguments.findAll { String argument -> argument.startsWith('--add-opens') })
        command.add("-D${Environment.KEY}=${Environment.TEST.name}".toString())
        command.addAll(systemProperties*.toString())
        command.addAll(['-cp', System.getProperty('java.class.path'), CustomMetaClassLookupProbe.name, scenario])
        command.addAll(classPath*.absolutePath)

        Process process = new ProcessBuilder(command).redirectErrorStream(true).start()
        StringBuilder output = new StringBuilder()
        Thread reader = Thread.start {
            process.inputStream.eachLine { String line -> output.append(line).append('\n') }
        }
        boolean exited = process.waitFor(3, TimeUnit.MINUTES)
        if (!exited) {
            process.destroyForcibly()
        }
        reader.join(TimeUnit.SECONDS.toMillis(30))
        assert exited && process.exitValue() == 0: "The probe JVM for [$scenario] failed:\n$output"

        Map<String, String> result = [:]
        output.readLines().each { String line ->
            if (line.startsWith(CustomMetaClassLookupProbe.RESULT_PREFIX)) {
                int separator = line.indexOf('=')
                result[line.substring(CustomMetaClassLookupProbe.RESULT_PREFIX.length(), separator)] = line.substring(separator + 1)
            }
        }
        result
    }
}

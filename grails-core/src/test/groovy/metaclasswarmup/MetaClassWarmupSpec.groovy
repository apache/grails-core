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
package metaclasswarmup

import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit

import spock.lang.Specification
import spock.lang.Unroll

import grails.util.Environment

/**
 * Verifies {@code grails.groovy.metaClassWarmup}: off by default, and with it on, the metaclasses of the artefact
 * classes are created on threads of their own, without initializing the classes, one metaclass for each class
 * whichever thread asks first, and no thread outlives the start; and while the application is processed ahead of time,
 * or runs on what that generated, no thread is started and a line says why.
 *
 * <p>Each case runs in a JVM of its own (see {@link MetaClassWarmupScenario}), because the metaclasses Groovy keeps
 * belong to the whole JVM: in this one, other specs would already have created some of them.</p>
 */
class MetaClassWarmupSpec extends Specification {

    void 'without the setting, no thread is started and the starting thread creates the metaclasses'() {
        when:
        Map<String, String> probe = probe('off')

        then:
        probe.threadsBeforeArtefactsRegistered == '0'
        probe.createdOnWarmupThreads == '0'
        probe.serviceMetaClassesBy == 'main'
        probe.actionLevelInitializedBy == 'main'
        probe.threadsAfterStart == '0'
        probe.dynamicMethod == 'added by a plugin'
        probe.bookMetaClass == 'ExpandoMetaClass'
    }

    @Unroll
    void 'with the setting, no thread is started, the starting thread creates the metaclasses, and a line says why, when the application #how'() {
        when:
        Map<String, String> probe = probe('aheadOfTime', null, ["-D${flag}=true".toString()])

        then:
        probe.threadsBeforeArtefactsRegistered == '0'
        probe.createdOnWarmupThreads == '0'
        probe.serviceMetaClassesBy == 'main'
        probe.threadsAfterStart == '0'
        probe.logged == 'INFO grails.groovy.metaClassWarmup is on, but no thread creates the metaclasses of the artefact classes in ' +
                "advance, and each is created when it is first needed: ${why}"

        where:
        how                                                    | flag                    | why
        'is processed ahead of time'                           | 'spring.aot.processing' | 'the application is being processed ahead of time'
        'runs on the bean definitions generated ahead of time' | 'spring.aot.enabled'    | 'the application runs on the bean definitions generated ahead of time'
    }

    @Unroll
    void 'with the setting, the metaclasses are created on the warm-up thread before the starting thread asks, in #how'() {
        when: 'the starting thread is held before it registers the artefact classes until the warm-up has created every metaclass'
        Map<String, String> probe = probe('gated', how, ['-XX:ActiveProcessorCount=2'])

        then: 'the start completes, though two of the services need each other to initialize'
        probe.startedWithinAMinute == 'true'

        and: 'every metaclass was created on the warm-up thread, in the thread group of the starting thread, once'
        probe.allCreatedBeforeStartingThreadAsked == 'true'
        probe.warmupThreadsBeforeArtefactsRegistered == '1'
        probe.createdOn == 'warmup'
        probe.createdInGroupOfStartingThread == 'true'
        probe.creationsPerClass == '1'
        probe.sameMetaClassesAfterStart == 'true'

        and: 'the artefact class a plugin provides as well'
        probe.providedCreatedBeforeStartingThreadAsked == 'true'

        and: 'the domain classes after the others, since the starting thread needs them last'
        probe.domainClassesAfterTheOthers == 'true'

        and: 'the services and controllers, whose static properties the starting thread reads as it registers them, before the classes no handler claims'
        probe.registeredArtefactsBeforeTheOtherClasses == 'true'

        and: 'no artefact class was initialized by the warm-up: only the enums the annotations of a class and of the actions of a controller name'
        probe.initializedBeforeStartingThreadAsked ==~ /WarmupLevel@grails-metaclass-warmup-1,WarmupActionLevel@grails-metaclass-warmup-1/
        probe.enumOfAnnotationInitializedBy == 'warmup'
        probe.actionLevelInitializedBy == 'warmup'
        probe.servicesInitializedBy == 'starting'

        and: 'a method a plugin adds to a class whose metaclass the warm-up created is there'
        probe.dynamicMethod == 'added by a plugin'
        probe.bookMetaClass == 'ExpandoMetaClass'

        and: 'the bean information the warm-up made is cached for the thread group of the starting thread, not for another'
        probe.beanInfosAfterStart == '1'
        probe.beanInfosAfterStartingGroupAsked == '1'
        probe.beanInfosAfterAnotherGroupAsked == '2'

        and: 'no warm-up thread outlives the start'
        probe.threadsAfterStart == '0'
        probe.threadsAfterClose == '0'

        where:
        how << ['springApplication', 'handBuilt']
    }

    void 'the starting thread and the warm-up asking for the same metaclasses at once get one metaclass for each class'() {
        when:
        Map<String, String> probe = probe('race')

        then:
        probe.askedByStartingThread == '300'
        probe.creationsPerClass == '1'
        probe.sameMetaClassEverywhere == 'true'
        probe.threadsAfterStart == '0'
    }

    void 'with ExpandoMetaClass enabled globally, the warm-up creates expando metaclasses'() {
        when:
        Map<String, String> probe = probe('expandoGlobally')

        then:
        probe.createdOn == 'warmup'
        probe.createdKinds == 'ExpandoMetaClass'
        probe.metaClassAfterStart == 'ExpandoMetaClass'
        probe.dynamicMethod == 'added by a plugin'
    }

    @Unroll
    void 'ExpandoMetaClass enabled globally while the application starts replaces the metaclasses created before, #how'() {
        when:
        Map<String, String> probe = probe('expandoDuringStart', variant)

        then:
        probe.kindBeforeEnabling == 'MetaClassImpl'
        probe.kindAfterStart == 'ExpandoMetaClass'
        probe.addedLater == 'added later'

        where:
        how                      | variant
        'with the warm-up'       | 'on'
        'as without the warm-up' | 'off'
    }

    void 'a class whose metaclass cannot be created changes nothing of the start'() {
        when:
        Map<String, String> on = probe('failingClass', 'on', ['-XX:ActiveProcessorCount=2'])
        Map<String, String> off = probe('failingClass', 'off')

        then: 'a class the starting thread never creates the metaclass of does not stop the start'
        on.startedWithTheHelper == 'true'
        off.startedWithTheHelper == 'true'
        on.threadsAfterStart == '0'

        and: 'the warm-up leaves it, so Groovy does not warn of its methods, as it does not without the warm-up'
        on.groovyWarningsWithTheHelper == '0'
        off.groovyWarningsWithTheHelper == '0'

        and: 'an artefact the starting thread needs the metaclass of fails the start as it does without the warm-up'
        on.serviceFailure == off.serviceFailure
        on.serviceFailure.contains('NoClassDefFoundError')
        on.serviceFailure.contains('warmup.failing.Missing')
        on.threadsAfterFailure == '0'
    }

    void 'an enum named in an annotation whose initializer fails is met by the starting thread as a class that could not be initialized'() {
        when:
        Map<String, String> on = probe('failingEnum', 'on', ['-XX:ActiveProcessorCount=2'])
        Map<String, String> off = probe('failingEnum', 'off')

        then: 'without the warm-up, the starting thread runs the initializer and meets its failure'
        off.failure.contains('ExceptionInInitializerError>IllegalStateException')
        off.failure.endsWith('the static initializer of BrokenLevel fails on purpose')

        and: 'with it, the warm-up ran it, and the failure names the warm-up thread'
        on.failure.contains('NoClassDefFoundError>ExceptionInInitializerError')
        on.failure.contains('grails-metaclass-warmup-1')
    }

    void 'a start that fails stops the warm-up'() {
        when:
        Map<String, String> probe = probe('failedStart')

        then:
        probe.warmupThreadsBeforeFailure != '0'
        probe.failure.contains('the start fails on purpose')
        probe.threadsAfterFailure == '0'
    }

    void 'two applications in one JVM each stop their warm-up'() {
        when:
        Map<String, String> probe = probe('twoApplications')

        then:
        probe.bothRunning == 'true'
        probe.threadsAfterFirstStarted == '0'
        probe.threadsAfterSecondStarted == '0'
        probe.creationsPerClass == '1'
        probe.threadsAfterBothClosed == '0'
    }

    void 'each warm-up thread reports its work as a startup task, with an item for each class'() {
        when:
        Map<String, String> probe = probe('startupSteps')

        then:
        (probe.tasks as int) >= 1
        (probe.tasks as int) <= 4
        probe.taskThreads == 'warmup'
        (probe.items as int) > 0
        probe.itemsAtMostClasses == 'true'
    }

    @Unroll
    void 'the application class is first asked for its classes #when the plugins are loaded #setting'() {
        when:
        Map<String, String> probe = probe('classesOrder', variant)

        then: 'first asked before or after the plugins are given the Grails application'
        probe.firstClassesBeforePluginsLoaded == before

        and: 'and before or after the plugin manager makes the plugins it loads'
        probe.pluginsMadeAfterFirstClasses == madeAfter

        where:
        variant | before  | madeAfter | when     | setting
        'off'   | 'false' | '0'       | 'once'   | 'without the setting'
        'on'    | 'true'  | '1'       | 'before' | 'with the setting'
    }

    /**
     * Runs a scenario of {@link MetaClassWarmupScenario} in a JVM of its own and returns what it reported.
     */
    private static Map<String, String> probe(String scenario, String variant = null, List<String> jvmArguments = []) {
        String java = ProcessHandle.current().info().command().orElse(new File(System.getProperty('java.home'), 'bin/java').path)
        List<String> command = [java, '-Xmx512m']
        command.addAll(jvmArguments)
        command.addAll(ManagementFactory.runtimeMXBean.inputArguments.findAll { String argument -> argument.startsWith('--add-opens') })
        command.add("-D${Environment.KEY}=${Environment.TEST.name}".toString())
        command.addAll(['-cp', System.getProperty('java.class.path'), MetaClassWarmupScenario.name, scenario])
        if (variant != null) {
            command.add(variant)
        }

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
        assert exited && process.exitValue() == 0: "The scenario JVM for [$scenario $variant] failed:\n$output"

        Map<String, String> result = [:]
        output.readLines().each { String line ->
            if (line.startsWith(MetaClassWarmupScenario.RESULT_PREFIX)) {
                int separator = line.indexOf('=')
                result[line.substring(MetaClassWarmupScenario.RESULT_PREFIX.length(), separator)] = line.substring(separator + 1)
            }
        }
        println "[$scenario $variant] $result"
        result
    }
}

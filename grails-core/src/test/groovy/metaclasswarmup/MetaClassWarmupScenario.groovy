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

import java.beans.Introspector
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent

import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.boot.bootstrap.BootstrapRegistry
import org.springframework.boot.bootstrap.BootstrapRegistryInitializer
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.boot.context.metrics.buffering.StartupTimeline
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.core.metrics.StartupStep

import grails.boot.StartupTask
import grails.config.Settings
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.testing.support.LogCapture
import org.grails.plugins.CoreGrailsPlugin

/**
 * What {@link MetaClassWarmupSpec} runs in a JVM of its own for each case, so that the Groovy runtime, whose
 * metaclasses are those of the whole JVM, has created none of the fixtures' when the application starts, and no
 * thread of another application is alive. It starts applications whose artefact classes are the fixtures, records
 * on which thread each metaclass of a fixture is created with a metaclass creation handle of its own, and prints what
 * it saw as {@code warmup.<key>=<value>} lines.
 */
@CompileStatic
class MetaClassWarmupScenario {

    static final String RESULT_PREFIX = 'warmup.'

    /** The prefix of the names of the warm-up's threads, as they show in a thread dump. */
    static final String WARMUP_THREAD = 'grails-metaclass-warmup-'

    /** What the warm-up's threads report as their startup task. */
    static final String WARMUP_TASK = 'Creating the metaclasses of the artefact classes'

    static final List<Class> SERVICES = [WarmupBookService, WarmupAuthorService, WarmupCircularOneService,
                                         WarmupCircularTwoService, WarmupBeanService].asImmutable()

    static final List<Class> DOMAIN_CLASSES = [WarmupBook, WarmupAuthor].asImmutable()

    private static final long GATE_TIMEOUT_MILLIS = 30_000

    static void main(String[] args) {
        try {
            Map<String, String> result = run(args[0], args.length > 1 ? args[1] : null)
            result.each { String key, String value -> System.out.println("${RESULT_PREFIX}${key}=${value}") }
            System.out.flush()
            System.exit(0)
        }
        catch (Throwable t) {
            t.printStackTrace()
            System.exit(1)
        }
    }

    static Map<String, String> run(String scenario, String variant) {
        switch (scenario) {
            case 'off': return off()
            case 'aheadOfTime': return aheadOfTime()
            case 'gated': return gated(variant)
            case 'race': return race()
            case 'expandoGlobally': return expandoGlobally()
            case 'expandoDuringStart': return expandoDuringStart(variant == 'on')
            case 'failingClass': return failingClass(variant == 'on')
            case 'failingEnum': return failingEnum(variant == 'on')
            case 'failedStart': return failedStart()
            case 'twoApplications': return twoApplications()
            case 'startupSteps': return startupSteps()
            case 'classesOrder': return classesOrder(variant == 'on')
            default: throw new IllegalArgumentException("Unknown scenario [$scenario]")
        }
    }

    /** Without the setting, nothing is started and the starting thread creates every metaclass. */
    private static Map<String, String> off() {
        Map<String, String> result = [:]
        RecordingHandle handle = RecordingHandle.install(SERVICES + DOMAIN_CLASSES)
        MetaClassWarmupApplication.artefactClasses = SERVICES + DOMAIN_CLASSES + ([WarmupShelfController] as List<Class>)
        WarmupGate.beforeArtefactsRegistered = { -> result.threadsBeforeArtefactsRegistered = String.valueOf(warmupThreads().size()) }
        WarmupGate.atDynamicMethods = { -> addDynamicMethod() }
        ConfigurableApplicationContext context = startSpringApplication(false)
        result.threadsAfterStart = String.valueOf(warmupThreads().size())
        result.createdOnWarmupThreads = String.valueOf(handle.all().count { Creation c -> c.thread.startsWith(WARMUP_THREAD) })
        result.serviceMetaClassesBy = handle.threadsOf(SERVICES).join(',')
        result.actionLevelInitializedBy = WarmupRecorder.initializedBy('WarmupActionLevel')
        result.dynamicMethod = dynamicMethodResult()
        result.bookMetaClass = GroovySystem.metaClassRegistry.getMetaClass(WarmupBookService).getClass().simpleName
        context.close()
        result
    }

    /**
     * With the setting, while the application is processed ahead of time or runs on what that generated, which the
     * JVM is told with the flag Spring reads, nothing is started, the starting thread creates every metaclass, and a
     * line says why.
     */
    private static Map<String, String> aheadOfTime() {
        Map<String, String> result = [:]
        RecordingHandle handle = RecordingHandle.install(SERVICES + DOMAIN_CLASSES)
        MetaClassWarmupApplication.artefactClasses = SERVICES + DOMAIN_CLASSES + ([WarmupShelfController] as List<Class>)
        WarmupGate.beforeArtefactsRegistered = { -> result.threadsBeforeArtefactsRegistered = String.valueOf(warmupThreads().size()) }
        LogCapture log = new LogCapture('grails.boot.config.MetaClassWarmup', Level.INFO)
        ConfigurableApplicationContext context
        try {
            context = startByHand(true)
        }
        finally {
            log.close()
        }
        result.threadsAfterStart = String.valueOf(warmupThreads().size())
        result.createdOnWarmupThreads = String.valueOf(handle.all().count { Creation c -> c.thread.startsWith(WARMUP_THREAD) })
        result.serviceMetaClassesBy = handle.threadsOf(SERVICES).join(',')
        result.logged = log.events.collect { ILoggingEvent event -> "${event.level} ${event.formattedMessage}".toString() }.join('|')
        context.close()
        result
    }

    /**
     * With the setting, the warm-up creates every metaclass before the starting thread asks for any: the scenario
     * holds the starting thread before it registers the artefact classes until the warm-up has created them all.
     */
    private static Map<String, String> gated(String how) {
        Map<String, String> result = [:]
        List<Class> fixtures = SERVICES + DOMAIN_CLASSES
        List<Class> others = [WarmupHelper, WarmupShelfController]
        RecordingHandle handle = RecordingHandle.install(fixtures + others + [WarmupProvidedThing])
        // the class no handler claims first, so that the order of the list would have the warm-up take it first
        MetaClassWarmupApplication.artefactClasses = ([WarmupHelper, WarmupBook] as List<Class>) + SERVICES +
                ([WarmupShelfController, WarmupAuthor] as List<Class>)
        String startingThread = Thread.currentThread().name
        String startingGroup = Thread.currentThread().threadGroup.name
        WarmupGate.beforeArtefactsRegistered = { ->
            result.allCreatedBeforeStartingThreadAsked = String.valueOf(handle.awaitCreated(fixtures + others, GATE_TIMEOUT_MILLIS) &&
                    awaitInitialized('WarmupActionLevel', GATE_TIMEOUT_MILLIS))
            result.warmupThreadsBeforeArtefactsRegistered = String.valueOf(warmupThreads().size())
            result.initializedBeforeStartingThreadAsked = WarmupRecorder.INITIALIZED.join(',')
        }
        WarmupGate.atProvidedArtefact = { ->
            result.providedCreatedBeforeStartingThreadAsked = String.valueOf(handle.awaitCreated([WarmupProvidedThing], GATE_TIMEOUT_MILLIS))
        }
        WarmupGate.atDynamicMethods = { -> addDynamicMethod() }

        // started on a thread of its own, so a start that never ends, as a deadlock would make it, fails the case
        AtomicReference<ConfigurableApplicationContext> started = new AtomicReference<>()
        AtomicReference<Throwable> failure = new AtomicReference<>()
        Thread starter = new Thread({ ->
            try {
                started.set(how == 'handBuilt' ? startByHand(true) : startSpringApplication(true))
            }
            catch (Throwable t) {
                failure.set(t)
            }
        }, startingThread + '-starter')
        starter.start()
        starter.join(TimeUnit.SECONDS.toMillis(60))
        result.startedWithinAMinute = String.valueOf(!starter.alive && started.get() != null)
        if (failure.get() != null) {
            failure.get().printStackTrace()
        }
        String starterName = starter.name
        ConfigurableApplicationContext context = started.get()

        result.threadsAfterStart = String.valueOf(warmupThreads().size())
        result.creationsPerClass = fixtures.collect { Class type -> handle.creations(type).size() }.unique().join(',')
        result.createdOn = handle.all().collect { Creation c -> c.thread.startsWith(WARMUP_THREAD) ? 'warmup' : c.thread }.unique().join(',')
        result.createdInGroupOfStartingThread = String.valueOf(handle.all().every { Creation c -> c.group == startingGroup })
        // but the service a plugin adds a method to, whose metaclass that replaces
        result.sameMetaClassesAfterStart = String.valueOf((fixtures - [WarmupBookService]).every { Class type ->
            System.identityHashCode(GroovySystem.metaClassRegistry.getMetaClass(type)) == handle.creations(type)[0].identity
        })
        result.domainClassesAfterTheOthers = String.valueOf(handle.sequenceOf(DOMAIN_CLASSES).min() > handle.sequenceOf(SERVICES).max())
        result.registeredArtefactsBeforeTheOtherClasses = String.valueOf(
                handle.sequenceOf(SERVICES + ([WarmupShelfController] as List<Class>)).max() < handle.sequenceOf([WarmupHelper]).min())
        result.actionLevelInitializedBy = WarmupRecorder.initializedBy('WarmupActionLevel')?.startsWith(WARMUP_THREAD) ? 'warmup' :
                WarmupRecorder.initializedBy('WarmupActionLevel')
        result.servicesInitializedBy = ['WarmupBookService', 'WarmupAuthorService', 'WarmupCircularOneService', 'WarmupCircularTwoService']
                .collect { String name -> WarmupRecorder.initializedBy(name) == starterName ? 'starting' : WarmupRecorder.initializedBy(name) }
                .unique().join(',')
        result.enumOfAnnotationInitializedBy = WarmupRecorder.initializedBy('WarmupLevel')?.startsWith(WARMUP_THREAD) ? 'warmup' : WarmupRecorder.initializedBy('WarmupLevel')
        result.dynamicMethod = dynamicMethodResult()
        result.bookMetaClass = GroovySystem.metaClassRegistry.getMetaClass(WarmupBookService).getClass().simpleName

        // the bean information the JDK caches for a thread group
        result.beanInfosAfterStart = String.valueOf(WarmupBeanServiceBeanInfo.INSTANCES.get())
        Introspector.getBeanInfo(WarmupBeanService)
        result.beanInfosAfterStartingGroupAsked = String.valueOf(WarmupBeanServiceBeanInfo.INSTANCES.get())
        Thread other = new Thread(new ThreadGroup('another-group'), { -> Introspector.getBeanInfo(WarmupBeanService) }, 'another-group-thread')
        other.start()
        other.join()
        result.beanInfosAfterAnotherGroupAsked = String.valueOf(WarmupBeanServiceBeanInfo.INSTANCES.get())

        context?.close()
        result.threadsAfterClose = String.valueOf(warmupThreads().size())
        result
    }

    /**
     * The starting thread asks for the metaclasses of many classes while the warm-up creates them: each class gets
     * one metaclass, whichever thread creates it.
     */
    private static Map<String, String> race() {
        Map<String, String> result = [:]
        List<Class> generated = generateServices(300)
        RecordingHandle handle = RecordingHandle.install(generated)
        MetaClassWarmupApplication.artefactClasses = generated
        Map<Class, Integer> askedByStartingThread = new ConcurrentHashMap<>()
        // as the plugins are loaded, right after the warm-up has started, and not when the plugins are found before
        WarmupGate.atPluginConstruction = { ->
            if (!warmupThreads().empty && askedByStartingThread.isEmpty()) {
                // from the last, while the warm-up takes them from the first, so that the two meet
                for (Class type : generated.reverse()) {
                    askedByStartingThread.put(type, System.identityHashCode(GroovySystem.metaClassRegistry.getMetaClass(type)))
                }
            }
        }
        ConfigurableApplicationContext context = startSpringApplication(true)
        result.threadsAfterStart = String.valueOf(warmupThreads().size())
        result.creationsPerClass = generated.collect { Class type -> handle.creations(type).size() }.unique().join(',')
        result.sameMetaClassEverywhere = String.valueOf(generated.every { Class type ->
            int identity = System.identityHashCode(GroovySystem.metaClassRegistry.getMetaClass(type))
            identity == askedByStartingThread[type] && identity == handle.creations(type)[0].identity
        })
        result.askedByStartingThread = String.valueOf(askedByStartingThread.size())
        result.createdOnWarmupThreads = String.valueOf(handle.all().count { Creation c -> c.thread.startsWith(WARMUP_THREAD) })
        result.createdOnStartingThread = String.valueOf(handle.all().count { Creation c -> !c.thread.startsWith(WARMUP_THREAD) })
        result.warmupThreadsUsed = String.valueOf(handle.all().findAll { Creation c -> c.thread.startsWith(WARMUP_THREAD) }*.thread.unique().size())
        context.close()
        result
    }

    /** With {@code ExpandoMetaClass.enableGlobally()} before the start, the warm-up creates expando metaclasses. */
    private static Map<String, String> expandoGlobally() {
        Map<String, String> result = [:]
        RecordingHandle handle = RecordingHandle.installExpando(SERVICES)
        MetaClassWarmupApplication.artefactClasses = SERVICES
        WarmupGate.beforeArtefactsRegistered = { -> handle.awaitCreated(SERVICES, GATE_TIMEOUT_MILLIS) }
        WarmupGate.atDynamicMethods = { -> addDynamicMethod() }
        ConfigurableApplicationContext context = startSpringApplication(true)
        result.createdOn = handle.all().collect { Creation c -> c.thread.startsWith(WARMUP_THREAD) ? 'warmup' : c.thread }.unique().join(',')
        result.createdKinds = handle.all()*.kind.unique().join(',')
        result.metaClassAfterStart = GroovySystem.metaClassRegistry.getMetaClass(WarmupAuthorService).getClass().simpleName
        result.dynamicMethod = dynamicMethodResult()
        context.close()
        result
    }

    /**
     * {@code ExpandoMetaClass.enableGlobally()} while the application starts, once the warm-up has created the
     * metaclasses, replaces them with expando metaclasses, as it replaces those the starting thread creates.
     */
    private static Map<String, String> expandoDuringStart(boolean warmup) {
        Map<String, String> result = [:]
        RecordingHandle handle = RecordingHandle.install(SERVICES)
        MetaClassWarmupApplication.artefactClasses = SERVICES
        WarmupGate.beforeArtefactsRegistered = { ->
            if (warmup) {
                handle.awaitCreated(SERVICES, GATE_TIMEOUT_MILLIS)
            }
            else {
                SERVICES.each { Class type -> GroovySystem.metaClassRegistry.getMetaClass(type) }
            }
            result.kindBeforeEnabling = GroovySystem.metaClassRegistry.getMetaClass(WarmupAuthorService).getClass().simpleName
            ExpandoMetaClass.enableGlobally()
        }
        ConfigurableApplicationContext context = startSpringApplication(warmup)
        result.kindAfterStart = GroovySystem.metaClassRegistry.getMetaClass(WarmupAuthorService).getClass().simpleName
        result.addedLater = addLaterAndCall()
        context.close()
        ExpandoMetaClass.disableGlobally()
        result
    }

    /**
     * A class whose metaclass cannot be created, because a type its methods name is missing: the warm-up leaves it,
     * and the start goes on as it does without the warm-up. As an artefact the starting thread reads the static
     * properties of, it fails the start with the same error with the warm-up as without.
     */
    private static Map<String, String> failingClass(boolean warmup) {
        Map<String, String> result = [:]
        File classes = Files.createTempDirectory('warmup-failing').toFile()
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes))
        unit.addSource('Failing.groovy', '''
            package warmup.failing
            class Missing {}
            class FailingHelper { def take(Missing missing) { missing } }
            class FailingService { static transactional = false; def take(Missing missing) { missing } }
        ''')
        unit.compile()
        assert new File(classes, 'warmup/failing/Missing.class').delete()
        URLClassLoader loader = new URLClassLoader([classes.toURI().toURL()] as URL[], MetaClassWarmupScenario.classLoader)
        Class helper = loader.loadClass('warmup.failing.FailingHelper')
        Class service = loader.loadClass('warmup.failing.FailingService')

        List<String> groovyWarnings = new CopyOnWriteArrayList<>()
        Logger cachedClassLogger = Logger.getLogger('org.codehaus.groovy.reflection.CachedClass')
        cachedClassLogger.addHandler(new Handler() {
            @Override
            void publish(LogRecord record) {
                groovyWarnings.add(Thread.currentThread().name + ': ' + record.message)
            }

            @Override
            void flush() {
            }

            @Override
            void close() {
            }
        })

        MetaClassWarmupApplication.artefactClasses = [helper]
        ConfigurableApplicationContext context = startSpringApplication(warmup)
        result.startedWithTheHelper = String.valueOf(context != null)
        result.groovyWarningsWithTheHelper = String.valueOf(groovyWarnings.size())
        result.threadsAfterStart = String.valueOf(warmupThreads().size())
        context.close()

        MetaClassWarmupApplication.artefactClasses = [service]
        result.serviceFailure = startFailure(warmup)
        result.threadsAfterFailure = String.valueOf(warmupThreads().size())
        result
    }

    /**
     * An enum named in an annotation of an artefact whose static initializer fails: the warm-up initializes it, so the
     * starting thread meets the enum as a class that could not be initialized, not the failure of its initializer.
     */
    private static Map<String, String> failingEnum(boolean warmup) {
        Map<String, String> result = [:]
        // compiled here, since the test JVM that finds the specs reads the annotations of every class it is given
        File classes = Files.createTempDirectory('warmup-failing-enum').toFile()
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes))
        unit.addSource('FailingEnum.groovy', '''
            package warmup.failingenum
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            enum BrokenLevel {
                ONLY
                static {
                    if (!Boolean.getBoolean('warmup.never')) {
                        throw new IllegalStateException('the static initializer of BrokenLevel fails on purpose')
                    }
                }
            }
            @Retention(RetentionPolicy.RUNTIME)
            @interface BrokenMarked {
                BrokenLevel value()
            }
            @BrokenMarked(BrokenLevel.ONLY)
            class BrokenEnumService {
            }
        ''')
        unit.compile()
        URLClassLoader loader = new URLClassLoader([classes.toURI().toURL()] as URL[], MetaClassWarmupScenario.classLoader)
        Class brokenService = loader.loadClass('warmup.failingenum.BrokenEnumService')
        RecordingHandle handle = RecordingHandle.install([brokenService, WarmupAuthorService])
        MetaClassWarmupApplication.artefactClasses = [brokenService, WarmupAuthorService]
        if (warmup) {
            // the warm-up has tried the broken service, and gone on to the next, before the starting thread asks
            WarmupGate.beforeArtefactsRegistered = { -> handle.awaitCreated([WarmupAuthorService], GATE_TIMEOUT_MILLIS) }
        }
        result.failure = startFailure(warmup)
        result
    }

    /** A start that fails while the warm-up runs stops it. */
    private static Map<String, String> failedStart() {
        Map<String, String> result = [:]
        List<Class> generated = generateServices(300)
        MetaClassWarmupApplication.artefactClasses = generated
        WarmupGate.beforeArtefactsRegistered = { ->
            result.warmupThreadsBeforeFailure = String.valueOf(warmupThreads().size())
            throw new IllegalStateException('the start fails on purpose')
        }
        result.failure = startFailure(true)
        result.threadsAfterFailure = String.valueOf(warmupThreads().size())
        result
    }

    /** Two applications in one JVM, each with its warm-up. */
    private static Map<String, String> twoApplications() {
        Map<String, String> result = [:]
        List<Class> generated = generateServices(200)
        RecordingHandle handle = RecordingHandle.install(generated)
        MetaClassWarmupApplication.artefactClasses = generated
        ConfigurableApplicationContext first = startSpringApplication(true)
        result.threadsAfterFirstStarted = String.valueOf(warmupThreads().size())
        ConfigurableApplicationContext second = startSpringApplication(true)
        result.threadsAfterSecondStarted = String.valueOf(warmupThreads().size())
        result.bothRunning = String.valueOf(first.active && second.active)
        result.creationsPerClass = generated.collect { Class type -> handle.creations(type).size() }.unique().join(',')
        second.close()
        first.close()
        result.threadsAfterBothClosed = String.valueOf(warmupThreads().size())
        result
    }

    /**
     * When the application class is asked for its classes, among the plugins being made and given the Grails
     * application: with the setting, the first time is before the plugins are loaded.
     */
    private static Map<String, String> classesOrder(boolean warmup) {
        Map<String, String> result = [:]
        List<String> events = new CopyOnWriteArrayList<>()
        MetaClassWarmupApplication.artefactClasses = SERVICES
        WarmupGate.atPluginConstruction = { -> events << 'pluginMade' }
        WarmupGate.beforeArtefactsRegistered = { -> events << 'pluginsLoaded' }
        WarmupGate.atClasses = { -> events << 'classes' }
        ConfigurableApplicationContext context = startSpringApplication(warmup)
        result.events = events.join(',')
        result.firstClassesBeforePluginsLoaded = String.valueOf(events.indexOf('classes') < events.indexOf('pluginsLoaded'))
        result.pluginsMadeAfterFirstClasses = String.valueOf(events.subList(events.indexOf('classes'), events.size()).count { it == 'pluginMade' })
        context.close()
        result
    }

    /** The warm-up's threads report their work as startup tasks, with an item for each class. */
    private static Map<String, String> startupSteps() {
        Map<String, String> result = [:]
        List<Class> generated = generateServices(200)
        MetaClassWarmupApplication.artefactClasses = generated
        BufferingApplicationStartup startup = new BufferingApplicationStartup(20_000)
        ConfigurableApplicationContext context = startSpringApplication(true, startup)
        List<StartupTimeline.TimelineEvent> events = startup.bufferedTimeline.events
        List<StartupStep> tasks = events*.startupStep.findAll { StartupStep step ->
            step.name == StartupTask.TASK_STEP && tag(step, StartupTask.DESCRIPTION_TAG) == WARMUP_TASK
        }
        // named by the classes, since the recorder takes a step begun on any thread to be part of the latest step begun
        List<StartupStep> items = events*.startupStep.findAll { StartupStep step ->
            step.name == StartupTask.ITEM_STEP && (tag(step, StartupTask.ITEM_TAG)?.startsWith('warmup.generated.') || tag(step, StartupTask.ITEM_TAG) == WarmupProvidedThing.name)
        }
        result.tasks = String.valueOf(tasks.size())
        result.taskThreads = tasks.collect { StartupStep step -> tag(step, StartupTask.THREAD_TAG)?.startsWith(WARMUP_THREAD) ? 'warmup' : tag(step, StartupTask.THREAD_TAG) }.unique().join(',')
        result.items = String.valueOf(items.size())
        result.itemsAtMostClasses = String.valueOf(items.size() <= generated.size() + 1)
        context.close()
        result
    }

    private static String tag(StartupStep step, String key) {
        for (StartupStep.Tag each : step.tags) {
            if (each.key == key) {
                return each.value
            }
        }
        null
    }

    @CompileDynamic
    private static void addDynamicMethod() {
        WarmupBookService.metaClass.addedByAPlugin = { -> 'added by a plugin' }
    }

    @CompileDynamic
    private static String dynamicMethodResult() {
        new WarmupBookService().addedByAPlugin()
    }

    @CompileDynamic
    private static String addLaterAndCall() {
        WarmupAuthorService.metaClass.addedLater = { -> 'added later' }
        new WarmupAuthorService().addedLater()
    }

    /** What the start failed with: the class of each exception in the chain, and the message of the last. */
    private static String startFailure(boolean warmup) {
        try {
            startSpringApplication(warmup).close()
            return 'none'
        }
        catch (Throwable failure) {
            List<String> chain = []
            Throwable cause = failure
            Throwable last = failure
            while (cause != null) {
                chain << cause.getClass().simpleName
                last = cause
                cause = cause.cause
            }
            return chain.join('>') + ': ' + last.message?.replaceAll(/\s+/, ' ')
        }
        finally {
            Holders.clear()
            Environment.setInitializing(false)
        }
    }

    /** Waits until the static initializer of the given fixture has run, and tells whether it has. */
    private static boolean awaitInitialized(String what, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis
        while (WarmupRecorder.initializedBy(what) == null) {
            if (System.currentTimeMillis() > deadline) {
                return false
            }
            Thread.sleep(5)
        }
        true
    }

    static List<Thread> warmupThreads() {
        Thread.allStackTraces.keySet().findAll { Thread thread -> thread.name.startsWith(WARMUP_THREAD) && thread.alive }.toList()
    }

    private static ConfigurableApplicationContext startSpringApplication(boolean warmup, BufferingApplicationStartup startup = null) {
        SpringApplication application = new SpringApplication(MetaClassWarmupApplication)
        application.webApplicationType = WebApplicationType.NONE
        application.registerShutdownHook = false
        if (startup != null) {
            application.applicationStartup = startup
        }
        DefaultPluginDiscovery discovery = discovery()
        application.addBootstrapRegistryInitializer({ BootstrapRegistry registry ->
            registry.register(PluginDiscovery, BootstrapRegistry.InstanceSupplier.of((PluginDiscovery) discovery))
        } as BootstrapRegistryInitializer)
        application.run(warmup ? ["--${Settings.GROOVY_METACLASS_WARMUP}=true".toString()] as String[] : new String[0])
    }

    /** A context assembled by hand, which runs the plugin lifecycle when Spring reads the application class. */
    private static ConfigurableApplicationContext startByHand(boolean warmup) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        if (warmup) {
            context.environment.propertySources.addFirst(new MapPropertySource('warmup', [(Settings.GROOVY_METACLASS_WARMUP): (Object) 'true']))
        }
        DefaultPluginDiscovery discovery = discovery()
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.register(MetaClassWarmupApplication)
        context.refresh()
        context
    }

    private static DefaultPluginDiscovery discovery() {
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([CoreGrailsPlugin, gatePlugin()] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery
    }

    private static Class gatePluginClass

    /**
     * The plugin whose artefact handler lets a scenario act once the plugins are loaded and before the artefact classes
     * are registered, compiled once in this JVM: compiled with the specs, the Grails compiler would list the plugin and
     * its artefact handler in the plugin descriptor and the factories of the test classes, which every application
     * the other specs start reads.
     */
    private static synchronized Class gatePlugin() {
        if (gatePluginClass == null) {
            File classes = Files.createTempDirectory('warmup-gate').toFile()
            CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes))
            unit.addSource('WarmupGateGrailsPlugin.groovy', '''
            package warmup.gate

            import grails.core.ArtefactHandlerAdapter
            import grails.core.GrailsApplication
            import grails.core.GrailsClass
            import grails.core.support.GrailsApplicationAware
            import grails.plugins.Plugin
            import metaclasswarmup.WarmupGate
            import metaclasswarmup.WarmupProvidedThing
            import org.grails.core.AbstractGrailsClass

            /**
             * A plugin whose artefact handler lets a scenario act once the plugins are loaded and before the artefact classes are
             * registered, and that provides an artefact class. The plugin itself is also made while the plugins are found, before
             * the application context exists, so it does nothing of its own.
             */
            class WarmupGateGrailsPlugin extends Plugin {

                def version = '1.0'
                def loadAfter = ['core']
                def providedArtefacts = [WarmupProvidedThing]

                WarmupGateGrailsPlugin() {
                    artefacts.add(new WarmupGateArtefactHandler())
                    WarmupGate.atPluginConstruction?.call()
                }

                @Override
                void doWithDynamicMethods() {
                    WarmupGate.atDynamicMethods?.call()
                }
            }

            /**
             * Given the Grails application once the plugins are loaded, and asked whether each class registered is an artefact,
             * it lets a scenario act before the artefact classes are registered, and when the artefact class the plugin provides
             * is registered. It claims no class.
             */
            @groovy.transform.CompileStatic
            class WarmupGateArtefactHandler extends ArtefactHandlerAdapter implements GrailsApplicationAware {

                WarmupGateArtefactHandler() {
                    super('WarmupGate', GrailsClass, WarmupGateClass, 'WarmupGate')
                }

                /** Acts the first time only: the Grails application is given its handlers again as the context is refreshed. */
                @Override
                void setGrailsApplication(GrailsApplication grailsApplication) {
                    if (!WarmupGate.artefactsRegistered) {
                        WarmupGate.artefactsRegistered = true
                        WarmupGate.beforeArtefactsRegistered?.call()
                    }
                }

                @Override
                boolean isArtefactClass(Class aClass) {
                    // compared by identity: comparing classes with == in dynamic Groovy creates their metaclasses
                    if (aClass.is(WarmupProvidedThing)) {
                        WarmupGate.atProvidedArtefact?.call()
                    }
                    false
                }
            }

            class WarmupGateClass extends AbstractGrailsClass {

                WarmupGateClass(Class<?> clazz) {
                    super(clazz, 'WarmupGate')
                }
            }
            ''')
            unit.compile()
            URLClassLoader loader = new URLClassLoader([classes.toURI().toURL()] as URL[], MetaClassWarmupScenario.classLoader)
            gatePluginClass = loader.loadClass('warmup.gate.WarmupGateGrailsPlugin')
        }
        gatePluginClass
    }

    /** Compiles the given number of services, each naming a class of its own in its methods and properties. */
    private static List<Class> generateServices(int count) {
        File classes = Files.createTempDirectory('warmup-generated').toFile()
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes))
        StringBuilder source = new StringBuilder('package warmup.generated\n')
        for (int i = 0; i < count; i++) {
            source << """
                class Value${i} { String a; Integer b; Date c }
                class Generated${i}Service {
                    static transactional = false
                    String name
                    Value${i} value
                    Value${i} find(Value${i} value, String name, Long id) { value }
                    List<Value${i}> list(Map params) { [] }
                }
            """
        }
        unit.addSource('Generated.groovy', source.toString())
        unit.compile()
        URLClassLoader loader = new URLClassLoader([classes.toURI().toURL()] as URL[], MetaClassWarmupScenario.classLoader)
        (0..<count).collect { int i -> loader.loadClass("warmup.generated.Generated${i}Service".toString()) }
    }

    /** One creation of a metaclass: on which thread, in which thread group, in which order, and which metaclass. */
    @CompileStatic
    static final class Creation {
        final String thread = Thread.currentThread().name
        final String group = Thread.currentThread().threadGroup?.name
        final int sequence
        final int identity
        final String kind

        Creation(int sequence, MetaClass metaClass) {
            this.sequence = sequence
            this.identity = System.identityHashCode(metaClass)
            this.kind = metaClass.getClass().simpleName
        }
    }

    /** Records each metaclass created of the classes it is given. */
    @CompileStatic
    static final class RecordingHandle {

        final Set<String> names
        final Map<String, List<Creation>> created = new ConcurrentHashMap<>()
        final AtomicInteger sequence = new AtomicInteger()

        private RecordingHandle(Collection<Class> classes) {
            names = ConcurrentHashMap.newKeySet()
            names.addAll(classes*.name)
        }

        static RecordingHandle install(Collection<Class> classes) {
            RecordingHandle recording = new RecordingHandle(classes)
            GroovySystem.metaClassRegistry.metaClassCreationHandle = new MetaClassRegistry.MetaClassCreationHandle() {
                @Override
                protected MetaClass createNormalMetaClass(Class theClass, MetaClassRegistry registry) {
                    recording.record(theClass, super.createNormalMetaClass(theClass, registry))
                }
            }
            recording
        }

        static RecordingHandle installExpando(Collection<Class> classes) {
            RecordingHandle recording = new RecordingHandle(classes)
            ExpandoMetaClass.enableGlobally()
            GroovySystem.metaClassRegistry.metaClassCreationHandle = new ExpandoMetaClassCreationHandle() {
                @Override
                protected MetaClass createNormalMetaClass(Class theClass, MetaClassRegistry registry) {
                    recording.record(theClass, super.createNormalMetaClass(theClass, registry))
                }
            }
            recording
        }

        MetaClass record(Class type, MetaClass metaClass) {
            if (names.contains(type.name)) {
                created.computeIfAbsent(type.name) { String name -> new CopyOnWriteArrayList<Creation>() }
                        .add(new Creation(sequence.incrementAndGet(), metaClass))
            }
            metaClass
        }

        List<Creation> creations(Class type) {
            created.getOrDefault(type.name, [])
        }

        List<Creation> all() {
            created.values().collectMany { List<Creation> each -> each }
        }

        List<String> threadsOf(Collection<Class> classes) {
            classes.collectMany { Class type -> creations(type)*.thread }.unique()
        }

        List<Integer> sequenceOf(Collection<Class> classes) {
            classes.collect { Class type -> creations(type)[0].sequence }
        }

        /** Waits until the metaclass of each of the given classes has been created, and tells whether it was. */
        boolean awaitCreated(Collection<Class> classes, long timeoutMillis) {
            long deadline = System.currentTimeMillis() + timeoutMillis
            while (!classes.every { Class type -> !creations(type).empty }) {
                if (System.currentTimeMillis() > deadline) {
                    return false
                }
                Thread.sleep(5)
            }
            true
        }
    }
}

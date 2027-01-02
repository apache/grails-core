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
package grails.boot.config

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import groovy.transform.CompileStatic

import ch.qos.logback.classic.Level

import org.springframework.aot.AotDetector
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.aot.AbstractAotProcessor
import org.springframework.core.SpringProperties
import org.springframework.core.env.MapPropertySource
import org.springframework.core.metrics.StartupStep

import grails.boot.StartupTask
import grails.config.Settings
import grails.core.ArtefactHandler
import grails.core.GrailsApplication
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.testing.support.LogCapture
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Covers {@code grails.classScan.parallel}: the class files of an application are read, and its artefact classes
 * loaded, on threads of their own while its plugins are loaded, and the application registers the same artefacts, in
 * the same order, with the same bean definitions and the same failures, as without the setting. An application processed
 * ahead of time, or running on what that generated, reads them on the thread that starts it, and a line says why.
 *
 * <p>Each case starts its application classes from a class loader of its own (see {@link ParallelScanClassLoader}),
 * which defines the classes of the fixtures itself and records the thread each was loaded on, so that the classes are
 * loaded afresh, as they are when an application starts.</p>
 */
class ParallelClassScanSpec extends Specification {

    private static final String APPLICATION = 'org.apache.grails.core.parallelscan.app'

    private static final String ARTEFACTS = APPLICATION + '.artefacts'

    private static final String BROKEN = 'org.apache.grails.core.parallelscan.broken'

    private static final List<String> LOADED_ARTEFACTS = ['ParallelScanBookService', 'ParallelScanAuthorService', 'ParallelScanLoanService',
            'ParallelScanMemberService', 'ParallelScanShelfService', 'ParallelScanFineService', 'ParallelScanBookController',
            'ParallelScanAuthorController', 'ParallelScanLoanController', 'ParallelScanBook', 'ParallelScanAuthor', 'ParallelScanLoan',
            'ParallelScanMember', 'ParallelScanHelper'].collect { String name -> ARTEFACTS + '.' + name }.asImmutable()

    private static final Map<String, Object> PARALLEL_SCAN = [(Settings.CLASS_SCAN_PARALLEL): 'true'].asImmutable()

    private static final Map<String, Object> WARMUP = [(Settings.GROOVY_METACLASS_WARMUP): 'true'].asImmutable()

    List<AnnotationConfigApplicationContext> contexts = []

    void setup() {
        ParallelScanRecorder.clear()
    }

    void cleanup() {
        contexts.reverseEach { AnnotationConfigApplicationContext context -> context.close() }
        Holders.clear()
        Environment.setInitializing(false)
    }

    void 'without the setting, the thread that starts the application reads the class files, and no other thread is started'() {
        given:
            ParallelScanClassLoader loader = new ParallelScanClassLoader()

        when:
            AnnotationConfigApplicationContext context = start(loader, APPLICATION, 'ParallelScanApplication', [:])

        then: 'the artefact classes were loaded by the starting thread, and the enum an annotation names initialized there'
            LOADED_ARTEFACTS.every { String name -> loader.loadedBy(name) == Thread.currentThread().name }
            ParallelScanRecorder.initializedBy('ParallelScanLevel') == Thread.currentThread().name

        and:
            ParallelScanRecorder.scanThreadsSeen.empty
            scanThreads().empty
            registration(context).artefacts.Service.size() == 6
    }

    void 'with the setting, the class files are read, and the artefact classes loaded, on threads of their own, without initializing them'() {
        given:
            ParallelScanClassLoader loader = new ParallelScanClassLoader()

        when:
            AnnotationConfigApplicationContext context = start(loader, APPLICATION, 'ParallelScanApplication', PARALLEL_SCAN)

        then: 'every artefact class was loaded on one of the threads'
            LOADED_ARTEFACTS.every { String name -> loader.loadedBy(name)?.startsWith(ParallelClassScan.THREAD_NAME_PREFIX) }

        and: 'reading the annotations of a class file initialized the enum they name on one of the threads'
            ParallelScanRecorder.initializedBy('ParallelScanLevel').startsWith(ParallelClassScan.THREAD_NAME_PREFIX)

        and: 'no artefact class was initialized on them: a service is initialized by the starting thread as it registers it'
            ParallelScanRecorder.initializedBy('ParallelScanBookService') == Thread.currentThread().name

        and: 'a class file without a grails annotation was read, but its class was not loaded'
            loader.loadedBy(ARTEFACTS + '.ParallelScanPlain') == null

        and: 'the application registered its artefacts, and no thread of the scan outlives the start'
            registration(context).artefacts.Service.size() == 6
            registration(context).artefacts.Controller.size() == 3
            registration(context).artefacts.Domain.size() == 4
            scanThreads().empty
    }

    @Unroll
    void 'with the setting, the thread that starts the application reads the class files, and a line says why, when the application #how'() {
        given:
            ParallelScanClassLoader loader = new ParallelScanClassLoader()
            SpringProperties.setProperty(flag, 'true')
            LogCapture log = new LogCapture(ParallelClassScan, Level.INFO)

        when:
            AnnotationConfigApplicationContext context = start(loader, APPLICATION, 'ParallelScanApplication', PARALLEL_SCAN)

        then: 'the artefact classes were loaded by the starting thread, and no thread of the scan was started'
            LOADED_ARTEFACTS.every { String name -> loader.loadedBy(name) == Thread.currentThread().name }
            ParallelScanRecorder.scanThreadsSeen.empty
            scanThreads().empty
            registration(context).artefacts.Service.size() == 6

        and:
            log.events*.formattedMessage == [
                    "${Settings.CLASS_SCAN_PARALLEL} is on, but no thread of its own reads the class files of the application: ${why}".toString()]

        cleanup:
            log?.close()
            SpringProperties.setProperty(flag, null)

        where:
            how                                                    | flag                                | why
            'is processed ahead of time'                           | AbstractAotProcessor.AOT_PROCESSING | 'the application is being processed ahead of time'
            'runs on the bean definitions generated ahead of time' | AotDetector.AOT_ENABLED             | 'the application runs on the bean definitions generated ahead of time'
    }

    void 'with #description, the application registers the same artefacts in the same order, and the same bean definitions, as without'() {
        given: 'the same classes for both starts, so that the order of the sets they are found in is the same'
            ParallelScanClassLoader loader = new ParallelScanClassLoader()

        when: 'the application starts with the setting, loading its classes afresh, and then without it'
            AnnotationConfigApplicationContext withSettings = start(loader, APPLICATION, 'ParallelScanApplication', settings)
            Map<String, Object> registered = registration(withSettings)
            withSettings.close()
            AnnotationConfigApplicationContext without = start(loader, APPLICATION, 'ParallelScanApplication', [:])

        then:
            registered.artefacts == registration(without).artefacts
            registered.beans == registration(without).beans

        and: 'the beans the application defines name each artefact class, in the order it registered them'
            registered.beans.findAll { String bean -> bean.startsWith('Service:') }.size() == 6

        where:
            description                      | settings
            'the parallel class scan'        | PARALLEL_SCAN
            'the metaclass warm-up'          | WARMUP
            'the scan and the warm-up'       | PARALLEL_SCAN + WARMUP
    }

    void 'start after start, with the scan and the warm-up, the application registers what it registers without them'() {
        when: 'the application starts with both settings on classes loaded afresh, then without them on the same classes, again and again'
            List<Boolean> same = (1..15).collect {
                ParallelScanClassLoader loader = new ParallelScanClassLoader()
                AnnotationConfigApplicationContext withSettings = start(loader, APPLICATION, 'ParallelScanApplication', PARALLEL_SCAN + WARMUP)
                Map<String, Object> registered = registration(withSettings)
                withSettings.close()
                AnnotationConfigApplicationContext without = start(loader, APPLICATION, 'ParallelScanApplication', [:])
                Map<String, Object> expected = registration(without)
                without.close()
                registered == expected && LOADED_ARTEFACTS.every { String name -> loader.loadedBy(name).startsWith(ParallelClassScan.THREAD_NAME_PREFIX) }
            }

        then:
            same.every()
            scanThreads().empty
    }

    void 'a class that cannot be loaded fails the start with the same error with the setting as without, met by the starting thread'() {
        when:
            String without = startFailure(new ParallelScanClassLoader([BROKEN + '.artefacts.ParallelScanMissingBase'] as Set<String>), [:])
            String with = startFailure(new ParallelScanClassLoader([BROKEN + '.artefacts.ParallelScanMissingBase'] as Set<String>), PARALLEL_SCAN)

        then:
            with == without
            without.startsWith('NoClassDefFoundError')
            without.contains('ParallelScanMissingBase')

        and:
            scanThreads().empty
    }

    void 'an application class that #description is scanned by the thread that starts it, with the setting'() {
        given:
            ParallelScanClassLoader loader = new ParallelScanClassLoader()

        when:
            AnnotationConfigApplicationContext context = start(loader, APPLICATION, applicationClass, PARALLEL_SCAN)

        then:
            LOADED_ARTEFACTS.every { String name -> loader.loadedBy(name) == Thread.currentThread().name }
            ParallelScanRecorder.scanThreadsSeen.empty
            registration(context).artefacts.Service.size() == 6

        where:
            description                           | applicationClass
            'overrides classes()'                 | 'ParallelScanOverridingApplication'
            'scans more than the application'     | 'ParallelScanUnlimitedApplication'
    }

    void 'the application class is asked for its package names #when the plugins are loaded, #setting'() {
        given:
            ParallelScanClassLoader loader = new ParallelScanClassLoader()
            Class<?> applicationClass = loader.loadClass(APPLICATION + '.ParallelScanRecordingApplication')
            Class<?> recordingPlugin = pluginClass(loader, '''
                class ParallelScanRecordingGrailsPlugin extends grails.plugins.Plugin {
                    def version = '1.0'
                    ParallelScanRecordingGrailsPlugin() {
                        org.apache.grails.core.parallelscan.app.ParallelScanRecordingApplication.EVENTS.add('pluginMade@' + Thread.currentThread().name)
                    }
                }
            ''')

        when:
            start(loader, APPLICATION, 'ParallelScanRecordingApplication', settings, [recordingPlugin])
            List<String> events = applicationClass.EVENTS as List<String>
            String starting = Thread.currentThread().name

        then: 'every time on the thread that starts the application'
            events.findAll { String event -> event.startsWith('packageNames') }.every { String event -> event == 'packageNames@' + starting }

        and:
            (events.findIndexOf { String event -> event.startsWith('packageNames') } < events.lastIndexOf('pluginMade@' + starting)) == before

        where:
            settings      | before | when     | setting
            [:]           | false  | 'after'  | 'without the setting'
            PARALLEL_SCAN | true   | 'before' | 'with the setting'
    }

    void 'a start that fails while the class files are read stops the threads that read them'() {
        given: 'class files that take a while to load, and a plugin that fails to load once a thread of the scan loads one'
            ParallelScanClassLoader loader = new ParallelScanClassLoader([] as Set<String>, 20)
            Class<?> failingPlugin = pluginClass(loader, '''
                class ParallelScanFailingGrailsPlugin extends grails.plugins.Plugin {
                    def version = '1.0'
                    static boolean discovered
                    ParallelScanFailingGrailsPlugin() {
                        if (discovered) {
                            // the plugins are loaded right after the scan starts, long before its threads have listed the
                            // class files, so the start is failed only once one of them is loading a class
                            if (!grails.boot.config.ParallelScanRecorder.awaitScanThreadLoading()) {
                                throw new IllegalStateException('no thread of the scan began to load a class')
                            }
                            throw new IllegalStateException('the plugin fails to load on purpose')
                        }
                        discovered = true
                    }
                }
            ''')

        when:
            start(loader, APPLICATION, 'ParallelScanApplication', PARALLEL_SCAN, [failingPlugin])

        then:
            Throwable failure = thrown()
            causes(failure).any { Throwable cause -> cause.message == 'the plugin fails to load on purpose' }

        and: 'the thread that was loading a class finished it, and none of the threads is left'
            !ParallelScanRecorder.scanThreadsSeen.empty
            scanThreads().empty
    }

    void 'the work of the threads is reported as startup tasks, with an item for each class file, and the wait for it'() {
        given: 'class files that take a while to load, so that the starting thread waits for them'
            ParallelScanClassLoader loader = new ParallelScanClassLoader([] as Set<String>, 20)
            BufferingApplicationStartup startup = new BufferingApplicationStartup(10_000)

        when:
            start(loader, APPLICATION, 'ParallelScanApplication', PARALLEL_SCAN, [ScanReuseGrailsPlugin], startup)
            List<StartupStep> steps = startup.bufferedTimeline.events*.startupStep

        then: 'each thread that read class files reported a task'
            List<StartupStep> tasks = steps.findAll { StartupStep step ->
                step.name == StartupTask.TASK_STEP && tag(step, StartupTask.DESCRIPTION_TAG) == ParallelClassScan.DESCRIPTION
            }
            !tasks.empty
            tasks.every { StartupStep step -> tag(step, StartupTask.THREAD_TAG).startsWith(ParallelClassScan.THREAD_NAME_PREFIX) }

        and: 'with an item for each class file of the fixtures'
            steps.findAll { StartupStep step -> step.name == StartupTask.ITEM_STEP && tag(step, StartupTask.ITEM_TAG)?.startsWith('ParallelScan') }*.tags
                    .collect { Iterable<StartupStep.Tag> tags -> tags.find { StartupStep.Tag t -> t.key == StartupTask.ITEM_TAG }.value }
                    .containsAll(['ParallelScanBookService.class', 'ParallelScanPlain.class'])

        and: 'the starting thread reported its wait for them'
            steps.any { StartupStep step ->
                step.name == StartupTask.WAIT_STEP && tag(step, StartupTask.DESCRIPTION_TAG) == ParallelClassScan.DESCRIPTION &&
                        tag(step, StartupTask.THREAD_TAG) == Thread.currentThread().name
            }
    }

    /**
     * Starts the given application class of the fixtures in a context assembled by hand, as GrailsApp would: the plugin
     * discovery is promoted, the application class is stashed as a source and registered, and the early registration
     * phase is installed through its real entry point.
     */
    private AnnotationConfigApplicationContext start(ParallelScanClassLoader loader, String packageName, String applicationClassName,
            Map<String, Object> settings, List<Class<?>> plugins = [ScanReuseGrailsPlugin], BufferingApplicationStartup startup = null) {
        Class<?> applicationClass = loader.loadClass(packageName + '.' + applicationClassName)
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        contexts << context
        context.classLoader = loader
        if (startup != null) {
            context.applicationStartup = startup
        }
        context.environment.propertySources.addFirst(new MapPropertySource('parallelScanSettings', settings))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(plugins as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [applicationClass] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(applicationClass)
        context.refresh()
        context
    }

    /** What the start of the application whose class cannot be loaded failed with: the class of each cause, and the last message. */
    private String startFailure(ParallelScanClassLoader loader, Map<String, Object> settings) {
        try {
            start(loader, BROKEN, 'ParallelScanBrokenApplication', settings)
            return 'none'
        }
        catch (Throwable failure) {
            List<Throwable> chain = causes(failure)
            return chain*.getClass()*.simpleName.join('>') + ': ' + chain.last().message
        }
        finally {
            Holders.clear()
            Environment.setInitializing(false)
        }
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> chain = []
        for (Throwable cause = failure; cause != null && !chain.contains(cause); cause = cause.cause) {
            chain << cause
        }
        chain
    }

    /** The artefacts the application registered, by type in the order registered, and its bean definitions in order. */
    private static Map<String, Object> registration(AnnotationConfigApplicationContext context) {
        GrailsApplication application = context.getBean(GrailsApplication)
        Map<String, List<String>> artefacts = new TreeMap<>()
        for (ArtefactHandler handler : application.artefactHandlers) {
            artefacts[handler.type] = application.getArtefacts(handler.type)*.fullName.findAll { String name -> name.startsWith('org.apache.grails.core.parallelscan.') }
        }
        List<String> beans = context.beanFactory.beanDefinitionNames.collect { String name ->
            name + '=' + context.beanFactory.getBeanDefinition(name).beanClassName
        }
        [artefacts: artefacts, beans: beans]
    }

    private static Class<?> pluginClass(ClassLoader parent, String source) {
        new GroovyClassLoader(parent).parseClass(source)
    }

    private static String tag(StartupStep step, String key) {
        step.tags.find { StartupStep.Tag each -> each.key == key }?.value
    }

    private static List<String> scanThreads() {
        Thread.allStackTraces.keySet().findAll { Thread thread -> thread.alive && thread.name.startsWith(ParallelClassScan.THREAD_NAME_PREFIX) }*.name
    }
}

/**
 * Records, for the fixtures of {@link ParallelClassScanSpec}, the thread each static initializer ran on, and every thread
 * of the scan seen loading a class.
 */
@CompileStatic
final class ParallelScanRecorder {

    private static final Map<String, String> INITIALIZED = new ConcurrentHashMap<>()

    static final List<String> scanThreadsSeen = new CopyOnWriteArrayList<String>()

    /** Counted down when a thread of the scan begins to load a class. */
    private static volatile CountDownLatch scanThreadLoading = new CountDownLatch(1)

    private ParallelScanRecorder() {
    }

    /** Records that the current thread begins to load a class, when it is a thread of the scan. */
    static void loading() {
        if (Thread.currentThread().name.startsWith(ParallelClassScan.THREAD_NAME_PREFIX)) {
            scanThreadLoading.countDown()
        }
    }

    /**
     * Waits until a thread of the scan begins to load a class, for at most thirty seconds.
     *
     * @return whether one did
     */
    static boolean awaitScanThreadLoading() {
        scanThreadLoading.await(30, TimeUnit.SECONDS)
    }

    static void initialized(String what) {
        INITIALIZED.putIfAbsent(what, Thread.currentThread().name)
    }

    static String initializedBy(String what) {
        INITIALIZED.get(what)
    }

    static void loaded(String thread) {
        if (thread.startsWith(ParallelClassScan.THREAD_NAME_PREFIX)) {
            scanThreadsSeen.add(thread)
        }
    }

    static void clear() {
        INITIALIZED.clear()
        scanThreadsSeen.clear()
        scanThreadLoading = new CountDownLatch(1)
    }
}

/**
 * Defines the classes of the fixtures of {@link ParallelClassScanSpec} itself, as a class loader of an application
 * does, records the thread each was loaded on, and can leave some out, as missing from the class path, or take a while
 * to load each. Like the class loaders applications run on, it loads different classes on several threads at once.
 */
@CompileStatic
class ParallelScanClassLoader extends ClassLoader {

    static {
        ClassLoader.registerAsParallelCapable()
    }

    private static final String DEFINED = 'org.apache.grails.core.parallelscan.'

    private final Map<String, String> loadedBy = new ConcurrentHashMap<>()

    private final Set<String> missing

    private final long millisPerClass

    ParallelScanClassLoader(Set<String> missing = [] as Set<String>, long millisPerClass = 0) {
        super(ParallelScanClassLoader.classLoader)
        this.missing = missing
        this.millisPerClass = millisPerClass
    }

    /** The name of the thread the class of the given name was loaded on, or {@code null} when it was not loaded. */
    String loadedBy(String name) {
        loadedBy.get(name)
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith(DEFINED)) {
            return super.loadClass(name, resolve)
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name)
            if (loaded == null) {
                if (missing.contains(name)) {
                    throw new ClassNotFoundException(name)
                }
                byte[] bytes
                InputStream classFile = parent.getResourceAsStream(name.replace('.', '/') + '.class')
                if (classFile == null) {
                    throw new ClassNotFoundException(name)
                }
                try {
                    bytes = classFile.readAllBytes()
                }
                finally {
                    classFile.close()
                }
                ParallelScanRecorder.loading()
                if (millisPerClass > 0) {
                    Thread.sleep(millisPerClass)
                }
                loaded = defineClass(name, bytes, 0, bytes.length)
                loadedBy.put(name, Thread.currentThread().name)
                ParallelScanRecorder.loaded(Thread.currentThread().name)
            }
            if (resolve) {
                resolveClass(loaded)
            }
            return loaded
        }
    }
}

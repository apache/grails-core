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
import java.util.concurrent.atomic.AtomicInteger

import groovy.transform.CompileStatic

import org.springframework.aot.AotDetector
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.SpringProperties

import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.aot.ArtefactClassesBeanFactoryInitializationAotProcessor
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.scanreuse.app.domain.ScanReuseArtefact
import org.apache.grails.core.scanreuse.other.OtherScanReuseArtefact
import spock.lang.Specification

/**
 * Covers the class path scan of an application running once while its context starts.
 *
 * <p>{@code classes()} is asked twice while a Grails application starts: by the early plugin registration
 * phase, on an instance of the application class it creates, and by the {@code grailsApplicationPostProcessor}
 * bean method, on the instance Spring creates. Each answer scanned the packages of the application, opening
 * and parsing every class file in them.</p>
 *
 * <p>The application classes here are defined by a class loader that counts the classes loaded through it,
 * and the contexts load their classes through it too. A scan loads each artefact it finds through the class
 * loader of the application class when it is limited to the application, and through the class loader of the
 * context when it is not, so the loads of an artefact count the scans that read its package.</p>
 */
class ApplicationClassScanReuseSpec extends Specification {

    private static final String APPLICATION_PACKAGE = 'org.apache.grails.core.scanreuse.app'

    ScanCountingClassLoader loader = new ScanCountingClassLoader(APPLICATION_PACKAGE)
    List<AnnotationConfigApplicationContext> contexts = []

    void cleanup() {
        // a child context is closed before its parent
        contexts.reverseEach { it.close() }
        SpringProperties.setProperty(AotDetector.AOT_ENABLED, null)
        Holders.clear()
        Environment.setInitializing(false)
    }

    void 'a starting application scans its package once for the two times it is asked for its classes (limitScanningToApplication: #limited)'() {
        given:
            AnnotationConfigApplicationContext context = grailsApplication(application)

        when:
            context.refresh()

        then: 'the package was scanned once'
            loader.timesLoaded(ScanReuseArtefact) == 1

        and: 'what the scan found answered the grailsApplicationPostProcessor bean too'
            scanned(context.getBean(GrailsApplicationPostProcessor).classes) == [ScanReuseArtefact] as Set

        where:
            application                     | limited
            'ScanReuseApplication'          | true
            'ClassPathScanReuseApplication' | false
    }

    void 'an application that overrides classes() is asked both times, and each answer starts from what the scan found'() {
        given:
            AnnotationConfigApplicationContext context = grailsApplication('ClassesOverridingApplication')
            Class<?> application = loader.loadClass("${APPLICATION_PACKAGE}.ClassesOverridingApplication")

        when:
            context.refresh()

        then: 'the early registration phase and the grailsApplicationPostProcessor bean each asked the application class'
            application.ANSWERS.size() == 2

        and: 'each was given what the scan found, not what the one before had added to it'
            application.SCANNED.collect { scanned(it) } == [[ScanReuseArtefact] as Set, [ScanReuseArtefact] as Set]

        and: 'each answered with what it added'
            application.ANSWERS.every { it.contains(application) }
            scanned(context.getBean(GrailsApplicationPostProcessor).classes) == [ScanReuseArtefact, application] as Set

        and: 'the package was scanned once'
            loader.timesLoaded(ScanReuseArtefact) == 1
    }

    void 'an application that names other packages than its own has them scanned once (#application)'() {
        given:
            AnnotationConfigApplicationContext context = grailsApplication(application)

        when:
            context.refresh()

        then:
            loader.timesLoaded(OtherScanReuseArtefact) == 1
            loader.timesLoaded(ScanReuseArtefact) == 0
            scanned(context.getBean(GrailsApplicationPostProcessor).classes) == [OtherScanReuseArtefact] as Set

        where:
            application << ['PackageNamesApplication', 'PackagesApplication']
    }

    void 'an application class whose instances name different packages has the packages of each scanned'() {
        given: 'an application class whose first instance names its own package and whose later ones name another'
            AnnotationConfigApplicationContext context = grailsApplication('ChangingPackageNamesApplication')

        when:
            context.refresh()

        then: 'each package was scanned for the instance that named it'
            loader.timesLoaded(ScanReuseArtefact) == 1
            loader.timesLoaded(OtherScanReuseArtefact) == 1

        and: 'the grailsApplicationPostProcessor bean was answered from the package its instance named'
            scanned(context.getBean(GrailsApplicationPostProcessor).classes) == [OtherScanReuseArtefact] as Set
    }

    void 'an application class whose instances scan differently has each of them scan'() {
        given: 'an application class whose first instance limits the scan to the application and whose later ones do not'
            AnnotationConfigApplicationContext context = grailsApplication('ChangingScanningApplication')

        when:
            context.refresh()

        then:
            loader.timesLoaded(ScanReuseArtefact) == 2
    }

    void 'two contexts of the same application class each scan it once'() {
        given:
            AnnotationConfigApplicationContext first = grailsApplication('ScanReuseApplication')
            AnnotationConfigApplicationContext second = grailsApplication('ScanReuseApplication')

        when:
            first.refresh()
            second.refresh()

        then:
            loader.timesLoaded(ScanReuseArtefact) == 2
    }

    void 'an application started in a child context scans its classes once (#application)'() {
        given: 'a started parent context with beans the application shares'
            AnnotationConfigApplicationContext parent = new AnnotationConfigApplicationContext()
            contexts << parent
            parent.classLoader = loader
            parent.refresh()

        and: 'the application in a child context of it'
            AnnotationConfigApplicationContext child = grailsApplication(application)
            child.parent = parent

        when:
            child.refresh()

        then:
            loader.timesLoaded(ScanReuseArtefact) == 1
            scanned(child.getBean(GrailsApplicationPostProcessor).classes) == [ScanReuseArtefact] as Set

        and: 'neither context keeps anything of the scan'
            !child.beanFactory.containsSingleton(ApplicationClassScanCache.BEAN_NAME)
            !parent.beanFactory.containsSingleton(ApplicationClassScanCache.BEAN_NAME)

        where:
            application << ['ScanReuseApplication', 'ClassPathScanReuseApplication']
    }

    void 'a started application scans each time it is asked, as it did before it started'() {
        given:
            AnnotationConfigApplicationContext context = grailsApplication('ScanReuseApplication')
            context.refresh()

        expect: 'nothing of the scan is kept once the context has started'
            !context.beanFactory.containsSingleton(ApplicationClassScanCache.BEAN_NAME)

        when: 'the application is asked twice more'
            GrailsAutoConfiguration application = context.getBean(GrailsAutoConfiguration)
            Collection<Class> first = application.classes()
            Collection<Class> second = application.classes()

        then: 'each answer scanned the package'
            loader.timesLoaded(ScanReuseArtefact) == 3
            scanned(first) == [ScanReuseArtefact] as Set
            scanned(second) == [ScanReuseArtefact] as Set
    }

    void 'an application asked outside of a starting context scans each time (context refreshed: #refreshed)'() {
        given: 'an application class given a context the early registration phase does not run for'
            AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
            contexts << context
            context.classLoader = loader
            if (refreshed) {
                context.refresh()
            }
            GrailsAutoConfiguration application = (GrailsAutoConfiguration) loader
                    .loadClass("${APPLICATION_PACKAGE}.ScanReuseApplication").getDeclaredConstructor().newInstance()
            application.applicationContext = context

        when:
            application.classes()
            application.classes()

        then:
            loader.timesLoaded(ScanReuseArtefact) == 2

        where:
            refreshed << [false, true]
    }

    void 'a start that fails #when leaves nothing of the scan behind'() {
        given:
            AnnotationConfigApplicationContext context = grailsApplication('ScanReuseApplication', plugin)
            if (failingBean) {
                context.registerBean('failsToStart', ScanReuseFailingBean)
            }

        when:
            context.refresh()

        then:
            thrown(Exception)
            !context.beanFactory.containsSingleton(ApplicationClassScanCache.BEAN_NAME)

        where:
            when                                       | plugin                        | failingBean
            'in the early registration phase'          | ScanReuseThrowingGrailsPlugin | false
            'after the early registration phase ended' | ScanReuseGrailsPlugin         | true
    }

    void 'an application that reads the artefacts written down ahead of time does not scan'() {
        given: 'a start from generated code, with the artefacts found when it was generated'
            SpringProperties.setProperty(AotDetector.AOT_ENABLED, 'true')
            AnnotationConfigApplicationContext context = grailsApplication('ScanReuseApplication')
            context.beanFactory.registerSingleton(ArtefactClassesBeanFactoryInitializationAotProcessor.BEAN_NAME,
                    [ScanReuseArtefact] as Class<?>[])

        when:
            context.refresh()

        then: 'both answers are what was written down'
            context.getBean(GrailsApplicationPostProcessor).classes as List == [ScanReuseArtefact]
            loader.timesLoaded(ScanReuseArtefact) == 0

        and:
            !context.beanFactory.containsSingleton(ApplicationClassScanCache.BEAN_NAME)
    }

    /**
     * A context that starts the given application class as a Grails application: the plugin discovery is
     * promoted, the application class is stashed as {@code GrailsApp} stashes its sources and registered, and
     * the early registration phase is installed through its real entry point.
     */
    private AnnotationConfigApplicationContext grailsApplication(String applicationClassName, Class<?> pluginClass = ScanReuseGrailsPlugin) {
        Class<?> applicationClass = loader.loadClass("${APPLICATION_PACKAGE}.${applicationClassName}")
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        contexts << context
        context.classLoader = loader
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([pluginClass] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [applicationClass] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(applicationClass)
        context
    }

    /**
     * The classes of the packages the application classes here scan, without the ones other specs in the same
     * JVM had the Grails compiler transform, which every answer includes.
     */
    private static Set<Class> scanned(Object classes) {
        (classes as List<Class>).findAll { Class cls -> cls.name.startsWith('org.apache.grails.core.scanreuse.') } as Set<Class>
    }
}

/**
 * Defines the classes of one package itself, and counts the classes loaded through it by name.
 *
 * <p>The application classes of the package are defined here rather than by the class loader of the spec,
 * so that what a scan limited to the application loads through the class loader of the application class
 * is loaded through this one. The classes of every other package, sub-packages included, come from the class
 * loader of the spec.</p>
 */
@CompileStatic
class ScanCountingClassLoader extends ClassLoader {

    private final String definedPackage
    private final Map<String, AtomicInteger> loads = new ConcurrentHashMap<String, AtomicInteger>()

    ScanCountingClassLoader(String definedPackage) {
        super(ScanCountingClassLoader.classLoader)
        this.definedPackage = definedPackage + '.'
    }

    int timesLoaded(Class<?> type) {
        loads.get(type.name)?.get() ?: 0
    }

    @Override
    Class<?> loadClass(String name) throws ClassNotFoundException {
        loads.computeIfAbsent(name) { String ignored -> new AtomicInteger() }.incrementAndGet()
        super.loadClass(name)
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith(definedPackage) || name.indexOf('.', definedPackage.length()) >= 0) {
            return super.loadClass(name, resolve)
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name)
            if (loaded == null) {
                byte[] bytes
                try (InputStream classFile = parent.getResourceAsStream(name.replace('.', '/') + '.class')) {
                    if (classFile == null) {
                        throw new ClassNotFoundException(name)
                    }
                    bytes = classFile.readAllBytes()
                }
                loaded = defineClass(name, bytes, 0, bytes.length)
            }
            return loaded
        }
    }
}

class ScanReuseGrailsPlugin extends Plugin {

    def version = '1.0'
}

class ScanReuseThrowingGrailsPlugin extends Plugin {

    def version = '1.0'

    @Override
    Closure doWithSpring() {
        { -> throw new IllegalStateException('fails in doWithSpring') }
    }
}

class ScanReuseFailingBean {

    ScanReuseFailingBean() {
        throw new IllegalStateException('fails to start')
    }
}

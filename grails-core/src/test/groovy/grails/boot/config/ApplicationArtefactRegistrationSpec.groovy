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

import org.springframework.context.annotation.AnnotationConfigApplicationContext

import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.core.artefact.ServiceArtefactHandler
import spock.lang.Specification

/**
 * Covers how often each class of an application is made into an artefact while the application starts.
 *
 * <p>The early plugin registration phase registers the classes of the application as artefacts, and the
 * {@code grailsApplicationPostProcessor} bean registers those of the classes it is given that the phase did not.
 * Registering a class makes a {@link GrailsClass} of it, which reads the static properties of the class, here the
 * {@code transactional} property of a service, read through a getter that counts.</p>
 */
class ApplicationArtefactRegistrationSpec extends Specification {

    AnnotationConfigApplicationContext context

    void setup() {
        RegistrationCountingService.READS.set(0)
        LateRegistrationService.READS.set(0)
        ClassAddingApplication.CREATED.set(0)
        ArtefactRegistrationGrailsPlugin.DEFINED_WITH.clear()
    }

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
    }

    void 'each class of the application is made into an artefact once while the application starts'() {
        given:
            context = grailsApplication(RegistrationApplication)

        when:
            context.refresh()
            GrailsApplication grailsApplication = context.getBean(GrailsApplication.APPLICATION_ID, GrailsApplication)
            GrailsClass service = grailsApplication.getArtefact(ServiceArtefactHandler.TYPE, RegistrationCountingService.name)

        then: 'its static properties were read once'
            RegistrationCountingService.READS.get() == 1

        and: 'the artefact the plugins defined their beans with is the one the application keeps'
            service != null
            service.is(ArtefactRegistrationGrailsPlugin.DEFINED_WITH[RegistrationCountingService.name])

        and: 'the application lists it once'
            grailsApplication.getArtefacts(ServiceArtefactHandler.TYPE).findAll { it.clazz == RegistrationCountingService }.size() == 1
            grailsApplication.allClasses.findAll { it == RegistrationCountingService }.size() == 1
    }

    void 'a class the application adds when it is asked for its classes again is made into an artefact once as well'() {
        given: 'an application class whose first instance leaves out a class its later ones add'
            context = grailsApplication(ClassAddingApplication)

        when:
            context.refresh()
            GrailsApplication grailsApplication = context.getBean(GrailsApplication.APPLICATION_ID, GrailsApplication)

        then: 'the early phase registered the class the first instance gave it, the post-processor the one added later'
            ClassAddingApplication.CREATED.get() == 2
            grailsApplication.getArtefact(ServiceArtefactHandler.TYPE, RegistrationCountingService.name) != null
            grailsApplication.getArtefact(ServiceArtefactHandler.TYPE, LateRegistrationService.name) != null

        and: 'each was made into an artefact once'
            RegistrationCountingService.READS.get() == 1
            LateRegistrationService.READS.get() == 1

        and: 'the plugins defined their beans before the class added later was registered'
            ArtefactRegistrationGrailsPlugin.DEFINED_WITH.keySet() == [RegistrationCountingService.name] as Set
    }

    /**
     * A context that starts the given application class as a Grails application: the plugin discovery is
     * promoted, the application class is stashed as {@code GrailsApp} stashes its sources and registered, and
     * the early registration phase is installed through its real entry point.
     */
    private static AnnotationConfigApplicationContext grailsApplication(Class<?> applicationClass) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([ArtefactRegistrationGrailsPlugin] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [applicationClass] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(applicationClass)
        context
    }
}

/**
 * Records the service artefacts the application has while the plugins define their beans, as a plugin that
 * defines a bean for each does.
 */
class ArtefactRegistrationGrailsPlugin extends Plugin {

    static final Map<String, GrailsClass> DEFINED_WITH = new ConcurrentHashMap<String, GrailsClass>()

    def version = '1.0'

    @Override
    Closure doWithSpring() {
        { ->
            for (GrailsClass service in grailsApplication.getArtefacts(ServiceArtefactHandler.TYPE)) {
                DEFINED_WITH.put(service.fullName, service)
            }
        }
    }
}

class RegistrationApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        new ArrayList<Class>([RegistrationCountingService])
    }
}

/**
 * Gives the class of a later service only from its second instance on, as an application class that works out its
 * classes differently each time it is asked may.
 */
class ClassAddingApplication extends GrailsAutoConfiguration {

    static final AtomicInteger CREATED = new AtomicInteger()

    private final int instance = CREATED.getAndIncrement()

    @Override
    Collection<Class> classes() {
        instance == 0 ? new ArrayList<Class>([RegistrationCountingService]) : new ArrayList<Class>([RegistrationCountingService, LateRegistrationService])
    }
}

class RegistrationCountingService {

    static final AtomicInteger READS = new AtomicInteger()

    static Boolean getTransactional() {
        READS.incrementAndGet()
        false
    }
}

class LateRegistrationService {

    static final AtomicInteger READS = new AtomicInteger()

    static Boolean getTransactional() {
        READS.incrementAndGet()
        false
    }
}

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

import org.springframework.context.annotation.AnnotationConfigApplicationContext

import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.scanreuse.app.domain.ScanReuseArtefact
import spock.lang.Specification

/**
 * Covers the class path scan of an application running once while a context no initializer was applied to starts.
 *
 * <p>In such a context, one assembled by hand from the application class or one whose configuration imports it, the
 * early plugin registration phase runs from the import selector of the application class, as Spring reads that
 * class, rather than ahead of every configuration class. It asks {@code classes()} as it does elsewhere, and so does
 * the {@code grailsApplicationPostProcessor} bean method afterwards.</p>
 *
 * <p>The classes are counted as {@link ApplicationClassScanReuseSpec} counts them: the loads of an artefact count the
 * scans that read its package.</p>
 */
class HandBuiltContextClassScanReuseSpec extends Specification {

    private static final String APPLICATION_PACKAGE = 'org.apache.grails.core.scanreuse.app'

    ScanCountingClassLoader loader = new ScanCountingClassLoader(APPLICATION_PACKAGE)
    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
    }

    void 'an application in a context assembled by hand scans its package once (#source)'() {
        given:
            context = assembledByHand(source)

        when:
            context.refresh()

        then: 'the package was scanned once'
            loader.timesLoaded(ScanReuseArtefact) == 1

        and: 'what the scan found answered the grailsApplicationPostProcessor bean too'
            scanned(context.getBean(GrailsApplicationPostProcessor).classes) == [ScanReuseArtefact] as Set

        and: 'nothing of the scan is kept once the context has started'
            !context.beanFactory.containsSingleton(ApplicationClassScanCache.BEAN_NAME)

        where:
            source << ['ScanReuseApplication', 'ClassPathScanReuseApplication', 'ScanReuseImportingConfiguration']
    }

    void 'a start assembled by hand that fails after the early registration phase leaves nothing of the scan behind'() {
        given:
            context = assembledByHand('ScanReuseApplication')
            context.registerBean('failsToStart', ScanReuseFailingBean)

        when:
            context.refresh()

        then:
            thrown(Exception)
            !context.beanFactory.containsSingleton(ApplicationClassScanCache.BEAN_NAME)
    }

    /**
     * A context assembled by hand from the given class of the application package: the plugin discovery is
     * registered, and nothing is stashed and no initializer applied, so the early registration phase runs from the
     * import selector of the application class, whether the given class is the application class or imports it.
     */
    private AnnotationConfigApplicationContext assembledByHand(String sourceClassName) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.classLoader = loader
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([ScanReuseGrailsPlugin] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.register(loader.loadClass("${APPLICATION_PACKAGE}.${sourceClassName}"))
        context
    }

    /**
     * The classes of the application package's artefacts, without the ones other specs in the same JVM had the
     * Grails compiler transform, which every answer includes.
     */
    private static Set<Class> scanned(Object classes) {
        (classes as List<Class>).findAll { Class cls -> cls.name.startsWith('org.apache.grails.core.scanreuse.') } as Set<Class>
    }
}

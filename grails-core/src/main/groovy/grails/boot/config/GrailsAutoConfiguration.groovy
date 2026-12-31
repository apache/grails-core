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

import groovy.transform.CompileStatic

import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.aot.AotDetector
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.util.ClassUtils

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor.StartupScans
import grails.boot.config.tools.ClassPathScanner
import grails.config.Config
import grails.core.GrailsApplication
import grails.core.GrailsApplicationClass
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.aot.ArtefactClassesBeanFactoryInitializationAotProcessor
import org.grails.spring.aop.autoproxy.GroovyAwareAutoProxyCreators

/**
 * A base class for configurations that bootstrap a Grails application
 *
 * @since 3.0
 * @author Graeme Rocher
 *
 */
@CompileStatic
// WARNING: Never add logging to the source of this class, early initialization causes problems
class GrailsAutoConfiguration implements GrailsApplicationClass, ApplicationContextAware {

    static {
        // CoreGrailsPlugin does this again when it registers the creator, which is what covers a
        // Spring Boot application that uses Grails modules without extending this class
        GroovyAwareAutoProxyCreators.registerWithAopConfigUtils()
    }

    ApplicationContext applicationContext

    /**
     * @return A post processor that uses the {@link grails.plugins.GrailsPluginManager} to configure the {@link org.springframework.context.ApplicationContext}
     */
    @Bean
    GrailsApplicationPostProcessor grailsApplicationPostProcessor(PluginDiscovery pluginDiscovery) {
        return new GrailsApplicationPostProcessor(this, applicationContext, pluginDiscovery, classes() as Class[])
    }

    /**
     * The classes that constitute the Grails application.
     *
     * <p>The context is set before this is asked, on both paths that ask it: the early registration
     * phase sets it on the instance it creates, and the {@code @Bean} method below is invoked on
     * this configuration class after Spring has applied {@link ApplicationContextAware}. It has to
     * be -- the scan below resolves its resources through the context, and did so before any of
     * this was written -- so reading a singleton from it here adds no ordering that was not
     * already relied upon.</p>
     *
     * @return The classes that constitute the Grails application
     */
    Collection<Class> classes() {
        Collection<Class> written = artefactsWrittenDownAheadOfTime()
        if (written != null) {
            return written
        }

        Class<?> source = ClassUtils.getUserClass(getClass())
        boolean limited = limitScanningToApplication()
        Collection<String> names = packageNames()
        Collection<Class> classes = new LinkedHashSet<>(scannedClasses(source, limited, names))
        // Never shared between calls: a class can be transformed after the class path was scanned
        classes.addAll(ApplicationArtefactScanner.loadTransformedClasses(source.classLoader))
        return classes
    }

    private Collection<Class> scannedClasses(Class<?> source, boolean limited, Collection<String> names) {
        if (applicationContext instanceof ConfigurableApplicationContext) {
            def scans = ((ConfigurableApplicationContext) applicationContext).beanFactory.getSingleton(StartupScans.name)
            if (scans instanceof StartupScans) {
                return scans.scan(source, limited, names, () -> scanClasses(source, limited, names))
            }
        }
        return scanClasses(source, limited, names)
    }

    private Collection<Class> scanClasses(Class<?> source, boolean limited, Collection<String> names) {
        def scanner = new ClassPathScanner()
        return limited ? scanner.scan(source, names) : scanner.scan(new PathMatchingResourcePatternResolver(applicationContext), names)
    }

    /**
     * The artefacts written down while the application's code was generated, or {@code null} where
     * nothing was written down and they are to be found the usual ways.
     *
     * <p>Both usual ways need something an image does not have: one walks the classpath, the other
     * reads a list the compile-time transform builds as it goes, which is empty in anything the
     * transform did not itself compile. So an image found no artefacts at all, and an application
     * could only start by naming its own -- a list to keep in step with itself forever after.</p>
     *
     * <p>They were found while the code was generated, on an ordinary JVM where both ways work, and
     * left here.</p>
     */
    protected Collection<Class> artefactsWrittenDownAheadOfTime() {
        if (applicationContext == null || !AotDetector.useGeneratedArtifacts()) {
            return null
        }
        // Read from the bean factory rather than through getAutowireCapableBeanFactory(), which
        // refuses a context that has not been refreshed. This is asked while the definitions are
        // still being contributed, which is why the classes are left as a singleton in the first
        // place, and asking must not depend on how far the context has got.
        Object written = applicationContext instanceof ConfigurableApplicationContext
                ? ((ConfigurableApplicationContext) applicationContext).beanFactory
                        .getSingleton(ArtefactClassesBeanFactoryInitializationAotProcessor.BEAN_NAME)
                : null
        written instanceof Class[] ? Arrays.asList((Class[]) written) : null
    }

    /**
     * Whether classpath scanning should be limited to the application and not dependent JAR files. Users can override this method to enable more broad scanning
     * at the cost of startup time.
     *
     * @return True if scanning should be limited to the application and should not include dependant JAR files
     */
    protected boolean limitScanningToApplication() {
        return true
    }

    /**
     * @return The packages to scan
     */
    Collection<Package> packages() {
        def thisPackage = getClass().package
        thisPackage ? [ thisPackage ] : new ArrayList<Package>()
    }

    /**
     * @return The package names to scan. Delegates to {@link #packages()} by default
     */
    Collection<String> packageNames() {
        packages().collect { Package p -> p.name }
    }

    @Override
    Closure doWithSpring() { null }

    @Override
    void doWithDynamicMethods() {
        // no-op
    }

    @Override
    void doWithApplicationContext() {
        // no-op
    }

    @Override
    void onConfigChange(Map<String, Object> event) {
        // no-op
    }

    @Override
    void onStartup(Map<String, Object> event) {
        // no-op
    }

    @Override
    void onShutdown(Map<String, Object> event) {
        // no-op
    }

    GrailsApplication getGrailsApplication() {
        applicationContext.getBean(GrailsApplication)
    }

    Config getConfig() {
        grailsApplication.config
    }

}

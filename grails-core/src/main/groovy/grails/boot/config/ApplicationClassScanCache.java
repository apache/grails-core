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
package grails.boot.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.metrics.ApplicationStartup;

import grails.boot.StartupWait;

/**
 * Keeps what the class path scan of {@link GrailsAutoConfiguration#classes()} found while a context
 * starts, so that the class files of the application are read once per start.
 *
 * <p>{@code classes()} is asked twice while a Grails application starts, on two instances of the
 * application class: by {@link GrailsEarlyPluginRegistrationPostProcessor}, on an instance it creates to
 * register the artefacts before the plugins register their beans, and by the
 * {@code grailsApplicationPostProcessor} bean method, on the instance Spring creates. The two instances
 * share nothing but the context, so the first scan is kept in the bean factory of the context and the
 * second is answered with a copy of it. An application class that overrides {@code classes()} is still
 * asked both times.</p>
 *
 * <p>A scan is reused only for the same application class, the same package names and the same answer of
 * {@code limitScanningToApplication()}; anything else is scanned. The early registration phase registers the
 * cache before it asks and removes it when the context is refreshed, and a refresh that fails destroys it
 * with the other singletons, so nothing is kept once the context has started. A context the early phase did
 * not run for has no cache, and every call scans.</p>
 *
 * <p>With {@link grails.config.Settings#CLASS_SCAN_PARALLEL}, the early phase starts scanning the class files on threads
 * of their own (see {@link ParallelClassScan}) and the first call with the same application class, package names and
 * answer of {@code limitScanningToApplication()} waits for that scan instead of scanning. When that scan failed or was
 * stopped, the call scans as it would without it.</p>
 */
final class ApplicationClassScanCache {

    static final String BEAN_NAME = "grailsApplicationClassScanCache";

    private static final Logger LOG = LoggerFactory.getLogger(ApplicationClassScanCache.class);

    @SuppressWarnings("rawtypes")
    private final Map<List<Object>, Set<Class>> scans = new ConcurrentHashMap<>();

    /** The scans running on other threads, by what they scan, until they are asked for. */
    private final Map<List<Object>, Scanning> scanning = new ConcurrentHashMap<>();

    private ApplicationClassScanCache() {
    }

    /**
     * Keeps the scans of the context whose bean factory this is until {@link #close} is called, or until the
     * bean factory destroys its singletons.
     */
    static void open(ConfigurableListableBeanFactory beanFactory) {
        if (!beanFactory.containsSingleton(BEAN_NAME)) {
            beanFactory.registerSingleton(BEAN_NAME, new ApplicationClassScanCache());
        }
    }

    /**
     * Drops the scans kept for the context whose bean factory this is.
     */
    static void close(ConfigurableListableBeanFactory beanFactory) {
        if (beanFactory instanceof DefaultSingletonBeanRegistry singletonRegistry) {
            singletonRegistry.destroySingleton(BEAN_NAME);
        }
    }

    /**
     * The cache of the given context itself, never that of a parent, or {@code null} where there is none. A
     * context that is not active is not starting, and some cannot be asked for their bean factory then.
     */
    static ApplicationClassScanCache of(ApplicationContext applicationContext) {
        if (!(applicationContext instanceof ConfigurableApplicationContext context) || !context.isActive()) {
            return null;
        }
        return context.getBeanFactory().getSingleton(BEAN_NAME) instanceof ApplicationClassScanCache cache ? cache : null;
    }

    /**
     * A copy of what the scan of the given application class found, scanning the first time it is asked.
     *
     * @param scan the scan, run only when none is kept for the same application class, package names and
     *     answer of {@code limitScanningToApplication()}
     */
    @SuppressWarnings("rawtypes")
    Collection<Class> scanOnce(Class<?> applicationClass, Collection<String> packageNames,
            boolean limitedToApplication, Supplier<Collection<Class>> scan) {
        // the names are copied before the scan, which may change the collection it is given
        List<Object> key = keyOf(applicationClass, packageNames, limitedToApplication);
        Set<Class> found = scans.get(key);
        if (found == null) {
            Collection<Class> scannedElsewhere = awaitScanning(key);
            found = new HashSet<>(scannedElsewhere != null ? scannedElsewhere : scan.get());
            scans.put(key, found);
        }
        return new HashSet<>(found);
    }

    /** What a scan is kept by: the application class, the package names and the answer of limitScanningToApplication(). */
    static List<Object> keyOf(Class<?> applicationClass, Collection<String> packageNames, boolean limitedToApplication) {
        return Arrays.asList(applicationClass, new ArrayList<>(packageNames), limitedToApplication);
    }

    /**
     * Keeps a scan of the class files of the given application class that runs on other threads, for the first call
     * of {@link #scanOnce} with the same application class, package names and answer of
     * {@code limitScanningToApplication()} to wait for.
     *
     * @param key what the scan scans, as {@link #keyOf} makes it
     * @param applicationClass the application class scanned
     * @param scan the classes of the class files the scan keeps, in the order of the files
     * @param startup the application startup to report a wait for the scan to
     * @param recorded whether anything records the start
     */
    void scanning(List<Object> key, Class<?> applicationClass, Future<? extends Collection<? extends Class<?>>> scan,
            ApplicationStartup startup, boolean recorded) {
        scanning.put(key, new Scanning(applicationClass, scan, startup, recorded));
    }

    /**
     * What the scan running on other threads for the given key found, together with the classes the Grails compiler
     * listed while it compiled in this JVM, as the scan of {@code classes()} finds them; or {@code null} when no scan
     * runs for the key, or it failed or was stopped.
     */
    @SuppressWarnings("rawtypes")
    private Collection<Class> awaitScanning(List<Object> key) {
        Scanning running = scanning.remove(key);
        if (running == null) {
            return null;
        }
        Collection<? extends Class<?>> scanned = running.await();
        if (scanned == null) {
            return null;
        }
        return ApplicationArtefactScanner.withTransformedClasses(running.applicationClass, new ArrayList<Class>(scanned));
    }

    /** A scan running on other threads. */
    private record Scanning(Class<?> applicationClass, Future<? extends Collection<? extends Class<?>>> scan,
            ApplicationStartup startup, boolean recorded) {

        /** What the scan found, once it is done, or {@code null} when it failed or was stopped. */
        Collection<? extends Class<?>> await() {
            StartupWait wait = recorded && !scan.isDone() ? StartupWait.start(startup, ParallelClassScan.DESCRIPTION) : null;
            try {
                return scan.get();
            }
            catch (ExecutionException | CancellationException e) {
                LOG.debug("The class files of [{}] are scanned again, since the scan on other threads did not finish", applicationClass.getName(), e);
                return null;
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            finally {
                if (wait != null) {
                    wait.close();
                }
            }
        }
    }
}

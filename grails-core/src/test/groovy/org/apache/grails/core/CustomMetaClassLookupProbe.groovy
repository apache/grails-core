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

import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Supplier

import groovy.transform.CompileStatic

/**
 * The main class of the JVM {@link CustomMetaClassLookupSpec} starts for each case. It loads a Groovy
 * runtime, Spring and Grails of their own, from this JVM's class path and the entries given after
 * the scenario name, in a class loader that records every custom metaclass Groovy looks up, and runs
 * {@link CustomMetaClassLookupScenario} there. Its own JVM, because a Groovy runtime stays reachable
 * from the JDK's classes once it has run, so a second one in the test JVM would never be collected.
 */
@CompileStatic
class CustomMetaClassLookupProbe {

    static final String RESULT_PREFIX = 'probe.'

    static void main(String[] args) {
        List<URL> urls = System.getProperty('java.class.path').split(File.pathSeparator)
                .collect { String entry -> new File(entry).toURI().toURL() }
        for (String entry : args.drop(1)) {
            urls.add(new File(entry).toURI().toURL())
        }
        RecordingClassLoader loader = new RecordingClassLoader(urls as URL[])
        Thread.currentThread().contextClassLoader = loader
        try {
            Class<?> scenario = loader.loadClass(CustomMetaClassLookupScenario.name)
            Map<String, String> result = (Map<String, String>) scenario.getMethod('run', String).invoke(null, args[0])
            result.each { String key, String value -> System.out.println("${RESULT_PREFIX}${key}=${value}") }
            System.out.flush()
            System.exit(0)
        }
        catch (Throwable t) {
            t.printStackTrace()
            System.exit(1)
        }
    }

    /**
     * Loads every class itself, with only the JDK's above it, and keeps the name of each custom
     * metaclass it is asked for. Groovy looks one up with {@code Class.forName} from its own classes,
     * which asks the class loader that defined them: this one.
     */
    static class RecordingClassLoader extends URLClassLoader implements Supplier<List<String>> {

        private final List<String> customMetaClassLookups = new CopyOnWriteArrayList<>()

        RecordingClassLoader(URL[] urls) {
            super(urls, ClassLoader.platformClassLoader)
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith('groovy.runtime.metaclass.')) {
                customMetaClassLookups.add(name)
            }
            super.loadClass(name, resolve)
        }

        @Override
        List<String> get() {
            customMetaClassLookups
        }
    }
}

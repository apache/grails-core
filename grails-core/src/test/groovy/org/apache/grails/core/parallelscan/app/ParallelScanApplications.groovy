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
package org.apache.grails.core.parallelscan.app

import java.util.concurrent.CopyOnWriteArrayList

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import grails.boot.config.GrailsAutoConfiguration
import grails.core.GrailsApplication
import grails.core.GrailsClass

/*
 * The application classes of the specs of the parallel class scan, in a package outside the grails packages, so that
 * the applications other specs start never take the artefact classes below for theirs.
 */

/**
 * An application class as most are: it scans its own package, limited to the application. Its beans name each artefact
 * in the order the application registered them, so that two starts can be compared by their bean definitions.
 */
@CompileStatic
class ParallelScanApplication extends GrailsAutoConfiguration {

    @Override
    @CompileDynamic
    Closure doWithSpring() {
        GrailsApplication application = grailsApplication
        return { ->
            for (String type in ['Service', 'Controller', 'Domain']) {
                for (GrailsClass artefact in application.getArtefacts(type)) {
                    "${type}:${artefact.fullName}"(String, artefact.fullName)
                }
            }
        }
    }
}

/**
 * Records, with the thread, each time it is asked for its package names, among what the plugins of a start record.
 */
@CompileStatic
class ParallelScanRecordingApplication extends ParallelScanApplication {

    static final List<String> EVENTS = new CopyOnWriteArrayList<String>()

    @Override
    Collection<String> packageNames() {
        EVENTS.add('packageNames@' + Thread.currentThread().name)
        super.packageNames()
    }
}

/**
 * Overrides {@code classes()}, so its classes are scanned on the thread that starts the application.
 */
@CompileStatic
class ParallelScanOverridingApplication extends ParallelScanApplication {

    static final List<String> ASKED_BY = new CopyOnWriteArrayList<String>()

    @Override
    Collection<Class> classes() {
        ASKED_BY.add(Thread.currentThread().name)
        super.classes()
    }
}

/**
 * Scans more than the application, so its classes are scanned on the thread that starts the application.
 */
@CompileStatic
class ParallelScanUnlimitedApplication extends ParallelScanApplication {

    @Override
    protected boolean limitScanningToApplication() {
        false
    }
}

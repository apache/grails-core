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
package org.apache.grails.core.scanreuse.app

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

import groovy.transform.CompileStatic

import grails.boot.config.GrailsAutoConfiguration
import org.apache.grails.core.scanreuse.other.OtherScanReusePackage

/**
 * An application class as most are: it scans its own package, limited to the application.
 */
@CompileStatic
class ScanReuseApplication extends GrailsAutoConfiguration {
}

/**
 * Scans its own package on the class path of the context rather than only in the application.
 */
@CompileStatic
class ClassPathScanReuseApplication extends GrailsAutoConfiguration {

    @Override
    protected boolean limitScanningToApplication() {
        false
    }
}

/**
 * Adds itself to what the scan finds, and records what the scan gave it and what it answered each time.
 */
@CompileStatic
class ClassesOverridingApplication extends GrailsAutoConfiguration {

    static final List<Set<Class>> SCANNED = new CopyOnWriteArrayList<Set<Class>>()
    static final List<Set<Class>> ANSWERS = new CopyOnWriteArrayList<Set<Class>>()

    @Override
    Collection<Class> classes() {
        Collection<Class> classes = super.classes()
        SCANNED.add(new HashSet<Class>(classes))
        classes.add(ClassesOverridingApplication)
        ANSWERS.add(new HashSet<Class>(classes))
        classes
    }
}

/**
 * Names another package than its own by name.
 */
@CompileStatic
class PackageNamesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<String> packageNames() {
        ['org.apache.grails.core.scanreuse.other']
    }
}

/**
 * Names another package than its own by the package.
 */
@CompileStatic
class PackagesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Package> packages() {
        [OtherScanReusePackage.package]
    }
}

/**
 * Names its own package on its first instance and another package on every later one.
 */
@CompileStatic
class ChangingPackageNamesApplication extends GrailsAutoConfiguration {

    static final AtomicInteger CREATED = new AtomicInteger()

    private final int instance = CREATED.getAndIncrement()

    @Override
    Collection<String> packageNames() {
        instance == 0 ? [getClass().package.name] : ['org.apache.grails.core.scanreuse.other']
    }
}

/**
 * Limits the scan to the application on its first instance and scans the class path of the context on
 * every later one.
 */
@CompileStatic
class ChangingScanningApplication extends GrailsAutoConfiguration {

    static final AtomicInteger CREATED = new AtomicInteger()

    private final int instance = CREATED.getAndIncrement()

    @Override
    protected boolean limitScanningToApplication() {
        instance == 0
    }
}

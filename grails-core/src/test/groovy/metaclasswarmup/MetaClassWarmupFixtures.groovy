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

import java.beans.SimpleBeanInfo
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

import groovy.transform.CompileStatic

import org.springframework.boot.autoconfigure.ImportAutoConfiguration

import grails.boot.config.GrailsAutoConfiguration
import grails.metaclasswarmup.Entity
import org.grails.plugins.CoreAutoConfiguration

/*
 * The fixtures are in a package of their own, outside the grails packages, so that the applications other specs
 * start, which find the classes of their packages annotated with a grails annotation, never take them for theirs.
 */

/**
 * Records the static initializers of the fixtures as they run, with the thread each runs on.
 */
@CompileStatic
final class WarmupRecorder {

    static final List<String> INITIALIZED = new CopyOnWriteArrayList<>()

    private WarmupRecorder() {
    }

    static boolean record(String what) {
        INITIALIZED.add(what + '@' + Thread.currentThread().name)
        true
    }

    /** The thread the static initializer of the given fixture ran on, or {@code null} when it has not run. */
    static String initializedBy(String what) {
        String record = INITIALIZED.find { String each -> each.startsWith(what + '@') }
        record?.substring(what.length() + 1)
    }
}

/** The application whose artefact classes are whatever the scenario running gives it. */
@ImportAutoConfiguration([CoreAutoConfiguration])
class MetaClassWarmupApplication extends GrailsAutoConfiguration {

    static volatile List<Class> artefactClasses = []

    @Override
    Collection<Class> classes() {
        WarmupGate.atClasses?.call()
        artefactClasses
    }
}

/** An enum named in the value of an annotation of an artefact class. */
enum WarmupLevel {
    LOW, HIGH

    static {
        WarmupRecorder.record('WarmupLevel')
    }
}

@Retention(RetentionPolicy.RUNTIME)
@interface WarmupMarked {
    WarmupLevel value()
}

abstract class WarmupBaseService {

    static {
        WarmupRecorder.record('WarmupBaseService')
    }

    String createdBy
}

@WarmupMarked(WarmupLevel.HIGH)
class WarmupBookService extends WarmupBaseService {

    static {
        WarmupRecorder.record('WarmupBookService')
    }

    static transactional = false

    String title

    WarmupAuthorService author(WarmupAuthorService author) {
        author
    }
}

class WarmupAuthorService {

    static {
        WarmupRecorder.record('WarmupAuthorService')
    }

    static transactional = false

    String name
}

/** One of two services whose static initializers each need the other's. */
class WarmupCircularOneService {

    static final WarmupCircularTwoService OTHER = new WarmupCircularTwoService()

    static {
        WarmupRecorder.record('WarmupCircularOneService')
    }

    static transactional = false
}

class WarmupCircularTwoService {

    static final WarmupCircularOneService OTHER = new WarmupCircularOneService()

    static {
        WarmupRecorder.record('WarmupCircularTwoService')
    }

    static transactional = false
}

/** A service with bean information of its own, which counts how often the JDK makes it. */
class WarmupBeanService {

    String label
}

@CompileStatic
class WarmupBeanServiceBeanInfo extends SimpleBeanInfo {

    static final AtomicInteger INSTANCES = new AtomicInteger()

    WarmupBeanServiceBeanInfo() {
        INSTANCES.incrementAndGet()
    }
}

@Entity
class WarmupBook {

    static {
        WarmupRecorder.record('WarmupBook')
    }

    String title
}

@Entity
class WarmupAuthor {

    String name
}

/** A class of the application that no artefact handler claims and that is not a domain class. */
class WarmupHelper {

    String value
}

/** An enum named in the value of an annotation of an action of a controller. */
enum WarmupActionLevel {
    ONE

    static {
        WarmupRecorder.record('WarmupActionLevel')
    }
}

@Retention(RetentionPolicy.RUNTIME)
@interface WarmupActionMarked {
    WarmupActionLevel value()
}

/** A controller, whose methods the starting thread reads the annotations of as it registers it. */
class WarmupShelfController {

    @WarmupActionMarked(WarmupActionLevel.ONE)
    def index() {
    }
}

/** An artefact class a plugin provides. */
class WarmupProvidedThing {

    String value
}

/**
 * What the plugin and the artefact handler of the scenarios do, as the scenario running sets it. The plugin and the
 * handler are compiled by the scenario in its own JVM (see {@code MetaClassWarmupScenario#gatePlugin}), since the
 * Grails compiler would otherwise list them in the plugin descriptor and the factories of this source set, which every
 * application the other specs start reads.
 */
@CompileStatic
final class WarmupGate {

    static volatile Closure<?> atPluginConstruction

    static volatile Closure<?> beforeArtefactsRegistered

    static volatile boolean artefactsRegistered

    static volatile Closure<?> atProvidedArtefact

    static volatile Closure<?> atDynamicMethods

    /** Called each time the application class is asked for its classes. */
    static volatile Closure<?> atClasses

    private WarmupGate() {
    }
}

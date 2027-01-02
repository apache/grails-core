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
package grails.boot.config.warmup

import java.beans.SimpleBeanInfo
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

import groovy.transform.CompileStatic

import org.springframework.boot.autoconfigure.ImportAutoConfiguration

import grails.boot.config.GrailsAutoConfiguration
import grails.core.ArtefactHandlerAdapter
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.core.support.GrailsApplicationAware
import grails.plugins.Plugin
import org.grails.core.AbstractGrailsClass
import org.grails.plugins.CoreAutoConfiguration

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
        artefactClasses
    }
}

/** A domain class, as the artefact handler tells one: annotated with an annotation named Entity in a grails package. */
@Retention(RetentionPolicy.RUNTIME)
@interface Entity {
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

/** An enum whose static initializer fails, named in the value of an annotation of an artefact class. */
enum WarmupBrokenLevel {
    ONLY

    static {
        if (!Boolean.getBoolean('warmup.never')) {
            throw new IllegalStateException('the static initializer of WarmupBrokenLevel fails on purpose')
        }
    }
}

@Retention(RetentionPolicy.RUNTIME)
@interface WarmupBrokenMarked {
    WarmupBrokenLevel value()
}

@WarmupBrokenMarked(WarmupBrokenLevel.ONLY)
class WarmupBrokenEnumService {
}

/** An artefact class a plugin provides. */
class WarmupProvidedThing {

    String value
}

/** What the plugin and the artefact handler of the scenarios do, as the scenario running sets it. */
@CompileStatic
final class WarmupGate {

    static volatile Closure<?> atPluginConstruction

    static volatile Closure<?> beforeArtefactsRegistered

    static volatile boolean artefactsRegistered

    static volatile Closure<?> atProvidedArtefact

    static volatile Closure<?> atDynamicMethods

    private WarmupGate() {
    }
}

/**
 * A plugin whose artefact handler lets a scenario act once the plugins are loaded and before the artefact classes are
 * registered, and that provides an artefact class. The plugin itself is also made while the plugins are found, before
 * the application context exists, so it does nothing of its own.
 */
class WarmupGateGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['core']
    def providedArtefacts = [WarmupProvidedThing]

    WarmupGateGrailsPlugin() {
        artefacts.add(new WarmupGateArtefactHandler())
        WarmupGate.atPluginConstruction?.call()
    }

    @Override
    void doWithDynamicMethods() {
        WarmupGate.atDynamicMethods?.call()
    }
}

/**
 * Given the Grails application once the plugins are loaded, and asked whether each class registered is an artefact,
 * it lets a scenario act before the artefact classes are registered, and when the artefact class the plugin provides
 * is registered. It claims no class.
 */
@CompileStatic
class WarmupGateArtefactHandler extends ArtefactHandlerAdapter implements GrailsApplicationAware {

    WarmupGateArtefactHandler() {
        super('WarmupGate', GrailsClass, WarmupGateClass, 'WarmupGate')
    }

    /** Acts the first time only: the Grails application is given its handlers again as the context is refreshed. */
    @Override
    void setGrailsApplication(GrailsApplication grailsApplication) {
        if (!WarmupGate.artefactsRegistered) {
            WarmupGate.artefactsRegistered = true
            WarmupGate.beforeArtefactsRegistered?.call()
        }
    }

    @Override
    boolean isArtefactClass(Class aClass) {
        // compared by identity: comparing classes with == in dynamic Groovy creates their metaclasses
        if (aClass.is(WarmupProvidedThing)) {
            WarmupGate.atProvidedArtefact?.call()
        }
        false
    }
}

class WarmupGateClass extends AbstractGrailsClass {

    WarmupGateClass(Class<?> clazz) {
        super(clazz, 'WarmupGate')
    }
}

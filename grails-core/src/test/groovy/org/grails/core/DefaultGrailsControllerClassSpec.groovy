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
package org.grails.core

import java.lang.instrument.ClassDefinition

import grails.config.Settings
import grails.core.DefaultGrailsApplication
import grails.web.Action
import net.bytebuddy.agent.ByteBuddyAgent
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.Phases
import org.codehaus.groovy.reflection.ClassInfo
import spock.lang.Specification

/**
 * @author James Kleeh
 */
class DefaultGrailsControllerClassSpec extends Specification {

    static final String SINGLETON = "singleton"
    static final String PROTOTYPE = "prototype"
    static final String SESSION = "session"

    void "test getScope when scope is not specified on the controller, but it specified in config"(final String configScopeValue) {
        given:
        def controllerClass = new DefaultGrailsControllerClass(NotSpecifiedController)
        def grailsApplication = new DefaultGrailsApplication()
        grailsApplication.getConfig().put(Settings.CONTROLLERS_DEFAULT_SCOPE, configScopeValue)
        controllerClass.setGrailsApplication(grailsApplication)

        expect: "the configuration value is used"
        controllerClass.getScope() == configScopeValue
        (SINGLETON == configScopeValue) == controllerClass.isSingleton()
        (SINGLETON != configScopeValue) != controllerClass.isSingleton()

        where:
        configScopeValue << [SINGLETON, PROTOTYPE, SESSION]
    }

    void "test getScope when scope is not specified on the controller, and not specified in config"() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(NotSpecifiedController)
        controllerClass.setGrailsApplication(new DefaultGrailsApplication())

        expect: "the default scope is singleton"
        controllerClass.getScope() == SINGLETON
        controllerClass.isSingleton()
    }

    void "test getScope when scope is specified on the controller, and not specified in config"() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(PrototypeController)

        expect:
        controllerClass.getScope() == PROTOTYPE
        !controllerClass.isSingleton()
    }

    void "test getScope when scope is specified both in the controller and config"(final String configScopeValue) {
        given:
        def controllerClass = new DefaultGrailsControllerClass(PrototypeController)
        def grailsApplication = new DefaultGrailsApplication()
        grailsApplication.getConfig().put(Settings.CONTROLLERS_DEFAULT_SCOPE, configScopeValue)
        controllerClass.setGrailsApplication(grailsApplication)

        expect: "controller's setting to have priority"
        controllerClass.getScope() == PROTOTYPE
        !controllerClass.isSingleton()

        where:
        configScopeValue << [SINGLETON, SESSION]
    }

    void "conventions a controller does not declare are looked up without creating its metaclass"() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(ConventionFreeController)

        expect:
        controllerClass.namespace == null
        controllerClass.defaultAction == 'index'
        !controllerClass.hasProperty('lazyInit')
        !controllerClass.isReadableProperty('scaffold')
        controllerClass.getPropertyValue('lazyInit') == null
        ClassInfo.getClassInfo(ConventionFreeController).metaClassForClass == null

        and: 'a declared one is still found, static or not'
        controllerClass.hasProperty('message')
        new DefaultGrailsControllerClass(PrototypeController).hasProperty('scope')
    }

    void "an action that fails throws its own exception from a #description"() {
        when:
        new DefaultGrailsControllerClass(controller).invoke(controller.newInstance(), 'failing')

        then:
        def exception = thrown(IllegalStateException)
        exception.message == 'thrown by the action'

        where:
        description                     | controller
        'public controller'             | ActionsController
        'controller that is not public' | Class.forName('org.grails.core.nonpublic.NonPublicController')
    }

    void "an action of a controller that is not public is invoked"() {
        given:
        def controller = Class.forName('org.grails.core.nonpublic.NonPublicController')

        expect:
        new DefaultGrailsControllerClass(controller).invoke(controller.newInstance(), 'index') == 'answered by a controller that is not public'
    }

    void "the #action action returns #expected"() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(ActionsController)

        expect:
        controllerClass.invoke(new ActionsController(name: 'the controller'), action) == expected

        where:
        action        || expected
        'show'        || 'shown by the controller'
        'count'       || 42
        'nothing'     || null
        'staticModel' || [answeredBy: 'a static action']
    }

    void "the default action is invoked when no action is named"() {
        expect:
        new DefaultGrailsControllerClass(ActionsController).invoke(new ActionsController(name: 'the controller'), null) == 'index of the controller'
    }

    void "an action name that is not an action is rejected"() {
        when:
        new DefaultGrailsControllerClass(ActionsController).invoke(new ActionsController(), 'notAnAction')

        then:
        def exception = thrown(IllegalArgumentException)
        exception.message == 'Invalid action name: notAnAction'
    }

    void "an inherited action runs the code of the controller it is invoked on"() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(OverridingController)
        def controller = new OverridingController()

        expect:
        controllerClass.actions == ['overridden', 'inherited'] as Set
        controllerClass.invoke(controller, 'overridden') == 'overridden by the subclass'
        controllerClass.invoke(controller, 'inherited') == 'inherited from the superclass'
    }

    void 'the static action of the uppermost class wins and inherited default and trait actions remain callable'() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(MixedActionsController)
        def controller = new MixedActionsController()

        expect:
        controllerClass.actions == ['model', 'fromInterface', 'fromTrait', 'inherited', 'overridden'] as Set
        controllerClass.invoke(controller, 'model') == 'parent'
        controllerClass.invoke(controller, 'fromInterface') == 'default'
        controllerClass.invoke(controller, 'fromTrait') == 'trait'
        controllerClass.invoke(controller, 'overridden') == 'overridden by the subclass'
    }

    void 'an action with a single varargs parameter is invoked without arguments'() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(controller)

        expect:
        controllerClass.actions == actions as Set
        controllerClass.defaultAction == defaultAction
        controllerClass.invoke(controller.newInstance(), 'export') == expected

        where:
        controller                  | actions                   | defaultAction || expected
        VarargsController           | ['export']                | 'export'      || 'exported []'
        VarargsChildController      | ['export', 'other']       | 'index'       || 'child exported []'
        InterfaceVarargsController  | ['export']                | 'export'      || 'default export of 0'
    }

    void 'a method annotated as an action that cannot be called without arguments is not an action'() {
        expect:
        new DefaultGrailsControllerClass(UncallableActionsController).actions == ['index'] as Set
    }

    void 'a protected default action is still the default next to a single public action'() {
        given:
        def controllerClass = new DefaultGrailsControllerClass(ProtectedDefaultController)

        expect:
        controllerClass.actions == ['save'] as Set
        controllerClass.defaultAction == 'index'
    }

    void 'the actions of an interface redefined in place are read again when the controller #description'() {
        given: 'an interface that only declares export as an action'
        def loader = new GroovyClassLoader(getClass().classLoader)
        def before = reportClasses('export', implemented)
        def reports = loader.defineClass('Reports', before.Reports)
        loader.defineClass('ExtendedReports', before.ExtendedReports)
        def reportController = loader.defineClass('ReportController', before.ReportController)

        expect:
        assertOnlyAction(reportController, 'export')

        when: 'the annotation moves to print, as a class reloading agent would have it'
        ByteBuddyAgent.install().redefineClasses(new ClassDefinition(reports, reportClasses('print', implemented).Reports))

        then: 'the controller that was already described has the new action'
        assertOnlyAction(reportController, 'print')

        and: 'so has a controller that is loaded afterwards'
        assertOnlyAction(loader.defineClass('FreshReportController', before.FreshReportController), 'print')

        where:
        description                               | implemented
        'implements it'                           | 'Reports'
        'implements an interface that extends it' | 'ExtendedReports'
    }

    void 'an interface action is found next to a private method that needs an absent class when the controller #description'() {
        given: 'a class loader that does not have the optional dependency'
        def loader = new GroovyClassLoader(getClass().classLoader)
        def classes = compile("""
            class OptionalDependency {}

            interface Exports {
                @grails.web.Action
                default String export() { 'export result' }

                private OptionalDependency convert(OptionalDependency dependency) { dependency }
            }

            interface ExtendedExports extends Exports {}

            class ExportController implements $implemented {}
        """)
        def exports = loader.defineClass('Exports', classes.Exports)
        loader.defineClass('ExtendedExports', classes.ExtendedExports)
        def exportController = loader.defineClass('ExportController', classes.ExportController)

        when: 'the types of the private method are resolved'
        exports.getDeclaredMethods()

        then: 'the optional dependency is missing'
        def error = thrown(NoClassDefFoundError)
        error.message == 'OptionalDependency'

        and: 'the public action works without it'
        assertOnlyAction(exportController, 'export')

        where:
        description                               | implemented
        'implements it'                           | 'Exports'
        'implements an interface that extends it' | 'ExtendedExports'
    }

    void 'actions are found below a superclass with a private method that needs an absent class #description'() {
        given: 'a class loader that does not have the optional dependency'
        def loader = new GroovyClassLoader(getClass().classLoader)
        def classes = compile('''
            class OptionalDependency {}

            abstract class HelperController {
                @grails.web.Action
                String index() { 'declared by the superclass' }

                @grails.web.Action
                String inherited() { 'inherited result' }

                private OptionalDependency convert(OptionalDependency dependency) { dependency }
            }

            class OptionalController extends HelperController {
                static namespace = 'admin'
                static scope = 'prototype'

                @Override
                @grails.web.Action
                String index() { 'index result' }
            }
        ''')
        def superclass = loader.defineClass('HelperController', classes.HelperController)
        def controller = loader.defineClass('OptionalController', classes.OptionalController)

        when: 'the types of the private method are resolved'
        superclass.getDeclaredMethods()

        then: 'the optional dependency is missing'
        def error = thrown(NoClassDefFoundError)
        error.message == 'OptionalDependency'

        when: 'the controller is described'
        assert ClassInfo.getClassInfo(controller).metaClassForClass == null
        if (initialized) {
            GroovySystem.metaClassRegistry.getMetaClass(controller)
        }
        def controllerClass = new DefaultGrailsControllerClass(controller)

        then: 'its conventions and actions work without the dependency'
        controllerClass.namespace == 'admin'
        controllerClass.scope == 'prototype'
        controllerClass.defaultAction == 'index'
        controllerClass.actions == ['index', 'inherited'] as Set
        controllerClass.invoke(controller.newInstance(), null) == 'index result'
        controllerClass.invoke(controller.newInstance(), 'index') == 'index result'
        controllerClass.invoke(controller.newInstance(), 'inherited') == 'inherited result'

        where:
        description                   | initialized
        'before there is a metaclass' | false
        'once there is a metaclass'   | true
    }

    private static void assertOnlyAction(Class<?> controller, String action) {
        def controllerClass = new DefaultGrailsControllerClass(controller)
        assert controllerClass.actions == [action] as Set
        assert controllerClass.defaultAction == action
        assert controllerClass.invoke(controller.newInstance(), null) == "$action result"
        assert controllerClass.invoke(controller.newInstance(), action) == "$action result"
    }

    private static Map<String, byte[]> reportClasses(String action, String implemented) {
        compile("""
            interface Reports {
                ${action == 'export' ? '@grails.web.Action' : ''}
                default String export() { 'export result' }

                ${action == 'print' ? '@grails.web.Action' : ''}
                default String print() { 'print result' }
            }

            interface ExtendedReports extends Reports {}

            class ReportController implements $implemented {}

            class FreshReportController implements $implemented {}
        """)
    }

    private static Map<String, byte[]> compile(String source) {
        def unit = new CompilationUnit()
        unit.addSource('Source.groovy', source)
        unit.compile(Phases.CLASS_GENERATION)
        unit.classes.collectEntries { [it.name, it.bytes] }
    }

    static class VarargsController {
        @Action
        String export(String... formats) { "exported $formats" }
    }

    static class VarargsChildController extends VarargsController {
        @Override
        @Action
        String export(String... formats) { "child exported $formats" }

        @Action
        String other() { 'other' }
    }

    static class InterfaceVarargsController implements VarargsActionProvider {}

    static class UncallableActionsController {
        @Action
        String index() { 'index' }

        @Action
        String show(String id) { id }

        @Action
        String list(Integer max, String... formats) { formats }
    }

    static class ProtectedDefaultController {
        @Action
        protected String index() { 'index' }

        @Action
        String save() { 'save' }
    }

    static class StaticActionsController extends OverridingController {
        @Action
        static String model() { 'parent' }

        @Action
        protected String hidden() { 'hidden' }
    }

    static class MixedActionsController extends StaticActionsController implements DefaultActionProvider, TraitActionProvider {
        @Action
        static String model() { 'child' }
    }

    class NotSpecifiedController {
    }

    class PrototypeController {
        static scope = "prototype"
    }

    static class ActionsController {
        String name

        @Action
        String index() {
            "index of ${name}"
        }

        @Action
        String show() {
            "shown by ${name}"
        }

        @Action
        int count() {
            42
        }

        @Action
        void nothing() {
        }

        @Action
        static Map staticModel() {
            [answeredBy: 'a static action']
        }

        @Action
        void failing() {
            throw new IllegalStateException('thrown by the action')
        }

        String notAnAction() {
            'not an action'
        }
    }

    static abstract class BaseController {
        @Action
        String overridden() {
            'declared by the superclass'
        }

        @Action
        String inherited() {
            'inherited from the superclass'
        }
    }

    static class OverridingController extends BaseController {
        @Override
        @Action
        String overridden() {
            'overridden by the subclass'
        }
    }
}

trait TraitActionProvider {
    @Action
    String fromTrait() { 'trait' }
}

class ConventionFreeController {

    String message

    @Action
    def index() {}
}

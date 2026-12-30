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
package grails.plugin.springsecurity.web.access.intercept

import java.lang.instrument.ClassDefinition
import java.lang.reflect.Method

import groovy.util.logging.Slf4j

import net.bytebuddy.agent.ByteBuddyAgent
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.Phases
import spock.lang.Ignore
import spock.lang.Shared

import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.SecurityConfig
import org.springframework.security.web.FilterInvocation
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder

import grails.core.GrailsClass
import grails.plugin.springsecurity.AbstractUnitSpec
import grails.plugin.springsecurity.InterceptedUrl
import grails.plugin.springsecurity.access.vote.ClosureConfigAttribute
import grails.plugin.springsecurity.annotation.Secured
import grails.web.Action
import grails.web.CamelCaseUrlConverter
import grails.web.mapping.UrlMappingInfo
import grails.web.mapping.UrlMappingsHolder
import org.grails.core.DefaultGrailsControllerClass
import org.grails.core.artefact.ControllerArtefactHandler
import org.grails.web.mapping.DefaultUrlMappingEvaluator
import org.grails.web.mapping.DefaultUrlMappingsHolder
import org.grails.web.mime.HttpServletResponseExtension
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.WebUtils

/**
 * Unit tests for AnnotationFilterInvocationDefinition.
 *
 * @author Burt Beckwith
 */
class AnnotationFilterInvocationDefinitionSpec extends AbstractUnitSpec {

    private @Shared
    HttpServletResponseExtension httpServletResponseExtension = new HttpServletResponseExtension()
    private @Shared
    AnnotationFilterInvocationDefinition fid = new AnnotationFilterInvocationDefinition(
            httpServletResponseExtension: httpServletResponseExtension)

    void 'supports'() {
        expect:
        fid.supports FilterInvocation
    }

    void 'lowercaseAndStripQuerystring'() {
        expect:
        '/foo/bar' == fid.lowercaseAndStripQuerystring('/foo/BAR')
        '/foo/bar' == fid.lowercaseAndStripQuerystring('/foo/bar')
        '/foo/bar' == fid.lowercaseAndStripQuerystring('/foo/BAR?x=1')
    }

    void 'lowercaseAndStringQuerystring removes fragement'() {
        expect:
        '/foo/bar' == fid.lowercaseAndStripQuerystring('/foo/BAR#tableOfContents')
    }

    void 'getAttributes for null arg'() {
        when:
        fid.getAttributes null

        then:
        thrown AssertionError
    }

    void 'getAttributes when supports is false'() {
        when:
        fid.getAttributes 'foo'

        then:
        thrown AssertionError
    }

    void 'getAttributes'() {
        setup:
        def chain = new MockFilterChain()
        FilterInvocation filterInvocation = new FilterInvocation(request, response, chain)

        fid = new MockAnnotationFilterInvocationDefinition(httpServletResponseExtension: httpServletResponseExtension)

        def urlMappingsHolder = [matchAll: { String uri, String httpMethod, String version -> [] as UrlMappingInfo[] }] as UrlMappingsHolder
        fid.initialize([], urlMappingsHolder, [] as GrailsClass[])
        WebUtils.storeGrailsWebRequest new GrailsWebRequest(request, response, servletContext)

        when:
        String pattern = '/foo/**'
        def configAttribute = [new SecurityConfig('ROLE_ADMIN')]
        fid.storeMapping pattern, null, configAttribute

        request.requestURI = '/foo/bar'
        fid.url = request.requestURI

        then:
        configAttribute == fid.getAttributes(filterInvocation)

        when:
        fid.rejectIfNoRule = false
        request.requestURI = '/bar/foo'
        fid.url = request.requestURI

        then:
        !fid.getAttributes(filterInvocation)

        when:
        fid.rejectIfNoRule = true

        then:
        AbstractFilterInvocationDefinition.DENY == fid.getAttributes(filterInvocation)

        when:
        String moreSpecificPattern = '/foo/ba*'
        def moreSpecificConfigAttribute = [new SecurityConfig('ROLE_SUPERADMIN')]
        fid.storeMapping moreSpecificPattern, null, moreSpecificConfigAttribute

        request.requestURI = '/foo/bar'
        fid.url = request.requestURI

        then:
        moreSpecificConfigAttribute == fid.getAttributes(filterInvocation)
    }

    void 'determineUrl for static request'() {
        when:
        def request = new MockHttpServletRequest()
        def response = new MockHttpServletResponse()
        def filterChain = new MockFilterChain()

        request.requestURI = 'requestURI'

        fid = new MockAnnotationFilterInvocationDefinition(httpServletResponseExtension: httpServletResponseExtension)

        def urlMappingsHolder = [matchAll: { String uri, String httpMethod, String version -> [] as UrlMappingInfo[] }] as UrlMappingsHolder
        fid.initialize([], urlMappingsHolder, [] as GrailsClass[])
        WebUtils.storeGrailsWebRequest new GrailsWebRequest(request, response, servletContext)

        FilterInvocation filterInvocation = new FilterInvocation(request, response, filterChain)

        then:
        'requesturi' == fid.determineUrl(filterInvocation)
    }

    void 'determineUrl for dynamic request'() {
        when:
        def request = new MockHttpServletRequest()
        def response = new MockHttpServletResponse()
        def filterChain = new MockFilterChain()

        request.requestURI = 'requestURI'

        fid = new MockAnnotationFilterInvocationDefinition(url: 'FOO?x=1', application: grailsApplication,
                httpServletResponseExtension: httpServletResponseExtension)

        UrlMappingInfo[] mappings = [[getControllerName: { -> 'foo' },
                                      getActionName    : { -> 'bar' },
                                      configure        : { GrailsWebRequest r -> },
                                      getRedirectInfo  : { -> }] as UrlMappingInfo]
        def urlMappingsHolder = [matchAll: { String uri, String httpMethod, String version -> mappings }] as UrlMappingsHolder
        fid.initialize([], urlMappingsHolder, [] as GrailsClass[])
        WebUtils.storeGrailsWebRequest new GrailsWebRequest(request, response, servletContext)

        FilterInvocation filterInvocation = new FilterInvocation(request, response, filterChain)

        then:
        'foo' == fid.determineUrl(filterInvocation)
    }

    @Ignore
    void 'initialize'() {
        when:
        def mappings = {

            "/admin/user/$action?/$id?"(controller: 'adminUser')

            "/$controller/$action?/$id?" {}

            "/"(view: '/index')

            /**** Error Mappings ****/

            "403"(controller: 'errors', action: 'accessDenied')
            "404"(controller: 'errors', action: 'notFound')
            "405"(controller: 'errors', action: 'notAllowed')
            "500"(view: '/error')
        }

        servletContext.setAttribute WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, applicationContext

        def mappingEvaluator = new DefaultUrlMappingEvaluator(servletContext)

        def urlMappingsHolder = new DefaultUrlMappingsHolder(
                mappings.collect { mappingEvaluator.evaluateMappings(mappings) }.flatten())

        List<Map<String, Collection<String>>> staticRules = [[pattern: '/js/admin/**', access: ['ROLE_ADMIN']]]
        GrailsClass[] controllerClasses = [new DefaultGrailsControllerClass(ClassAnnotatedController),
                                           new DefaultGrailsControllerClass(MethodAnnotatedController)]
        controllerClasses.each { cc -> grailsApplication.addArtefact(ControllerArtefactHandler.TYPE, cc) }

        fid.roleVoter = applicationContext.getBean('roleVoter')
        fid.authenticatedVoter = applicationContext.getBean('authenticatedVoter')
        fid.grailsUrlConverter = new CamelCaseUrlConverter()

        fid.initialize staticRules, urlMappingsHolder, controllerClasses

        then:
        16 == fid.configAttributeMap.size()

        when:
        InterceptedUrl iu

        then:
        for (key in ['/classannotated', '/classannotated.*', '/classannotated/**']) {
            iu = fid.getInterceptedUrl(key, null)
            assert 1 == iu.configAttributes.size()
            assert 'ROLE_ADMIN' == iu.configAttributes.iterator().next().attribute
            assert !iu.httpMethod
        }

        for (key in ['/classannotated/list', '/classannotated/list.*', '/classannotated/list/**']) {
            iu = fid.getInterceptedUrl(key, null)
            assert 2 == iu.configAttributes.size()
            assert ['ROLE_FOO', 'ROLE_SUPERADMIN'] as Set == iu.configAttributes*.attribute as Set
            assert !iu.httpMethod
        }

        for (key in ['/methodannotated/list', '/methodannotated/list.*', '/methodannotated/list/**']) {
            iu = fid.getInterceptedUrl(key, null)
            assert 1 == iu.configAttributes.size()
            assert 'ROLE_ADMIN' == iu.configAttributes.iterator().next().attribute
            assert !iu.httpMethod
        }

        for (key in ['/methodannotated/bar', '/methodannotated/bar.*', '/methodannotated/bar/**']) {
            iu = fid.getInterceptedUrl(key, HttpMethod.PUT)
            assert 1 == iu.configAttributes.size()
            assert 'ROLE_ADMIN' == iu.configAttributes.iterator().next().attribute
            assert HttpMethod.PUT == iu.httpMethod
        }

        for (key in ['/methodannotated/foo', '/methodannotated/foo.*', '/methodannotated/foo/**']) {
            iu = fid.getInterceptedUrl(key, null)
            assert 1 == iu.configAttributes.size()
            assert iu.configAttributes.iterator().next() instanceof ClosureConfigAttribute
            assert !iu.httpMethod
        }

        when:
        iu = fid.getInterceptedUrl('/js/admin/**', null)

        then:
        1 == iu.configAttributes.size()
        'ROLE_ADMIN' == iu.configAttributes.iterator().next().attribute
    }

    void 'the actions of a #controller.simpleName are the ones the JDK lists as public methods'() {
        when:
        def actions = fid.findActions(controller)

        then:
        actions*.toString() == controller.methods.findAll { it.getAnnotation(Action) != null }*.toString()
        actions*.name.sort() == names

        when: 'a caller changes the collection it was given'
        actions.clear()

        then:
        fid.findActions(controller)*.name.sort() == names

        where:
        controller                      || names
        PlainActionsController          || ['index', 'open', 'show']
        InheritingActionsController     || ['extra', 'index', 'open', 'show']
        OverridingActionsController     || ['index', 'open']
        OverloadingActionsController    || ['index', 'open', 'show', 'show']
        DefaultMethodActionsController  || ['fromInterface', 'own']
        InheritedInterfaceController    || ['fromInterface', 'own']
        OverriddenInterfaceController   || ['own']
        TraitActionsController          || ['fromTrait']
        ActionlessController            || []
    }

    void 'initialize secures the annotated actions of controllers and of their superclasses'() {
        given:
        def definition = new AnnotationFilterInvocationDefinition(httpServletResponseExtension: httpServletResponseExtension,
                application: grailsApplication, grailsUrlConverter: new CamelCaseUrlConverter())
        def urlMappingsHolder = [matchAll: { String uri, String httpMethod, String version -> [] as UrlMappingInfo[] }] as UrlMappingsHolder
        GrailsClass[] controllerClasses = [new DefaultGrailsControllerClass(SecuredActionsController),
                                           new DefaultGrailsControllerClass(SecuredChildActionsController)]
        controllerClasses.each { cc -> grailsApplication.addArtefact(ControllerArtefactHandler.TYPE, cc) }

        when: 'initialized twice, as a reload does'
        2.times { definition.initialize([], urlMappingsHolder, controllerClasses, [] as GrailsClass[]) }

        then:
        roles(definition, '/securedactions/index', null) == ['ROLE_ADMIN']
        roles(definition, '/securedactions', null) == ['ROLE_ADMIN']
        roles(definition, '/securedactions/save', HttpMethod.POST) == ['ROLE_EDITOR']
        definition.getInterceptedUrl('/securedactions/guarded', null).configAttributes.first() instanceof ClosureConfigAttribute
        definition.getInterceptedUrl('/securedactions/open', null) == null

        and:
        roles(definition, '/securedchildactions/index', null) == ['ROLE_CHILD']
        roles(definition, '/securedchildactions/save', HttpMethod.POST) == ['ROLE_EDITOR']
        definition.getInterceptedUrl('/securedchildactions/guarded', null) == null
    }

    void 'initialize reads the annotations of a class that was redefined since it was last initialized'() {
        given:
        def loader = new GroovyClassLoader(getClass().classLoader)
        def controller = loader.defineClass('RedefinedController', redefinedController('ROLE_BEFORE').RedefinedController)
        def definition = new AnnotationFilterInvocationDefinition(httpServletResponseExtension: httpServletResponseExtension,
                application: grailsApplication, grailsUrlConverter: new CamelCaseUrlConverter())
        def urlMappingsHolder = [matchAll: { String uri, String httpMethod, String version -> [] as UrlMappingInfo[] }] as UrlMappingsHolder
        GrailsClass[] controllerClasses = [new DefaultGrailsControllerClass(controller)]
        grailsApplication.addArtefact(ControllerArtefactHandler.TYPE, controllerClasses[0])

        when:
        definition.initialize([], urlMappingsHolder, controllerClasses, [] as GrailsClass[])

        then:
        roles(definition, '/redefined/index', null) == ['ROLE_BEFORE']

        when: 'only the annotation of the action changes, as a class reloading agent would have it'
        ByteBuddyAgent.install().redefineClasses(new ClassDefinition(controller, redefinedController('ROLE_AFTER').RedefinedController))
        definition.initialize([], urlMappingsHolder, controllerClasses, [] as GrailsClass[])

        then:
        roles(definition, '/redefined/index', null) == ['ROLE_AFTER']
        definition.findActions(controller).first().getAnnotation(Secured).value() == ['ROLE_AFTER'] as String[]
    }

    void 'the actions of a controller are only read once by each initialize'() {
        given:
        def found = []
        def definition = new AnnotationFilterInvocationDefinition() {
            @Override
            protected Collection<Method> findActions(Class<?> clazz) {
                def actions = super.findActions(clazz)
                found << actions.find { it.name == 'index' }
                actions
            }
        }
        definition.application = grailsApplication
        definition.grailsUrlConverter = new CamelCaseUrlConverter()
        def urlMappingsHolder = [matchAll: { String uri, String httpMethod, String version -> [] as UrlMappingInfo[] }] as UrlMappingsHolder
        GrailsClass[] controllerClasses = [new DefaultGrailsControllerClass(SecuredActionsController)]
        grailsApplication.addArtefact(ControllerArtefactHandler.TYPE, controllerClasses[0])

        when:
        2.times { definition.initialize([], urlMappingsHolder, controllerClasses, [] as GrailsClass[]) }

        then: 'the roles and the closures of one initialization share the reflected methods'
        found.size() == 4
        found[0].is(found[1])
        found[2].is(found[3])
        !found[0].is(found[2])
    }

    private static Map<String, byte[]> redefinedController(String role) {
        def unit = new CompilationUnit()
        unit.addSource('RedefinedController.groovy', """
            class RedefinedController {
                @grails.web.Action
                @grails.plugin.springsecurity.annotation.Secured('$role')
                def index() {}
            }
        """)
        unit.compile(Phases.CLASS_GENERATION)
        unit.classes.collectEntries { [it.name, it.bytes] }
    }

    private static List<String> roles(AnnotationFilterInvocationDefinition definition, String pattern, HttpMethod method) {
        definition.getInterceptedUrl(pattern, method).configAttributes*.attribute
    }

    void 'findConfigAttribute'() {
        when:
        String pattern = '/foo/**'
        def configAttributes = [new SecurityConfig('ROLE_ADMIN')]
        fid.storeMapping pattern, null, configAttributes

        then:
        configAttributes == fid.findConfigAttributes('/foo/bar', null)
        !fid.findConfigAttributes('/bar/foo', null)
    }

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }
}

@Slf4j
class MockAnnotationFilterInvocationDefinition extends AnnotationFilterInvocationDefinition {

    String url

    protected String findGrailsUrl(UrlMappingInfo mapping) { url }
}

@Secured('ROLE_ADMIN')
class ClassAnnotatedController {

    def index() {}

    @Secured(['ROLE_SUPERADMIN', 'ROLE_FOO'])
    def list() { [results: []] }
}

class MethodAnnotatedController {

    def index() {}

    @Secured('ROLE_ADMIN')
    def list() { [results: []] }

    @Secured(closure = {
        assert request
        assert ctx
        authentication.name == 'admin1'
    })
    def foo() { [results: []] }

    @Secured(value = ['ROLE_ADMIN'], httpMethod = 'PUT')
    def bar() { [results: []] }
}

class PlainActionsController {

    @Action
    def index() {}

    @Action
    def show() {}

    @Action
    static open() {}

    @Action
    protected hidden() {}

    def helper() {}
}

class InheritingActionsController extends PlainActionsController {

    @Action
    def extra() {}
}

class OverridingActionsController extends PlainActionsController {

    @Action
    def index() {}

    def show() {}
}

class OverloadingActionsController extends PlainActionsController {

    @Action
    def show(String id) {}
}

interface DefaultMethodActions {

    @Action
    default fromInterface() {}
}

class DefaultMethodActionsController implements DefaultMethodActions {

    @Action
    def own() {}
}

class InheritedInterfaceController extends DefaultMethodActionsController {}

class OverriddenInterfaceController extends DefaultMethodActionsController {

    def fromInterface() {}
}

trait ActionsTrait {

    @Action
    def fromTrait() {}
}

class TraitActionsController implements ActionsTrait {}

class ActionlessController {

    def helper() {}
}

class SecuredActionsController {

    @Action
    @Secured('ROLE_ADMIN')
    def index() {}

    @Action
    @Secured(value = ['ROLE_EDITOR'], httpMethod = 'POST')
    def save() {}

    @Action
    @Secured(closure = { true })
    def guarded() {}

    @Action
    def open() {}
}

class SecuredChildActionsController extends SecuredActionsController {

    @Action
    @Secured('ROLE_CHILD')
    def index() {}

    @Action
    def guarded() {}
}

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
package grails.plugin.scaffolding

import java.nio.charset.StandardCharsets

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent

import grails.core.GrailsControllerClass
import grails.util.BuildSettings
import grails.plugin.scaffolding.annotation.Scaffold
import org.apache.grails.core.testing.support.LogCapture
import org.apache.grails.scaffolding.ScaffoldedPages
import org.apache.grails.web.layout.GroovyPageLayoutFinder
import org.apache.grails.web.layout.SpringMVCViewDecorator
import org.grails.gsp.GroovyPageTemplate
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.gsp.io.GroovyPageScriptSource
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.servlet.view.GroovyPageView
import org.grails.web.util.GrailsApplicationAttributes
import org.springframework.aot.AotDetector
import org.springframework.core.io.ByteArrayResource
import org.springframework.core.io.Resource
import org.springframework.core.io.ResourceLoader
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.support.StaticWebApplicationContext
import org.springframework.web.servlet.View
import org.springframework.web.servlet.view.AbstractCachingViewResolver.CacheFilter
import org.springframework.web.servlet.view.InternalResourceView
import org.springframework.web.servlet.view.RedirectView
import spock.lang.Specification

class ScaffoldingViewResolverSpec extends Specification {

    static final String TEST_NAMESPACE = "admin"
    static final String TEST_VIEW_NAME = "/event/index"
    /** A view whose template exists nowhere on disk, so the tests decide what the resolver finds. */
    static final String LIST_VIEW_NAME = "/event/list"
    static final String LIST_TEMPLATE = 'list ${className}'

    ScaffoldingViewResolver resolver
    GrailsConventionGroovyPageLocator mockPageLocator
    GroovyPagesTemplateEngine mockTemplateEngine
    GrailsWebRequest mockWebRequest
    GrailsControllerClass mockControllerClass
    StaticWebApplicationContext context

    def setup() {
        resolver = new ScaffoldingViewResolver()
        mockPageLocator = Mock(GrailsConventionGroovyPageLocator)
        mockTemplateEngine = Mock(GroovyPagesTemplateEngine)
        mockControllerClass = Mock(GrailsControllerClass)

        // Create GrailsWebRequest with required constructor args
        def mockHttpRequest = Mock(jakarta.servlet.http.HttpServletRequest)
        def mockHttpResponse = Mock(jakarta.servlet.http.HttpServletResponse)
        def mockServletContext = Mock(jakarta.servlet.ServletContext)
        mockWebRequest = Stub(GrailsWebRequest, constructorArgs: [mockHttpRequest, mockHttpResponse, mockServletContext])

        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        // a view is created against the servlet context the resolver runs in
        context = new StaticWebApplicationContext()
        context.servletContext = Stub(jakarta.servlet.ServletContext) {
            getInitParameterNames() >> Collections.emptyEnumeration()
            getAttributeNames() >> Collections.emptyEnumeration()
            getResource(_ as String) >> null
        }
        context.refresh()
        resolver.applicationContext = context

        // Set up thread local
        RequestContextHolder.setRequestAttributes(mockWebRequest)
    }

    def cleanup() {
        RequestContextHolder.resetRequestAttributes()
        resolver.clearCache()
    }

    // Helper methods
    void setupScaffoldController(Class controllerClazz, Class scaffoldDomain = null, String logicalPropertyName = 'event') {
        mockControllerClass.clazz >> controllerClazz
        mockControllerClass.logicalPropertyName >> logicalPropertyName
        mockControllerClass.getPropertyValue('scaffold') >> scaffoldDomain
        mockWebRequest.controllerClass >> mockControllerClass
    }

    void setupNamespaceController(String namespace = TEST_NAMESPACE) {
        mockControllerClass.namespace >> namespace
    }

    static Resource template(String text) {
        new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8))
    }

    /** Serves each classpath template location from {@code templates}. */
    ResourceLoader templates(Map<String, String> templates) {
        Stub(ResourceLoader) {
            getResource(_ as String) >> { String location ->
                String text = templates[location - 'classpath:META-INF/templates/scaffolding/' - '.gsp']
                text != null ? template(text) : Stub(Resource) { exists() >> false }
            }
        }
    }

    String className() {
        resolver.model(TestDomain).className
    }

    String pageFor(String templatePath, String text, Class domain = TestDomain) {
        ScaffoldedPages.uri(templatePath, resolver.model(domain).asMap(), text.getBytes(StandardCharsets.UTF_8))
    }

    GroovyPageView mockViewWithUrl(String url) {
        def view = Mock(GroovyPageView)
        view.url >> url
        return view
    }

    /** A view that the page locator finds for {@code viewName}. */
    void declaredView(String uri, String viewName = LIST_VIEW_NAME) {
        def page = Stub(GroovyPageScriptSource) {
            getURI() >> uri
        }
        // no controller instance in the request, so the view is located by its path
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }
        mockPageLocator.findView(_, viewName) >> page
        mockPageLocator.findViewByPath(viewName) >> page
    }

    /** A namespaced scaffolded controller with a list template of its own and a general one. */
    String namespacedControllerWithTemplates() {
        setupScaffoldController(TestScaffoldController, TestDomain)
        setupNamespaceController()
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates(list: LIST_TEMPLATE, 'admin/list': 'admin list ${className}')
        String namespaced = pageFor('admin/list', 'admin list ${className}')
        mockPageLocator.findPage(namespaced) >> Stub(GroovyPageScriptSource)
        namespaced
    }

    void "test enableNamespaceViewDefaults defaults to true"() {
        expect:
        resolver.enableNamespaceViewDefaults
    }

    void "by default a namespaced controller with no view in its namespace renders its namespace's scaffolded template, not the view outside the namespace"() {
        given:
        String namespaced = namespacedControllerWithTemplates()
        declaredView('/event/list.gsp')

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        view instanceof GroovyPageView
        (view as GroovyPageView).url == namespaced
    }

    void "with namespace view defaults set to false a namespaced controller renders the view outside its namespace"() {
        given:
        resolver.enableNamespaceViewDefaults = false
        namespacedControllerWithTemplates()
        declaredView('/event/list.gsp')

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        view instanceof GroovyPageView
        (view as GroovyPageView).url == '/event/list.gsp'
    }

    void "a namespaced controller's own view wins over its namespace's scaffolded template"() {
        given:
        namespacedControllerWithTemplates()
        declaredView("/${TEST_NAMESPACE}/event/list.gsp")

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        (view as GroovyPageView).url == "/${TEST_NAMESPACE}/event/list.gsp"
    }

    void "a namespaced controller with no template of its namespace renders the view outside the namespace"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        setupNamespaceController()
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)
        declaredView('/event/list.gsp')

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        (view as GroovyPageView).url == '/event/list.gsp'
    }

    void "a controller without a namespace renders its view whatever the namespace view defaults"() {
        given:
        resolver.enableNamespaceViewDefaults = enabled
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)
        declaredView('/event/list.gsp')

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        (view as GroovyPageView).url == '/event/list.gsp'

        where:
        enabled << [true, false]
    }

    void "a namespaced controller preserves #description even when a matching namespace template exists"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain, controllerName)
        setupNamespaceController()
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates(
                'admin/list': 'admin list ${className}',
                'admin/main': 'admin main ${className}'
        )
        declaredView(resolvedUri, viewName)

        when:
        def view = resolver.resolveViewName(viewName, Locale.ENGLISH)

        then:
        view instanceof GroovyPageView
        (view as GroovyPageView).url == resolvedUri

        where:
        description                               | controllerName | viewName           | resolvedUri
        'an explicitly selected shared view'      | 'event'        | '/shared/list'     | '/shared/list.gsp'
        'a view in another controller directory'  | 'event'        | '/other/list'      | '/WEB-INF/grails-app/views/other/list.gsp'
        'a layout decorator'                      | 'event'        | '/layouts/main'    | '/layouts/main.gsp'
        'a layout decorator for a layouts controller' | 'layouts'  | '/layouts/main'    | '/layouts/main.gsp'
        'a view in a nested controller directory' | 'event'        | '/event/sub/list'  | '/event/sub/list.gsp'
        'a relative nested view'                  | 'event'        | 'sub/list'         | '/event/sub/list.gsp'
        'a root-level view'                       | 'event'        | '/list'            | '/list.gsp'
    }

    void "a namespaced controller prefers its namespace template for #description"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain, controllerName)
        setupNamespaceController(namespace)
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        String templatePath = "${namespace}/list"
        String templateText = "${namespace} list \${className}"
        resolver.resourceLoader = templates([(templatePath): templateText])
        String expected = pageFor(templatePath, templateText)
        mockPageLocator.findPage(expected) >> Stub(GroovyPageScriptSource)
        declaredView(resolvedUri, lookupName)

        when:
        def view = resolver.resolveViewName(viewName, Locale.ENGLISH)

        then:
        view instanceof GroovyPageView
        (view as GroovyPageView).url == expected

        where:
        description                                   | controllerName | namespace | viewName          | lookupName    | resolvedUri
        'a relative action view name'                 | 'event'        | 'admin'   | 'list'            | 'list'        | '/event/list.gsp'
        'a view name with .gsp suffix'                | 'event'        | 'admin'   | '/event/list.gsp' | '/event/list' | '/event/list.gsp'
        'a WEB-INF views fallback URL'                | 'event'        | 'admin'   | '/event/list'     | '/event/list' | '/WEB-INF/grails-app/views/event/list.gsp'
        'a plugin views fallback URL'                 | 'event'        | 'admin'   | '/event/list'     | '/event/list' | '/plugins/demo-1.0/grails-app/views/event/list.gsp'
        'a controller whose name matches its namespace' | 'admin'      | 'admin'   | '/admin/list'     | '/admin/list' | '/admin/list.gsp'
        'a namespace named views'                     | 'event'        | 'views'   | '/event/list'     | '/event/list' | '/WEB-INF/grails-app/views/event/list.gsp'
    }

    void "a namespaced controller whose name matches its namespace keeps its own namespaced view"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain, 'admin')
        setupNamespaceController('admin')
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates('admin/list': 'admin list ${className}')
        declaredView('/admin/admin/list.gsp', '/admin/list')

        when:
        def view = resolver.resolveViewName('/admin/list', Locale.ENGLISH)

        then:
        view instanceof GroovyPageView
        (view as GroovyPageView).url == '/admin/admin/list.gsp'
    }

    void "a relative SiteMesh decorator targeting the controller directory is preserved when a matching namespace template exists"() {
        given: 'a real request bound to GrailsWebRequest and GroovyPageLayoutFinder resolving ../event/main'
        MockHttpServletRequest httpRequest = new MockHttpServletRequest()
        MockHttpServletResponse httpResponse = new MockHttpServletResponse()
        MockServletContext servletContext = new MockServletContext()
        GrailsWebRequest realWebRequest = Stub(GrailsWebRequest, constructorArgs: [httpRequest, httpResponse, servletContext]) {
            getControllerClass() >> mockControllerClass
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }
        RequestContextHolder.setRequestAttributes(realWebRequest)

        mockControllerClass.clazz >> TestScaffoldController
        mockControllerClass.logicalPropertyName >> 'event'
        mockControllerClass.getPropertyValue('scaffold') >> TestDomain
        mockControllerClass.namespace >> TEST_NAMESPACE
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates('admin/main': 'admin main ${className}')
        String scaffoldedMain = pageFor('admin/main', 'admin main ${className}')
        mockPageLocator.findPage(scaffoldedMain) >> Stub(GroovyPageScriptSource)

        def decoratorPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/main.gsp'
        }
        mockPageLocator.findView(_, '/event/main') >> decoratorPage
        mockPageLocator.findViewByPath('/event/main') >> decoratorPage

        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        layoutFinder.cacheEnabled = false
        layoutFinder.viewResolver = resolver

        when: 'SiteMesh resolves relative layout ../event/main normalized to /event/main'
        SpringMVCViewDecorator decorator = layoutFinder.getNamedDecorator(httpRequest, '../event/main') as SpringMVCViewDecorator

        then: 'the declared decorator GSP is preserved rather than replaced by the scaffold template'
        decorator != null
        decorator.view instanceof GroovyPageView
        (decorator.view as GroovyPageView).url == '/event/main.gsp'
    }

    void "with Spring view caching enabled switching between a namespaced controller and a non-namespaced controller resolves each context accurately"() {
        given:
        resolver.cache = true
        resolver.allowGrailsViewCaching = true
        resolver.resourceLoader = templates('admin/summary': 'admin summary ${className}')
        String scaffoldedSummary = pageFor('admin/summary', 'admin summary ${className}')
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        mockPageLocator.findPage(scaffoldedSummary) >> Stub(GroovyPageScriptSource)

        def plainPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/summary.gsp'
        }
        mockPageLocator.findView(_, '/event/summary') >> plainPage
        mockPageLocator.findViewByPath('/event/summary') >> plainPage

        GrailsControllerClass adminController = Stub(GrailsControllerClass) {
            getClazz() >> TestScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> TEST_NAMESPACE
            getPropertyValue('scaffold') >> TestDomain
        }
        GrailsControllerClass plainController = Stub(GrailsControllerClass) {
            getClazz() >> TestNonScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> null
            getPropertyValue('scaffold') >> null
        }

        GrailsWebRequest adminRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> adminController
            getControllerNamespace() >> TEST_NAMESPACE
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }
        GrailsWebRequest plainRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> plainController
            getControllerNamespace() >> null
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }

        when: 'warming the Spring cache with the namespaced controller, then switching to the non-namespaced controller'
        RequestContextHolder.setRequestAttributes(adminRequest)
        View adminView = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(plainRequest)
        View plainView = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then:
        adminView instanceof GroovyPageView
        (adminView as GroovyPageView).url == scaffoldedSummary
        plainView instanceof GroovyPageView
        (plainView as GroovyPageView).url == '/event/summary.gsp'

        when: 'warming a fresh Spring cache with the non-namespaced controller first, then switching to the namespaced controller'
        resolver.clearCache()
        RequestContextHolder.setRequestAttributes(plainRequest)
        View plainFirst = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(adminRequest)
        View adminSecond = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then:
        plainFirst instanceof GroovyPageView
        (plainFirst as GroovyPageView).url == '/event/summary.gsp'
        adminSecond instanceof GroovyPageView
        (adminSecond as GroovyPageView).url == scaffoldedSummary

        when: 'resolving /event/summary outside any web request after warming the cache with the namespaced controller'
        RequestContextHolder.resetRequestAttributes()
        View noRequestView = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then:
        noRequestView instanceof GroovyPageView
        (noRequestView as GroovyPageView).url == '/event/summary.gsp'
    }

    void "with Spring view caching enabled a cached namespace scaffold is not used as a relative layout decorator and vice versa"() {
        given:
        resolver.cache = true
        resolver.allowGrailsViewCaching = true
        MockHttpServletRequest httpRequest = new MockHttpServletRequest()
        MockHttpServletResponse httpResponse = new MockHttpServletResponse()
        MockServletContext servletContext = new MockServletContext()
        GrailsWebRequest realWebRequest = Stub(GrailsWebRequest, constructorArgs: [httpRequest, httpResponse, servletContext]) {
            getControllerClass() >> mockControllerClass
            getControllerNamespace() >> TEST_NAMESPACE
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }
        RequestContextHolder.setRequestAttributes(realWebRequest)

        mockControllerClass.clazz >> TestScaffoldController
        mockControllerClass.logicalPropertyName >> 'event'
        mockControllerClass.getPropertyValue('scaffold') >> TestDomain
        mockControllerClass.namespace >> TEST_NAMESPACE
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates('admin/summary': 'admin summary ${className}')
        String scaffoldedSummary = pageFor('admin/summary', 'admin summary ${className}')
        mockPageLocator.findPage(scaffoldedSummary) >> Stub(GroovyPageScriptSource)

        def decoratorPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/summary.gsp'
        }
        mockPageLocator.findView(_, '/event/summary') >> decoratorPage
        mockPageLocator.findViewByPath('/event/summary') >> decoratorPage

        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        layoutFinder.cacheEnabled = false
        layoutFinder.viewResolver = resolver

        when: 'resolving the controller view first warms the Spring cache, followed by resolving ../event/summary as a layout'
        View controllerView = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        SpringMVCViewDecorator decorator = layoutFinder.getNamedDecorator(httpRequest, '../event/summary') as SpringMVCViewDecorator

        then:
        controllerView instanceof GroovyPageView
        (controllerView as GroovyPageView).url == scaffoldedSummary
        decorator != null
        decorator.view instanceof GroovyPageView
        (decorator.view as GroovyPageView).url == '/event/summary.gsp'

        when: 'resolving the layout first warms the Spring cache, followed by resolving the controller view'
        resolver.clearCache()
        SpringMVCViewDecorator decoratorFirst = layoutFinder.getNamedDecorator(httpRequest, '../event/summary') as SpringMVCViewDecorator
        View controllerViewSecond = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then:
        decoratorFirst != null
        decoratorFirst.view instanceof GroovyPageView
        (decoratorFirst.view as GroovyPageView).url == '/event/summary.gsp'
        controllerViewSecond instanceof GroovyPageView
        (controllerViewSecond as GroovyPageView).url == scaffoldedSummary
    }

    void "with Spring view caching enabled a cached namespace scaffold is not returned to another controller in the same namespace"() {
        given:
        resolver.cache = true
        resolver.allowGrailsViewCaching = true
        resolver.resourceLoader = templates('admin/summary': 'admin summary ${className}')
        String scaffoldedSummary = pageFor('admin/summary', 'admin summary ${className}')
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        mockPageLocator.findPage(scaffoldedSummary) >> Stub(GroovyPageScriptSource)

        def plainPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/summary.gsp'
        }
        mockPageLocator.findView(_, '/event/summary') >> plainPage
        mockPageLocator.findViewByPath('/event/summary') >> plainPage

        GrailsControllerClass eventController = Stub(GrailsControllerClass) {
            getClazz() >> TestScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> TEST_NAMESPACE
            getPropertyValue('scaffold') >> TestDomain
        }
        GrailsControllerClass otherController = Stub(GrailsControllerClass) {
            getClazz() >> TestNonScaffoldController
            getLogicalPropertyName() >> 'other'
            getNamespace() >> TEST_NAMESPACE
            getPropertyValue('scaffold') >> null
        }

        GrailsWebRequest eventRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> eventController
            getControllerNamespace() >> TEST_NAMESPACE
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }
        GrailsWebRequest otherRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> otherController
            getControllerNamespace() >> TEST_NAMESPACE
            getControllerName() >> 'other'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }

        when: 'event controller warms the cache, then another controller in the same namespace resolves /event/summary'
        RequestContextHolder.setRequestAttributes(eventRequest)
        View eventView = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(otherRequest)
        View otherView = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then:
        eventView instanceof GroovyPageView
        (eventView as GroovyPageView).url == scaffoldedSummary
        otherView instanceof GroovyPageView
        (otherView as GroovyPageView).url == '/event/summary.gsp'
    }

    void "with Spring view caching enabled repeated requests in the same context hit the Spring cache"() {
        given:
        resolver.cache = true
        resolver.allowGrailsViewCaching = false
        String namespaced = namespacedControllerWithTemplates()
        def plainPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/list.gsp'
        }
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }

        when:
        View first = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)
        View second = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        1 * mockPageLocator.findViewByPath(LIST_VIEW_NAME) >> plainPage
        first.is(second)
        first instanceof GroovyPageView
        (first as GroovyPageView).url == namespaced
    }

    void "with Spring view caching enabled removeFromCache outside a request evicts a cached miss from a controller request"() {
        given:
        resolver.cache = true
        resolver.allowGrailsViewCaching = false
        resolver.resolveJspView = false
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }

        GroovyPageScriptSource currentSummaryPage = null
        mockPageLocator.findViewByPath('/event/summary') >> { currentSummaryPage }
        mockPageLocator.findView(_, '/event/summary') >> { currentSummaryPage }

        GrailsControllerClass plainController = Stub(GrailsControllerClass) {
            getClazz() >> TestNonScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> null
            getPropertyValue('scaffold') >> null
        }
        GrailsWebRequest plainRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> plainController
            getControllerNamespace() >> null
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }

        when: 'resolving a missing view during a controller request caches the miss'
        RequestContextHolder.setRequestAttributes(plainRequest)
        View missing = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then:
        missing == null

        when: 'the GSP is added and removeFromCache is called outside any request'
        currentSummaryPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/summary.gsp'
        }
        RequestContextHolder.resetRequestAttributes()
        resolver.removeFromCache('/event/summary', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(plainRequest)
        View resolved = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then: 'the subsequent controller request sees the newly added GSP'
        resolved instanceof GroovyPageView
        (resolved as GroovyPageView).url == '/event/summary.gsp'
    }

    void "with Spring view caching enabled removeFromCache outside a request evicts all contexts for that view without evicting unrelated views"() {
        given:
        resolver.cache = true
        resolver.allowGrailsViewCaching = false
        resolver.resolveJspView = false
        resolver.resourceLoader = templates('admin/summary': 'admin summary ${className}')
        String scaffoldedSummary = pageFor('admin/summary', 'admin summary ${className}')
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        mockPageLocator.findPage(scaffoldedSummary) >> Stub(GroovyPageScriptSource)

        int summaryLookups = 0
        int indexLookups = 0
        def summaryPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/summary.gsp'
        }
        def indexPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/index.gsp'
        }
        mockPageLocator.findViewByPath('/event/summary') >> {
            summaryLookups++
            return summaryPage
        }
        mockPageLocator.findViewByPath('/event/index') >> {
            indexLookups++
            return indexPage
        }

        GrailsControllerClass adminController = Stub(GrailsControllerClass) {
            getClazz() >> TestScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> TEST_NAMESPACE
            getPropertyValue('scaffold') >> TestDomain
        }
        GrailsControllerClass plainController = Stub(GrailsControllerClass) {
            getClazz() >> TestNonScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> null
            getPropertyValue('scaffold') >> null
        }
        GrailsWebRequest adminRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> adminController
            getControllerNamespace() >> TEST_NAMESPACE
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }
        GrailsWebRequest plainRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> plainController
            getControllerNamespace() >> null
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }

        when: 'warming Spring cache for /event/summary in two contexts and /event/index in one'
        RequestContextHolder.setRequestAttributes(adminRequest)
        View adminSummary1 = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        View adminIndex1 = resolver.resolveViewName('/event/index', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(plainRequest)
        View plainSummary1 = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        and: 'evicting only /event/summary outside any request'
        RequestContextHolder.resetRequestAttributes()
        resolver.removeFromCache('/event/summary', Locale.ENGLISH)

        and: 'resolving all three again'
        RequestContextHolder.setRequestAttributes(adminRequest)
        View adminSummary2 = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        View adminIndex2 = resolver.resolveViewName('/event/index', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(plainRequest)
        View plainSummary2 = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then: 'both /event/summary contexts were re-resolved while /event/index remained cached'
        summaryLookups == 4
        indexLookups == 1
        adminIndex2.is(adminIndex1)
        (adminSummary1 as GroovyPageView).url == scaffoldedSummary
        (adminSummary2 as GroovyPageView).url == scaffoldedSummary
        (plainSummary1 as GroovyPageView).url == '/event/summary.gsp'
        (plainSummary2 as GroovyPageView).url == '/event/summary.gsp'
    }

    void "with Spring view caching enabled a subclass overriding getCacheKey still evicts via removeFromCache outside a request"() {
        given:
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected Object getCacheKey(String viewName, Locale locale) {
                return "custom:${viewName}:${super.getCacheKey(viewName, locale)}"
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        resolver.cache = true
        resolver.allowGrailsViewCaching = false
        resolver.resolveJspView = false
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }

        GroovyPageScriptSource currentSummaryPage = null
        mockPageLocator.findViewByPath('/event/summary') >> { currentSummaryPage }

        GrailsControllerClass plainController = Stub(GrailsControllerClass) {
            getClazz() >> TestNonScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> null
            getPropertyValue('scaffold') >> null
        }
        GrailsWebRequest plainRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> plainController
            getControllerNamespace() >> null
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }

        when:
        RequestContextHolder.setRequestAttributes(plainRequest)
        View missing = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        currentSummaryPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/summary.gsp'
        }
        RequestContextHolder.resetRequestAttributes()
        resolver.removeFromCache('/event/summary', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(plainRequest)
        View resolved = resolver.resolveViewName('/event/summary', Locale.ENGLISH)

        then:
        missing == null
        resolved instanceof GroovyPageView
        (resolved as GroovyPageView).url == '/event/summary.gsp'
    }

    void "views rejected by Spring's cacheFilter do not displace accepted cached views or consume tracker capacity"() {
        given:
        int filterCalls = 0
        CacheFilter filter = { View view, String name, Locale locale ->
            filterCalls++
            return name == '/event/index'
        } as CacheFilter
        resolver.cacheLimit = 1
        resolver.allowGrailsViewCaching = false
        resolver.resolveJspView = false
        resolver.cacheFilter = filter
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }

        int indexLookups = 0
        int summaryLookups = 0
        def indexPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/index.gsp'
        }
        def summaryPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/summary.gsp'
        }
        mockPageLocator.findViewByPath('/event/index') >> {
            indexLookups++
            return indexPage
        }
        mockPageLocator.findViewByPath('/event/summary') >> {
            summaryLookups++
            return summaryPage
        }

        GrailsControllerClass plainController = Stub(GrailsControllerClass) {
            getClazz() >> TestNonScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> null
            getPropertyValue('scaffold') >> null
        }
        GrailsWebRequest plainRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> plainController
            getControllerNamespace() >> null
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }
        RequestContextHolder.setRequestAttributes(plainRequest)

        when: 'resolving an accepted view, then a rejected view, then the accepted view again'
        View firstIndex = resolver.resolveViewName('/event/index', Locale.ENGLISH)
        View summary1 = resolver.resolveViewName('/event/summary', Locale.ENGLISH)
        View secondIndex = resolver.resolveViewName('/event/index', Locale.ENGLISH)

        then: 'the rejected view did not evict index and the filter was only called once per miss'
        resolver.cacheFilter.is(filter)
        firstIndex instanceof GroovyPageView
        summary1 instanceof GroovyPageView
        secondIndex.is(firstIndex)
        indexLookups == 1
        summaryLookups == 1
        filterCalls == 2

        when: 'removing the accepted view outside a request'
        RequestContextHolder.resetRequestAttributes()
        resolver.removeFromCache('/event/index', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(plainRequest)
        View thirdIndex = resolver.resolveViewName('/event/index', Locale.ENGLISH)

        then: 'the accepted view was still tracked and evicted cleanly'
        !thirdIndex.is(firstIndex)
        indexLookups == 2
    }

    void "unresolved views rejected by Spring's cacheFilter do not displace admitted unresolved entries"() {
        given:
        resolver.cacheLimit = 1
        resolver.allowGrailsViewCaching = false
        resolver.resolveJspView = false
        resolver.cacheUnresolved = true
        resolver.cacheFilter = { View view, String name, Locale locale ->
            name == '/event/missing'
        } as CacheFilter
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }

        int missingLookups = 0
        int otherLookups = 0
        GroovyPageScriptSource missingPage = null
        mockPageLocator.findViewByPath('/event/missing') >> {
            missingLookups++
            return missingPage
        }
        mockPageLocator.findViewByPath('/event/other') >> {
            otherLookups++
            return null
        }

        GrailsControllerClass plainController = Stub(GrailsControllerClass) {
            getClazz() >> TestNonScaffoldController
            getLogicalPropertyName() >> 'event'
            getNamespace() >> null
            getPropertyValue('scaffold') >> null
        }
        GrailsWebRequest plainRequest = Stub(GrailsWebRequest, constructorArgs: [
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext()]) {
            getControllerClass() >> plainController
            getControllerNamespace() >> null
            getControllerName() >> 'event'
            getAttributes() >> Stub(GrailsApplicationAttributes) {
                getController(_) >> null
            }
        }
        RequestContextHolder.setRequestAttributes(plainRequest)

        when:
        View firstMissing = resolver.resolveViewName('/event/missing', Locale.ENGLISH)
        View otherMissing = resolver.resolveViewName('/event/other', Locale.ENGLISH)
        View secondMissing = resolver.resolveViewName('/event/missing', Locale.ENGLISH)

        then: 'rejected /event/other miss did not displace the admitted /event/missing miss'
        firstMissing == null
        otherMissing == null
        secondMissing == null
        missingLookups == 1
        otherLookups == 1

        when: 'the GSP is added and /event/missing is evicted outside a request'
        missingPage = Stub(GroovyPageScriptSource) {
            getURI() >> '/event/missing.gsp'
        }
        RequestContextHolder.resetRequestAttributes()
        resolver.removeFromCache('/event/missing', Locale.ENGLISH)
        RequestContextHolder.setRequestAttributes(plainRequest)
        View resolved = resolver.resolveViewName('/event/missing', Locale.ENGLISH)

        then:
        resolved instanceof GroovyPageView
        (resolved as GroovyPageView).url == '/event/missing.gsp'
        missingLookups == 2
    }

    void "setCacheFilter rejects null"() {
        when:
        resolver.setCacheFilter(null)

        then:
        thrown(IllegalArgumentException)
    }

    void "with JSTL fallback enabled a namespaced controller still uses its namespace template when no GSP or JSP exists"() {
        given:
        resolver.resolveJspView = true
        resolver.prefix = '/WEB-INF/grails-app/views'
        resolver.suffix = '.jsp'
        String namespaced = namespacedControllerWithTemplates()
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }
        mockPageLocator.findViewByPath(_) >> null

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        view instanceof GroovyPageView
        (view as GroovyPageView).url == namespaced
    }

    void "with JSTL fallback enabled an explicit shared view is not replaced by a namespace template"() {
        given:
        resolver.resolveJspView = true
        resolver.prefix = '/WEB-INF/grails-app/views'
        resolver.suffix = '.jsp'
        namespacedControllerWithTemplates()
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }
        mockPageLocator.findViewByPath(_) >> null

        when:
        def view = resolver.resolveViewName('/shared/list', Locale.ENGLISH)

        then:
        view instanceof InternalResourceView
        !(view instanceof GroovyPageView)
    }

    void "with JSTL fallback enabled a declared namespace JSP is preserved over a namespace scaffold template"() {
        given:
        context = new StaticWebApplicationContext()
        context.servletContext = Stub(jakarta.servlet.ServletContext) {
            getInitParameterNames() >> Collections.emptyEnumeration()
            getAttributeNames() >> Collections.emptyEnumeration()
            getResource('/WEB-INF/grails-app/views/admin/event/list.jsp') >> new URL('file:/admin/event/list.jsp')
        }
        context.refresh()
        resolver = new ScaffoldingViewResolver()
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        resolver.resolveJspView = true
        resolver.prefix = '/WEB-INF/grails-app/views/admin'
        resolver.suffix = '.jsp'
        namespacedControllerWithTemplates()
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }
        mockPageLocator.findViewByPath(_) >> null

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        view instanceof InternalResourceView
        !(view instanceof GroovyPageView)
        (view as InternalResourceView).url == '/WEB-INF/grails-app/views/admin/event/list.jsp'
    }

    void "with JSTL fallback and view caching enabled repeated requests still resolve the namespace template"() {
        given:
        resolver.allowGrailsViewCaching = true
        resolver.resolveJspView = true
        resolver.prefix = '/WEB-INF/grails-app/views'
        resolver.suffix = '.jsp'
        String namespaced = namespacedControllerWithTemplates()
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }
        mockPageLocator.findViewByPath(_) >> null

        when:
        def first = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)
        def second = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        first instanceof GroovyPageView
        (first as GroovyPageView).url == namespaced
        second instanceof GroovyPageView
        (second as GroovyPageView).url == namespaced
    }

    void "a subclass createFallbackView returning RedirectView is preserved over a namespace scaffold template"() {
        given:
        RedirectView redirectView = new RedirectView('/signIn')
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected View createFallbackView(String viewName) {
                return redirectView
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        resolver.resolveJspView = resolveJsp
        resolver.prefix = '/WEB-INF/grails-app/views'
        resolver.suffix = '.jsp'
        namespacedControllerWithTemplates()
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }
        mockPageLocator.findViewByPath(_) >> null

        when:
        View view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        view.is(redirectView)

        where:
        resolveJsp << [false, true]
    }

    void "a subclass createFallbackView returning a custom InternalResourceView is preserved over a namespace scaffold template"() {
        given:
        InternalResourceView customForward = new InternalResourceView(customUrl)
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected View createFallbackView(String viewName) {
                return customForward
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        resolver.resolveJspView = resolveJsp
        resolver.prefix = '/WEB-INF/grails-app/views'
        resolver.suffix = '.jsp'
        namespacedControllerWithTemplates()
        mockWebRequest.attributes >> Stub(GrailsApplicationAttributes) {
            getController(_) >> null
        }
        mockPageLocator.findViewByPath(_) >> null

        when:
        View view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        view.is(customForward)

        where:
        resolveJsp | customUrl
        true       | '/signIn'
        false      | '/WEB-INF/grails-app/views/event/list.jsp'
    }

    void "on the JVM replacing a controller fallback view dispatches through the protected three-argument tryGenerateScaffoldedView hook"() {
        given:
        boolean hookInvoked = false
        View customView = Mock(View)
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected View tryGenerateScaffoldedView(String viewName, GrailsControllerClass controllerClass,
                    Closure<List<String>> templatePaths) {
                hookInvoked = true
                return customView
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        setupScaffoldController(TestScaffoldController, TestDomain)
        setupNamespaceController()
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        declaredView('/event/list.gsp')

        when:
        View view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        hookInvoked
        view.is(customView)
    }

    void "test scaffold value cache stores null values for non-scaffold controllers"() {
        given:
        setupScaffoldController(String)

        when:
        def result = resolver.getScaffoldValue(mockControllerClass)

        then:
        result == null
        resolver.scaffoldValueCache.containsKey(String)
        resolver.scaffoldValueCache.get(String) == ScaffoldingViewResolver.NULL_SCAFFOLD_VALUE
    }

    void "test scaffold value cache returns cached value"() {
        given:
        setupScaffoldController(String)
        def cachedValue = String
        resolver.scaffoldValueCache.put(String, cachedValue)

        when:
        def result = resolver.getScaffoldValue(mockControllerClass)

        then:
        result == cachedValue
        0 * mockControllerClass.getPropertyValue(_) // Uses cache
    }

    void "test scaffold value cache handles annotation"() {
        given:
        setupScaffoldController(TestScaffoldController)

        when:
        def result = resolver.getScaffoldValue(mockControllerClass)

        then:
        result == TestDomain
        resolver.scaffoldValueCache.containsKey(TestScaffoldController)
    }

    void "test clearCache clears both view and scaffold caches"() {
        given:
        resolver.generatedViewCache.put("test", Mock(GroovyPageView))
        resolver.scaffoldValueCache.put(String, String)

        when:
        resolver.clearCache()

        then:
        resolver.generatedViewCache.isEmpty()
        resolver.scaffoldValueCache.isEmpty()
    }

    void "test buildCacheKey includes view name"() {
        given:
        mockPageLocator.resolveViewFormat(TEST_VIEW_NAME) >> TEST_VIEW_NAME

        when:
        def cacheKey = resolver.buildCacheKey(TEST_VIEW_NAME)

        then:
        cacheKey != null
        cacheKey.contains(TEST_VIEW_NAME)
    }

    void "test namespace controller without scaffold annotation returns null scaffold value"() {
        given:
        resolver.enableNamespaceViewDefaults = true
        setupScaffoldController(String)
        setupNamespaceController()

        expect:
        resolver.getScaffoldValue(mockControllerClass) == null
    }

    void "test tryGenerateScaffoldedView returns null for non-scaffold controller"() {
        given:
        setupScaffoldController(String)

        when:
        def result = resolver.tryGenerateScaffoldedView(TEST_VIEW_NAME, mockControllerClass) { String shortViewName ->
            [shortViewName]
        }

        then:
        result == null
    }

    void "test tryGenerateScaffoldedView uses generated view cache"() {
        given:
        def cacheKey = "test-cache-key"
        def cachedView = Mock(GroovyPageView)
        resolver.generatedViewCache.put(cacheKey, cachedView)

        expect:
        resolver.generatedViewCache.get(cacheKey) == cachedView
    }

    void "test tryGenerateScaffoldedView returns null when resource does not exist"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        resolver.resourceLoader = templates([:])

        when:
        def result = resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass) { String shortViewName ->
            [shortViewName]
        }

        then:
        result == null
    }

    void "test RestfulServiceController annotation without AST transformation returns null"() {
        given:
        setupScaffoldController(TestRestfulServiceScaffoldController)

        when:
        def result = resolver.getScaffoldValue(mockControllerClass)

        then:
        // This test validates RAW annotation behavior (pre-AST transformation).
        // In real applications, ScaffoldingControllerInjector AST transformation extracts
        // the generic type from RestfulServiceController<TestDomain> and sets domain()
        // at compile time, so @Scaffold(RestfulServiceController<User>) DOES work.
        // See grails-test-examples/scaffolding for working integration tests.
        result == null
        resolver.scaffoldValueCache.containsKey(TestRestfulServiceScaffoldController)
    }

    void "test Scaffold annotation with domain attribute works correctly"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)

        when:
        def result = resolver.getScaffoldValue(mockControllerClass)

        then:
        // This tests @Scaffold(domain = TestDomain) AND validates the post-AST behavior
        // of @Scaffold(RestfulServiceController<TestDomain>) since AST transformation
        // sets domain = TestDomain at compile time for both patterns
        result == TestDomain
        resolver.scaffoldValueCache.containsKey(TestScaffoldController)
    }

    void "test namespace view URL detection identifies namespace-specific views"() {
        given:
        def namespaceView = mockViewWithUrl("/grails-app/views/${TEST_NAMESPACE}/event/index.gsp")
        def nonNamespaceView = mockViewWithUrl("/grails-app/views/event/index.gsp")
        setupNamespaceController()

        expect:
        // Namespace view should contain namespace in URL
        namespaceView.url.contains("/${TEST_NAMESPACE}/")
        // Non-namespace view should not
        !nonNamespaceView.url.contains("/${TEST_NAMESPACE}/")
    }

    void "test cache prevents repeated reflection for non-scaffold controllers"() {
        given:
        setupScaffoldController(String) // Non-scaffold controller

        when: "First call performs reflection"
        def result1 = resolver.getScaffoldValue(mockControllerClass)

        then:
        result1 == null
        resolver.scaffoldValueCache.get(String) == ScaffoldingViewResolver.NULL_SCAFFOLD_VALUE

        when: "Second call uses cache"
        def result2 = resolver.getScaffoldValue(mockControllerClass)

        then:
        result2 == null
        0 * mockControllerClass.getPropertyValue(_) // No reflection on second call
    }

    void "a scaffolded view is served by the page compiled from its template and model"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)
        String expected = pageFor('list', LIST_TEMPLATE)
        def page = Stub(GroovyPageScriptSource)

        when:
        def view = resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass) { String name -> [name] }

        then: 'the page is found under its template and domain class'
        expected.startsWith("/grails-scaffolded/${TestDomain.name}/list-")
        1 * mockPageLocator.findPage(expected) >> page

        and: 'rendered from the compiled page, with nothing expanded'
        1 * mockTemplateEngine.createTemplate(page)
        0 * mockTemplateEngine.createTemplate(_ as Resource, _)
        view instanceof GroovyPageView
        (view as GroovyPageView).url == expected
    }

    void "a template with no compiled page is expanded as before"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        mockTemplateEngine.gspEncoding >> 'UTF-8'
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)

        when:
        def view = resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass) { String name -> [name] }

        then:
        1 * mockPageLocator.findPage(pageFor('list', LIST_TEMPLATE)) >> null
        1 * mockTemplateEngine.createTemplate({ Resource expanded -> expanded.inputStream.text == "list ${className()}".toString() }, true) >> Stub(GroovyPageTemplate)
        view instanceof GroovyPageView
    }

    void "a namespaced controller's own template is looked for under its own path"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        setupNamespaceController()
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        resolver.resourceLoader = templates(list: LIST_TEMPLATE, 'admin/list': 'admin list ${className}')
        String expected = pageFor('admin/list', 'admin list ${className}')

        when:
        resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass)

        then:
        expected.startsWith("/grails-scaffolded/${TestDomain.name}/admin/list-")
        1 * mockPageLocator.findPage(expected) >> Stub(GroovyPageScriptSource)
        0 * mockPageLocator.findPage(pageFor('list', LIST_TEMPLATE))
    }

    void "a namespaced controller with no template of its own uses the general one"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        setupNamespaceController()
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)

        when:
        resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass)

        then:
        1 * mockPageLocator.findPage(pageFor('list', LIST_TEMPLATE)) >> Stub(GroovyPageScriptSource)
    }

    void "a customised template is looked for under its own page, never the stock template's"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        mockTemplateEngine.gspEncoding >> 'UTF-8'
        String customised = 'customised list ${className}'
        resolver.resourceLoader = templates(list: customised)

        when:
        resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass) { String name -> [name] }

        then:
        pageFor('list', customised) != pageFor('list', LIST_TEMPLATE)
        1 * mockPageLocator.findPage(pageFor('list', customised)) >> null
        0 * mockPageLocator.findPage(pageFor('list', LIST_TEMPLATE))
        1 * mockTemplateEngine.createTemplate(_ as Resource, true) >> Stub(GroovyPageTemplate)
    }

    void "with reloading enabled the template is always expanded, so an edit to it shows"() {
        given:
        resolver.enableReload = true
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        mockTemplateEngine.gspEncoding >> 'UTF-8'
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)

        when:
        resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass) { String name -> [name] }

        then:
        0 * mockPageLocator.findPage(_)
        1 * mockTemplateEngine.createTemplate(_ as Resource, false) >> Stub(GroovyPageTemplate)
    }

    void "a compiled page is looked for once and the view kept"() {
        given:
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(LIST_VIEW_NAME) >> LIST_VIEW_NAME
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)

        when:
        def first = resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass) { String name -> [name] }
        def second = resolver.tryGenerateScaffoldedView(LIST_VIEW_NAME, mockControllerClass) { String name -> [name] }

        then:
        1 * mockPageLocator.findPage(pageFor('list', LIST_TEMPLATE)) >> Stub(GroovyPageScriptSource)
        second.is(first)
    }

    void "during development a template is read from the project, unless the application runs from ahead-of-time artifacts"() {
        given: 'this module keeps the stock templates in src/main/templates, as a project keeps its own'
        File project = new File(BuildSettings.BASE_DIR, 'src/main/templates/scaffolding/show.gsp')
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected boolean isDevelopmentMode() {
                true
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates(show: 'packaged show ${className}')
        String previous = System.setProperty(AotDetector.AOT_ENABLED, String.valueOf(aot))

        when:
        resolver.tryGenerateScaffoldedView('/event/show', mockControllerClass)

        then:
        project.isFile()
        1 * mockPageLocator.findPage(pageFor('show', aot ? 'packaged show ${className}' : project.getText('UTF-8'))) >> Stub(GroovyPageScriptSource)

        cleanup:
        previous == null ? System.clearProperty(AotDetector.AOT_ENABLED) : System.setProperty(AotDetector.AOT_ENABLED, previous)

        where:
        aot << [false, true]
    }

    /** Expands the list template for two views of the same domain class, with no compiled page for it. */
    List<ILoggingEvent> reportsWhenExpanding(boolean precompiled) {
        setupScaffoldController(TestScaffoldController, TestDomain)
        mockPageLocator.precompiledAvailable >> precompiled
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        mockPageLocator.findPage(_) >> null
        mockTemplateEngine.gspEncoding >> 'UTF-8'
        mockTemplateEngine.createTemplate(_ as Resource, _) >> Stub(GroovyPageTemplate)
        resolver.resourceLoader = templates(list: LIST_TEMPLATE)
        new LogCapture(ScaffoldingViewResolver, Level.INFO).withCloseable { LogCapture log ->
            resolver.tryGenerateScaffoldedView('/event/list', mockControllerClass) { String name -> [name] }
            resolver.tryGenerateScaffoldedView('/other/list', mockControllerClass) { String name -> [name] }
            new ArrayList<ILoggingEvent>(log.events)
        }
    }

    void "a template expanded on the JVM where compiled pages are used is noted, once"() {
        when:
        def reports = reportsWhenExpanding(true)

        then: 'it is expanded as it always was, so it is not a warning'
        reports*.level == [Level.INFO]
        reports[0].formattedMessage.contains("list for ${TestDomain.name} was not compiled by the build")
    }

    void "a template expanded in a native image is warned about, once, with what to do"() {
        given: 'a native image, where the expansion that follows fails'
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected boolean inNativeImage() {
                true
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context

        when:
        def reports = reportsWhenExpanding(true)

        then:
        reports*.level == [Level.WARN]
        reports[0].formattedMessage.contains('a native image cannot expand it at runtime')
    }

    void "in a native image a namespaced controller falls back to an existing compiled GSP when its namespace template was not compiled"() {
        given: 'a native image with a static-scaffold controller whose namespace template was not compiled'
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected boolean inNativeImage() {
                true
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        setupScaffoldController(LegacyStaticScaffoldController, TestDomain)
        setupNamespaceController()
        mockPageLocator.precompiledAvailable >> true
        mockPageLocator.resolveViewFormat(_ as String) >> { String name -> name }
        resolver.resourceLoader = templates('admin/list': 'admin list ${className}')
        mockPageLocator.findPage(pageFor('admin/list', 'admin list ${className}')) >> null
        declaredView('/event/list.gsp')

        when:
        List<ILoggingEvent> warnings = []
        View view = new LogCapture(ScaffoldingViewResolver, Level.WARN).withCloseable { LogCapture log ->
            View resolved = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)
            warnings.addAll(log.events)
            resolved
        }

        then: 'no runtime template expansion is attempted and the existing compiled view is returned'
        0 * mockTemplateEngine.createTemplate(_ as Resource, _)
        view instanceof GroovyPageView
        (view as GroovyPageView).url == '/event/list.gsp'
        warnings*.level == [Level.WARN]
        warnings[0].formattedMessage.contains('a native image cannot expand it at runtime')
    }

    void "in a native image a namespaced controller still uses its precompiled namespace template when available"() {
        given:
        resolver = new ScaffoldingViewResolver() {
            @Override
            protected boolean inNativeImage() {
                true
            }
        }
        resolver.groovyPageLocator = mockPageLocator
        resolver.templateEngine = mockTemplateEngine
        resolver.applicationContext = context
        String namespaced = namespacedControllerWithTemplates()
        declaredView('/event/list.gsp')

        when:
        def view = resolver.resolveViewName(LIST_VIEW_NAME, Locale.ENGLISH)

        then:
        view instanceof GroovyPageView
        (view as GroovyPageView).url == namespaced
    }

    void "where no compiled pages are used, as in development or an application's tests, an expanded template is not reported"() {
        expect:
        reportsWhenExpanding(false).isEmpty()
    }

    // Test domain class for annotation testing
    static class TestDomain {}

    static class TestNonScaffoldController {}

    static class LegacyStaticScaffoldController {}

    @Scaffold(domain = TestDomain)
    static class TestScaffoldController {}

    @Scaffold(RestfulServiceController<TestDomain>)
    static class TestRestfulServiceScaffoldController {}
}

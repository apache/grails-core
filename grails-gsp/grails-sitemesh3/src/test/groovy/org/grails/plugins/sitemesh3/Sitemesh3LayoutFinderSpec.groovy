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
package org.grails.plugins.sitemesh3

import org.sitemesh.content.Content
import org.sitemesh.content.ContentProperty
import org.sitemesh.content.memory.InMemoryContent
import org.sitemesh.webapp.WebAppContext

import org.grails.gsp.io.GroovyPageScriptSource
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.GrailsApplicationAttributes
import org.grails.web.util.WebUtils
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder

import spock.lang.Specification
import spock.lang.Unroll

class Sitemesh3LayoutFinderSpec extends Specification {

    GrailsConventionGroovyPageLocator locator
    Sitemesh3LayoutFinder finder
    WebAppContext context
    MockHttpServletRequest request
    MockHttpServletResponse response
    MockServletContext servletContext

    def setup() {
        locator = Mock(GrailsConventionGroovyPageLocator)
        finder = new Sitemesh3LayoutFinder(locator)
        finder.cacheEnabled = false
        request = new MockHttpServletRequest()
        response = new MockHttpServletResponse()
        servletContext = new MockServletContext()
        context = Stub(WebAppContext) {
            getRequest() >> request
        }
    }

    def cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'request attribute wins over all other sources'() {
        given:
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, 'chosen')
        Content content = contentWithMetaLayout('ignored')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/chosen') >> Mock(GroovyPageScriptSource)
        paths == ['/layouts/chosen'] as String[]
    }

    void 'meta layout is used when request attribute is blank'() {
        given:
        Content content = contentWithMetaLayout('meta-layout')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/meta-layout') >> Mock(GroovyPageScriptSource)
        paths == ['/layouts/meta-layout'] as String[]
    }

    void 'a layout name may use .. to name a view elsewhere in the views directory'() {
        given:
        Content content = contentWithMetaLayout('../shared/main')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/shared/main') >> Mock(GroovyPageScriptSource)
        paths == ['/shared/main'] as String[]
    }

    @Unroll('a layout name is looked up first by the path cleanPath makes of it: #layoutName')
    void 'a layout name is looked up first by the path cleanPath makes of it'() {
        given:
        Content content = contentWithMetaLayout(layoutName)

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then: 'the path the layout was looked up by before is the one used, and no other is looked up'
        1 * locator.findViewByPath(path) >> Mock(GroovyPageScriptSource)
        0 * locator.findViewByPath(_)
        paths == [path] as String[]

        where:
        layoutName          | path
        'x:y/../main'       | '/layouts/x:main'
        'theme:/.'          | '/layouts/theme:/'
        'theme:/child/..'   | '/layouts/theme:/'
        'main\\\\..'        | '/layouts/main'
        // cleanPath keeps the colon's segment, so the steps up stay within the views directory.
        'x:y/../../../main' | '/layouts/x:../../main'
        '../x:y/../../main' | '/layouts/../x:../main'
    }

    void 'a layout name without a colon is looked up only by the path cleanPath makes of it'() {
        given:
        Content content = contentWithMetaLayout('main\\\\..')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/main') >> null
        0 * locator.findViewByPath(_)
        paths.length == 0
    }

    void 'a layout path never starts with two slashes'() {
        given: 'a name whose empty segment, after the step up to the views directory, would start the path'
        Content content = contentWithMetaLayout('..\\\\main')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then: 'it is looked up as /main, which //main names on Unix, not as a UNC path on Windows'
        1 * locator.findViewByPath('/main') >> Mock(GroovyPageScriptSource)
        0 * locator.findViewByPath(_)
        paths == ['/main'] as String[]
    }

    void 'a layout name with a colon is never looked up by a path that starts with two slashes'() {
        given:
        Content content = contentWithMetaLayout('..\\\\host/x:y/../main')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then: 'the path cleanPath makes of it is looked up first, then the resolved one, with one leading slash'
        1 * locator.findViewByPath('/layouts/..//host/x:main') >> null
        1 * locator.findViewByPath('/host/main') >> Mock(GroovyPageScriptSource)
        0 * locator.findViewByPath(_)
        paths == ['/host/main'] as String[]
    }

    @Unroll('a layout name that steps up past a colon and stays within the views directory is used: #layoutName')
    void 'a layout name that steps up past a colon and stays within the views directory is used'() {
        given:
        Content content = contentWithMetaLayout(layoutName)

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath(path) >> Mock(GroovyPageScriptSource)
        paths == [path] as String[]

        where:
        layoutName                  | path
        '../x:y/../layouts/main'    | '/layouts/main'
        'x:y/../../shared/main'     | '/shared/main'
        'x:y/../main'               | '/layouts/main'
        'a:b'                       | '/layouts/a:b'
    }

    void 'a % that a .. removes is not in the layout path that is looked up'() {
        given:
        Content content = contentWithMetaLayout('theme%/../main')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/main') >> Mock(GroovyPageScriptSource)
        paths == ['/layouts/main'] as String[]
    }

    @Unroll('a layout name keeps its trailing slash: #layoutName')
    void 'a layout name keeps its trailing slash'() {
        given:
        Content content = contentWithMetaLayout(layoutName)

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then: 'the path looked up is the one with the slash, not the layout without it'
        1 * locator.findViewByPath(path) >> null
        0 * locator.findViewByPath(_)
        paths.length == 0

        where:
        layoutName   | path
        'main/'      | '/layouts/main/'
        '../shared/' | '/shared/'
    }

    @Unroll('a layout name that reaches above the views directory names no layout: #layoutName')
    void 'a layout name that reaches above the views directory names no layout'() {
        given:
        finder.cacheEnabled = true
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, layoutName)

        when:
        String[] paths = finder.selectDecoratorPaths(contentWithMetaLayout(layoutName), context)

        then:
        0 * locator.findViewByPath(_)
        paths.length == 0

        where:
        layoutName << ['../../main', '../shared/../../main', '../../../../main', '/../../main', '..\\..\\main',
                       'x:/../../../main', '%2e%2e/%2e%2e/main', 'main%2f..',
                       '../WEB-INF../main', '../WEB-INFfile:/tmp/main', '../WEB-INF/grails-app/views/file:/tmp/main',
                       '../grails-app/views/classpath:main', '../../..', '../../',
                       '../..\\', '../.././', '../WEB-INF\\\\host/share']
    }

    void 'a meta layout that reaches above the views directory names no layout'() {
        given:
        Content content = contentWithMetaLayout('../../main')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        0 * locator.findViewByPath(_)
        paths.length == 0
    }

    void 'in a list of layouts, a name that reaches above the views directory is skipped'() {
        given:
        Content content = contentWithMetaLayout('main, ../../secret')

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/main') >> Mock(GroovyPageScriptSource)
        0 * locator.findViewByPath(_)
        paths == ['/layouts/main'] as String[]
    }

    void 'falls back to configured default when no controller is bound'() {
        given:
        finder.defaultDecoratorName = 'application'
        Content content = emptyContent()

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/application') >> Mock(GroovyPageScriptSource)
        paths == ['/layouts/application'] as String[]
    }

    void 'controller static layout property is used next'() {
        given:
        bindController(new FixedLayoutController(), 'sample', '/sample/index')
        Content content = emptyContent()

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/controller-static') >> Mock(GroovyPageScriptSource)
        paths == ['/layouts/controller-static'] as String[]
    }

    void 'action-specific layout is tried when no static layout'() {
        given:
        bindController(new ConventionController(), 'sample', '/sample/edit')
        Content content = emptyContent()

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/sample/edit') >> Mock(GroovyPageScriptSource)
        0 * locator.findViewByPath(_)
        paths == ['/layouts/sample/edit'] as String[]
    }

    void 'controller-specific layout is tried when action not found'() {
        given:
        bindController(new ConventionController(), 'sample', '/sample/edit')
        Content content = emptyContent()

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/sample/edit') >> null
        1 * locator.findViewByPath('/layouts/sample') >> Mock(GroovyPageScriptSource)
        paths == ['/layouts/sample'] as String[]
    }

    void 'default layout is used when nothing else matches'() {
        given:
        finder.defaultDecoratorName = 'application'
        bindController(new ConventionController(), 'sample', '/sample/edit')
        Content content = emptyContent()

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/sample/edit') >> null
        1 * locator.findViewByPath('/layouts/sample') >> null
        1 * locator.findViewByPath('/layouts/application') >> Mock(GroovyPageScriptSource)
        paths == ['/layouts/application'] as String[]
    }

    void 'returns empty when nothing matches and no default'() {
        given:
        bindController(new ConventionController(), 'sample', '/sample/edit')
        Content content = emptyContent()

        when:
        String[] paths = finder.selectDecoratorPaths(content, context)

        then:
        1 * locator.findViewByPath('/layouts/sample/edit') >> null
        1 * locator.findViewByPath('/layouts/sample') >> null
        paths.length == 0
    }

    private Content contentWithMetaLayout(String layout) {
        Content content = new InMemoryContent()
        ContentProperty root = content.getExtractedProperties()
        root.getChild('meta').getChild('layout').setValue(layout)
        content
    }

    private Content emptyContent() {
        new InMemoryContent()
    }

    private void bindController(controller, String controllerName, String actionUri) {
        GrailsWebRequest webRequest = new GrailsWebRequest(request, response, servletContext)
        RequestContextHolder.setRequestAttributes(webRequest)
        webRequest.setControllerName(controllerName)
        request.setAttribute(GrailsApplicationAttributes.CONTROLLER, controller)
        controller.actionUri = actionUri
    }

    static class ConventionController {
        String actionUri
    }

    static class FixedLayoutController {
        static String layout = 'controller-static'
        String actionUri
    }
}

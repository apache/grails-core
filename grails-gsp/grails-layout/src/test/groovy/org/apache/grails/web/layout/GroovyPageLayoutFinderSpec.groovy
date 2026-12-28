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

package org.apache.grails.web.layout

import com.opensymphony.module.sitemesh.Decorator
import com.opensymphony.module.sitemesh.Page
import org.grails.web.servlet.view.GrailsViewResolver
import org.grails.web.util.WebUtils
import org.springframework.web.servlet.View
import org.springframework.mock.web.MockHttpServletRequest
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll
import jakarta.servlet.http.HttpServletRequest

class GroovyPageLayoutFinderSpec extends Specification {

    @Issue('https://github.com/apache/grails-core/issues/10371')
    @Unroll('Layout name mapping: #layoutName => #expectedPath')
    void 'testing layout name resolution'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        HttpServletRequest request = new MockHttpServletRequest()
        layoutFinder.viewResolver = Mock(GrailsViewResolver)
        when:
        layoutFinder.getNamedDecorator(request, layoutName, false)

        then:
        1 * layoutFinder.viewResolver.resolveViewName(expectedPath, Locale.ENGLISH)
        notThrown(Exception)

        where:
        layoutName               | expectedPath
        'foo'                    | '/layouts/foo'
        'foo/bar'                | '/layouts/foo/bar'
        '../foo'                 | '/foo'
        '../foo/bar'             | '/foo/bar'
        'foo/../../bar'          | '/bar'
        '..\\foo'                | '/foo'
        // cleanPath keeps whatever precedes a colon as it is, as before
        '../x:y/../layouts/main' | '/layouts/../x:layouts/main'
        'x:y/../../shared/main'  | '/layouts/x:../shared/main'
        'x:y/../main'            | '/layouts/x:main'
        'a:b'                    | '/layouts/a:b'
        // A trailing slash is kept, so the name does not name the layout without it
        'mail/'                  | '/layouts/mail/'
        '../shared/'             | '/shared/'
        // A % that a .. removes is not in the path that is looked up
        'theme%/../main'         | '/layouts/main'
    }

    @Unroll('A layout name that reaches above the views directory names no layout: #layoutName')
    void 'a layout name that reaches above the views directory names no layout'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        layoutFinder.cacheEnabled = true
        HttpServletRequest request = new MockHttpServletRequest()
        layoutFinder.viewResolver = Mock(GrailsViewResolver)

        when:
        Decorator decorator = layoutFinder.getNamedDecorator(request, layoutName, false)

        then:
        decorator == null
        0 * layoutFinder.viewResolver.resolveViewName(_, _)

        where:
        layoutName << ['../../foo', '../foo/../../bar', '../../../../foo', '/../../foo', '..\\..\\foo',
                       'x:/../../../foo', '%2e%2e/%2e%2e/foo', 'foo%2f..',
                       '../WEB-INF../foo', '../../..', '../../', '../..\\', '../.././']
    }

    @Unroll('A layout name is looked up by the path cleanPath makes of it: #layoutName')
    void 'a layout name is looked up by the path cleanPath makes of it'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        HttpServletRequest request = new MockHttpServletRequest()
        layoutFinder.viewResolver = Mock(GrailsViewResolver)

        when:
        Decorator decorator = layoutFinder.getNamedDecorator(request, layoutName, false)

        then: 'the path the layout was looked up by before is the one used, and no other is looked up'
        1 * layoutFinder.viewResolver.resolveViewName(path, _) >> Mock(View)
        0 * layoutFinder.viewResolver.resolveViewName(_, _)
        decorator != null

        where:
        layoutName          | path
        'x:y/../main'       | '/layouts/x:main'
        'a:b'               | '/layouts/a:b'
        'theme:/.'          | '/layouts/theme:/'
        'theme:/child/..'   | '/layouts/theme:/'
        'main\\\\..'        | '/layouts/main'
        // cleanPath keeps the colon's segment, so the steps up stay within the views directory.
        'x:y/../../../main' | '/layouts/x:../../main'
        '../x:y/../../main' | '/layouts/../x:../main'
        // An empty segment that a step up leaves at the start is kept, as before; the locator looks //main up
        // as /main within the views directory.
        '..\\\\main'        | '//main'
        // The locator removes /WEB-INF only from the start of the path it is given.
        '../WEB-INF2025:main' | '/layouts/../WEB-INF2025:main'
    }

    @Unroll('A layout name whose path names no layout names no other layout: #layoutName')
    void 'a layout name whose path names no layout names no other layout'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        HttpServletRequest request = new MockHttpServletRequest()
        layoutFinder.viewResolver = Mock(GrailsViewResolver)

        when:
        Decorator decorator = layoutFinder.getNamedDecorator(request, layoutName, false)

        then: 'only the path cleanPath makes of the name is looked up, a name with a colon included'
        1 * layoutFinder.viewResolver.resolveViewName(path, _) >> null
        0 * layoutFinder.viewResolver.resolveViewName(_, _)
        decorator == null

        where:
        layoutName                | path
        'x:y/../sub'              | '/layouts/x:sub'
        'x:y/../../shared/main'   | '/layouts/x:../shared/main'
        '../x:y/../layouts/main'  | '/layouts/../x:layouts/main'
        '..\\\\host/x:y/../main'  | '/layouts/..//host/x:main'
        'main\\\\..'              | '/layouts/main'
    }

    void 'what is left of a layout path once /WEB-INF is removed may start with two slashes, as before'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        HttpServletRequest request = new MockHttpServletRequest()
        layoutFinder.viewResolver = Mock(GrailsViewResolver)

        when:
        Decorator decorator = layoutFinder.getNamedDecorator(request, '../WEB-INF\\\\layouts/main', false)

        then: 'the locator looks //layouts/main up within the views directory'
        1 * layoutFinder.viewResolver.resolveViewName('/WEB-INF//layouts/main', _) >> Mock(View)
        0 * layoutFinder.viewResolver.resolveViewName(_, _)
        decorator != null
    }

    void 'a layout name from the request that reaches above the views directory names no layout'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        MockHttpServletRequest request = new MockHttpServletRequest()
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, '../../foo')
        layoutFinder.viewResolver = Mock(GrailsViewResolver)

        when:
        Decorator decorator = layoutFinder.findLayout(request, Mock(Page))

        then:
        decorator == null
        0 * layoutFinder.viewResolver.resolveViewName(_, _)
    }

    void 'a layout name that stays in the views directory is resolved'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        MockHttpServletRequest request = new MockHttpServletRequest()
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, '../shared/main')
        layoutFinder.enableNonGspViews = true
        layoutFinder.viewResolver = Mock(GrailsViewResolver)
        View view = Mock(View)

        when:
        Decorator decorator = layoutFinder.findLayout(request, Mock(Page))

        then:
        1 * layoutFinder.viewResolver.resolveViewName('/shared/main', _) >> view
        decorator != null
    }

    void 'marks the request while resolving a layout view and clears the attribute afterward'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        MockHttpServletRequest request = new MockHttpServletRequest()
        Object attributeDuringResolve = null
        layoutFinder.viewResolver = Stub(GrailsViewResolver) {
            resolveViewName('/event/main', _) >> {
                attributeDuringResolve = request.getAttribute(WebUtils.RESOLVING_LAYOUT_ATTRIBUTE)
                Mock(View)
            }
        }

        when:
        Decorator decorator = layoutFinder.getNamedDecorator(request, '../event/main', false)

        then:
        decorator != null
        attributeDuringResolve == Boolean.TRUE
        request.getAttribute(WebUtils.RESOLVING_LAYOUT_ATTRIBUTE) == null
    }

    void 'clears the resolving layout attribute even when view resolution throws'() {
        given:
        GroovyPageLayoutFinder layoutFinder = new GroovyPageLayoutFinder()
        MockHttpServletRequest request = new MockHttpServletRequest()
        layoutFinder.viewResolver = Stub(GrailsViewResolver) {
            resolveViewName('/event/main', _) >> {
                throw new IllegalStateException('boom')
            }
        }

        when:
        layoutFinder.getNamedDecorator(request, '../event/main', false)

        then:
        thrown(RuntimeException)
        request.getAttribute(WebUtils.RESOLVING_LAYOUT_ATTRIBUTE) == null
    }
}

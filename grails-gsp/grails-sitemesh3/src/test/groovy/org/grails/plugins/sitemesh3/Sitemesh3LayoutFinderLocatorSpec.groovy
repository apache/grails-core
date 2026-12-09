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

import java.nio.file.Files
import java.nio.file.Path

import org.sitemesh.content.Content
import org.sitemesh.content.memory.InMemoryContent
import org.sitemesh.webapp.WebAppContext

import org.grails.gsp.GroovyPageResourceLoader
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.util.WebUtils
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.FileUrlResource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.support.GenericWebApplicationContext

import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * Selects layouts through a real locator, with the loaders a development application has: the GSP resource loader,
 * whose base resource is the project directory as a {@code file:} URL, and the web application context. It asserts which layout is
 * resolved, not only which path the locator is asked for.
 */
class Sitemesh3LayoutFinderLocatorSpec extends Specification {

    @TempDir
    Path tempDir

    String outside
    Path views
    GenericWebApplicationContext applicationContext
    Sitemesh3LayoutFinder finder
    MockHttpServletRequest request = new MockHttpServletRequest()
    WebAppContext context

    def setup() {
        Path projectDir = tempDir.resolve('project')
        views = projectDir.resolve('grails-app/views')
        Files.createDirectories(views.resolve('layouts'))
        Files.createDirectories(views.resolve('shared'))
        Files.writeString(views.resolve('layouts/main.gsp'), 'main')
        Files.writeString(views.resolve('shared/main.gsp'), 'shared')
        // A file named ...gsp, which the layout names ../.. and ../WEB-INF.. name once .gsp is added (and, for the
        // second, /WEB-INF removed).
        Files.writeString(views.resolve('...gsp'), 'dots')
        // Above the project directory, which grails-app/views/../../.. reaches.
        Files.writeString(tempDir.resolve('outside.gsp'), 'outside')
        outside = tempDir.toAbsolutePath().toString().replace('\\', '/')

        String base = projectDir.toUri().toString()
        applicationContext = new GenericWebApplicationContext(
                new MockServletContext(base.substring(0, base.length() - 1), new DefaultResourceLoader()))
        applicationContext.refresh()

        GrailsConventionGroovyPageLocator locator = new GrailsConventionGroovyPageLocator()
        locator.addResourceLoader(new GroovyPageResourceLoader(baseResource: new FileUrlResource(projectDir.toUri().toURL())))
        locator.addResourceLoader(applicationContext)

        finder = new Sitemesh3LayoutFinder(locator)
        finder.cacheEnabled = false
        context = Stub(WebAppContext) {
            getRequest() >> request
        }
    }

    def cleanup() {
        applicationContext?.close()
    }

    @Unroll('a layout name within the views directory is resolved: #layoutName')
    void 'a layout name within the views directory is resolved'() {
        given:
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, layoutName)

        expect:
        finder.selectDecoratorPaths(emptyContent(), context) == [path] as String[]

        where:
        layoutName          | path
        'main'              | '/layouts/main'
        '../shared/main'    | '/shared/main'
        '../WEB-INF..'      | '/WEB-INF..'
        '../..'             | '/..'
        '../shared/../..'   | '/..'
        'main/.'            | '/layouts/main'
        'main/sub/..'       | '/layouts/main'
        '../layouts/main/.' | '/layouts/main'
        '../../.'           | '/..'
        'main\\\\..'        | '/layouts/main'
        // What is left once the locator removes /WEB-INF starts with two slashes; it is looked up within the views
        // directory, as before.
        '../WEB-INF\\\\layouts/main' | '/WEB-INF//layouts/main'
    }

    // Windows allows no colon in a file name, so the directory named theme: cannot be made there.
    @Requires({ !os.windows })
    @Unroll('a layout name that stays in a directory named theme: is resolved: #layoutName')
    void 'a layout name that stays in a directory named theme: is resolved'() {
        given: 'a file named .gsp in a directory named theme:, as cleanPath keeps what precedes the colon in each name'
        Files.createDirectories(views.resolve('layouts/theme:'))
        Files.writeString(views.resolve('layouts/theme:/.gsp'), 'theme')
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, layoutName)

        expect:
        finder.selectDecoratorPaths(emptyContent(), context) == ['/layouts/theme:/'] as String[]

        where:
        layoutName << ['theme:/.', 'theme:/child/..']
    }

    // Windows allows no colon in a file name, so the view named WEB-INF2025:main.gsp cannot be made there.
    @Requires({ !os.windows })
    void 'a layout name that names a view whose name starts with WEB-INF and has a colon is resolved'() {
        given: 'a view named WEB-INF2025:main.gsp, which ../WEB-INF2025:main names from /layouts'
        Files.writeString(views.resolve('WEB-INF2025:main.gsp'), 'webinf2025')
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, '../WEB-INF2025:main')

        expect: 'the locator removes /WEB-INF only from the start of the path it is given, so it looks this up as it is'
        finder.selectDecoratorPaths(emptyContent(), context) == ['/layouts/../WEB-INF2025:main'] as String[]
    }

    @Unroll('a layout name that cleanPath keeps past a colon names no other layout: #layoutName')
    void 'a layout name that cleanPath keeps past a colon names no other layout'() {
        given: 'layouts/main.gsp and shared/main.gsp, and no directory named x: or x:..'
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, layoutName)

        expect: 'the path cleanPath makes of the name names no file, so no layout is used, as before'
        finder.selectDecoratorPaths(emptyContent(), context).length == 0

        where:
        layoutName << ['x:y/../../shared/main', '../x:y/../layouts/main', 'x:y/../../layouts/main']
    }

    @Unroll('a layout name whose layout is missing names no other layout: #layoutName')
    void 'a layout name whose layout is missing names no other layout'() {
        given: 'no layouts/main.gsp, and a layouts.gsp'
        Files.delete(views.resolve('layouts/main.gsp'))
        Files.writeString(views.resolve('layouts.gsp'), 'layouts')
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, layoutName)

        expect: 'the empty segment between the backslashes is one the .. removes, so layouts.gsp is not used'
        finder.selectDecoratorPaths(emptyContent(), context).length == 0

        where:
        layoutName << ['main\\\\..', 'x:y/../main\\\\..']
    }

    @Unroll('a layout name that names a file outside the views directory names no layout: #layoutName')
    void 'a layout name that names a file outside the views directory names no layout'() {
        given:
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, layoutName.replace('OUTSIDE', outside))

        expect:
        finder.selectDecoratorPaths(emptyContent(), context).length == 0

        where:
        layoutName << ['../../../../outside', '../WEB-INF../outside', '%2e%2e/%2e%2e/%2e%2e/%2e%2e/outside',
                       // Each of these is looked up as cleanPath leaves it, from /layouts, as before, or starts
                       // with two slashes once the locator removes /WEB-INF; none names a file outside the views
                       // directory.
                       '../WEB-INF/OUTSIDE/outside', '../WEB-INF\\\\OUTSIDE/outside',
                       '../WEB-INFfile:OUTSIDE/outside', '../WEB-INFgrails-app/views/file:OUTSIDE/outside',
                       '../grails-app/views/grails-app/views/file:OUTSIDE/outside',
                       '../WEB-INFclasspath:/org/grails/plugins/sitemesh3/outsideViews',
                       '../grails-app/views/file:OUTSIDE/outside',
                       '../grails-app/views/classpath:/org/grails/plugins/sitemesh3/outsideViews']
    }

    private static Content emptyContent() {
        new InMemoryContent()
    }
}

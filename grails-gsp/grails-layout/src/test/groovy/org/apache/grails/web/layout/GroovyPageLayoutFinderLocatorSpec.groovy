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

import java.nio.file.Files
import java.nio.file.Path

import jakarta.servlet.http.HttpServletRequest

import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.FileUrlResource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.support.GenericWebApplicationContext
import org.springframework.web.servlet.View
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import org.grails.gsp.GroovyPageResourceLoader
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.servlet.view.GrailsViewResolver

/**
 * Looks layouts up by name through a real locator, with the loaders a development application has: the GSP resource
 * loader, whose base resource is the project directory, and the web application context.
 */
class GroovyPageLayoutFinderLocatorSpec extends Specification {

    @TempDir
    Path tempDir

    String outside
    GenericWebApplicationContext applicationContext
    GroovyPageLayoutFinder layoutFinder
    HttpServletRequest request = new MockHttpServletRequest()

    def setup() {
        Path projectDir = tempDir.resolve('project')
        Path views = projectDir.resolve('grails-app/views')
        Files.createDirectories(views.resolve('layouts'))
        Files.createDirectories(views.resolve('shared'))
        Files.writeString(views.resolve('layouts/main.gsp'), 'main')
        Files.writeString(views.resolve('shared/main.gsp'), 'shared')
        // Above the project directory, which grails-app/views/../../.. reaches.
        Files.writeString(tempDir.resolve('outside.gsp'), 'outside')
        outside = tempDir.toAbsolutePath().toString().replace('\\', '/')

        String base = projectDir.toUri().toString()
        applicationContext = new GenericWebApplicationContext(
                new MockServletContext(base.substring(0, base.length() - 1), new DefaultResourceLoader()))
        applicationContext.refresh()

        GrailsConventionGroovyPageLocator locator = new GrailsConventionGroovyPageLocator()
        // As GroovyPagesGrailsPlugin sets it up in development: its base resource "file:<project>/" is a FileUrlResource.
        locator.addResourceLoader(new GroovyPageResourceLoader(baseResource: new FileUrlResource(projectDir.toUri().toURL())))
        locator.addResourceLoader(applicationContext)

        layoutFinder = new GroovyPageLayoutFinder()
        // Resolves a layout path to a view where the locator finds a page for it, as the GSP view resolver does.
        layoutFinder.viewResolver = Stub(GrailsViewResolver) {
            resolveViewName(_, _) >> { String path, Locale locale -> locator.findViewByPath(path) != null ? Stub(View) : null }
        }
    }

    def cleanup() {
        applicationContext?.close()
    }

    void 'a layout name that stays in the views directory names its layout'() {
        expect:
        layoutFinder.getNamedDecorator(request, 'main', false) != null
        layoutFinder.getNamedDecorator(request, '../shared/main', false) != null
    }

    @Unroll('a layout name that reaches outside the views directory names no layout: #name')
    void 'a layout name that reaches outside the views directory names no layout'() {
        expect:
        layoutFinder.getNamedDecorator(request, name.replace('OUTSIDE', outside), false) == null

        where:
        name << ['../../../../outside', 'x\\y/../../../../outside', '../WEB-INF../outside',
                 '../WEB-INFfile:OUTSIDE/outside', '../WEB-INFgrails-app/views/file:OUTSIDE/outside',
                 '../grails-app/views/file:OUTSIDE/outside', '../grails-app/views/grails-app/views/file:OUTSIDE/outside',
                 '../WEB-INF/grails-app/views/file:OUTSIDE/outside']
    }
}

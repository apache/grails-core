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
package org.grails.web.gsp.io

import java.nio.file.Files
import java.nio.file.Path

import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.FileUrlResource
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.support.GenericWebApplicationContext
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import org.grails.gsp.GroovyPageResourceLoader
import org.grails.gsp.compiler.GroovyPageParser
import org.grails.gsp.io.GroovyPageCompiledScriptSource

/**
 * Looks pages up through the locator's public methods, with the loaders a development application has: the GSP
 * resource loader, whose base resource is the project directory, and the web application context.
 */
class GrailsConventionGroovyPageLocatorPathSpec extends Specification {

    @TempDir
    Path tempDir

    Path projectDir
    String outside
    GrailsConventionGroovyPageLocator locator
    GenericWebApplicationContext applicationContext
    GroovyClassLoader pageClassLoader = new GroovyClassLoader()
    ClassLoader contextClassLoader

    def setup() {
        projectDir = tempDir.resolve('project')
        Path views = projectDir.resolve('grails-app/views')
        Files.createDirectories(views.resolve('book'))
        Files.createDirectories(views.resolve('shared'))
        Files.writeString(views.resolve('book/show.gsp'), 'show')
        Files.writeString(views.resolve('shared/main.gsp'), 'main')
        Files.writeString(views.resolve('shared/_row.gsp'), 'row')
        // Above the project directory, which grails-app/views/../../.. reaches.
        Files.writeString(tempDir.resolve('outside.gsp'), 'outside')
        Files.writeString(tempDir.resolve('_outside.gsp'), 'outside')
        outside = tempDir.toAbsolutePath().toString().replace('\\', '/')

        String base = projectDir.toUri().toString()
        applicationContext = new GenericWebApplicationContext(
                new MockServletContext(base.substring(0, base.length() - 1), new DefaultResourceLoader()))
        applicationContext.refresh()

        locator = new GrailsConventionGroovyPageLocator()
        // As GroovyPagesGrailsPlugin sets it up in development: its base resource "file:<project>/" is a FileUrlResource.
        locator.addResourceLoader(new GroovyPageResourceLoader(baseResource: new FileUrlResource(projectDir.toUri().toURL())))
        locator.addResourceLoader(applicationContext)
    }

    def cleanup() {
        applicationContext?.close()
        if (contextClassLoader != null) {
            Thread.currentThread().contextClassLoader = contextClassLoader
        }
    }

    void 'views and templates inside the views directory are found'() {
        expect:
        locator.findView('book', 'show') != null
        locator.findView('book', '../shared/main') != null
        locator.findViewByPath('/shared/main') != null
        locator.findTemplate('book', '/book/../shared/row') != null
        locator.findTemplateByPath('/shared/row') != null
    }

    @Requires({ File.separatorChar == ('\\' as char) })
    void 'on Windows a backslash in a view or template name is a separator, so .. after one may stay in the views directory'() {
        expect: 'book\\chapter is two directories, so the two .. return to the views directory'
        locator.findViewByPath('/book\\chapter/../../shared/main') != null
        locator.findView('book', '/book\\chapter/../../shared/main') != null
        locator.findTemplateByPath('/book\\chapter/../../shared/row') != null
        locator.findTemplate('book', '/book\\chapter/../../shared/row') != null
    }

    // Unix allows a backslash in a file name, which a resource loader that reads the file system directly takes as
    // part of the name; Windows reads it as a separator.
    @Requires({ File.separatorChar == ('/' as char) })
    void 'on Unix a view or template name with .. after a backslash is counted from the directory before it'() {
        expect: 'book\\chapter may be one directory on Unix, and the second .. would climb from it out of the views directory'
        locator.findViewByPath('/book\\chapter/../../shared/main') == null
        locator.findView('book', '/book\\chapter/../../shared/main') == null
        locator.findTemplateByPath('/book\\chapter/../../shared/row') == null
        locator.findTemplate('book', '/book\\chapter/../../shared/row') == null
    }

    @Unroll('a view name that reaches outside the views directory names no view: #name')
    void 'a view name that reaches outside the views directory names no view'() {
        expect:
        locator.findView('book', name.replace('OUTSIDE', outside)) == null
        locator.findViewByPath(name.replace('OUTSIDE', outside)) == null

        where:
        name << ['../../../../outside', 'x/../../../../../outside', '/../../../outside', '/a\\..\\..\\..\\..\\outside',
                 '/book\\chapter/../../../../../outside',
                 '/WEB-INFfile:OUTSIDE/outside',
                 '/grails-app/views/file:OUTSIDE/outside',
                 '/WEB-INFclasspath:/org/grails/web/gsp/io/outsideViews',
                 '/grails-app/views/classpath:/org/grails/web/gsp/io/outsideViews']
    }

    @Unroll('a template name that reaches outside the views directory names no template: #name')
    void 'a template name that reaches outside the views directory names no template'() {
        expect:
        locator.findTemplate('book', name.replace('OUTSIDE', outside)) == null
        locator.findTemplateByPath(name.replace('OUTSIDE', outside)) == null

        where:
        name << ['/book/../../../../outside', 'x/../../../../../outside', '/../../../outside', '/book\\chapter/../../../../../outside',
                 '/WEB-INFfile:OUTSIDE/outside',
                 '/grails-app/views/file:OUTSIDE/outside']
    }

    void 'with a precompiled view, a name that stays in the views directory finds it and one that reaches outside it finds nothing'() {
        given: 'the precompiled view /shared/main, and the files on disk'
        Class<?> page = compilePage('/shared/main.gsp', 'shared_main_gsp', 'page')
        locator.precompiledGspMap = ['/WEB-INF/grails-app/views/shared/main.gsp': page.name]

        expect:
        locator.findView('book', '../shared/main') instanceof GroovyPageCompiledScriptSource
        locator.findViewByPath('/shared/main') instanceof GroovyPageCompiledScriptSource
        locator.findView('book', '../../../../outside') == null
        locator.findViewByPath('/WEB-INFfile:OUTSIDE/outside'.replace('OUTSIDE', outside)) == null
    }

    void 'a precompiled page is reloaded from a URI that stays in the views directory, and not from one that reaches above it'() {
        given: 'a page compiled from a source that its file on disk no longer has'
        locator.reloadEnabled = true
        Class<?> page = compilePage('/shared/main.gsp', 'shared_main_reloaded_gsp', 'an earlier page')

        when:
        GroovyPageCompiledScriptSource inside = locator.createGroovyPageCompiledScriptSource(
                '/book/../shared/main.gsp', '/WEB-INF/grails-app/views/shared/main.gsp', page)
        GroovyPageCompiledScriptSource above = locator.createGroovyPageCompiledScriptSource(
                '/book/../../../../outside.gsp', '/WEB-INF/grails-app/views/shared/main.gsp', page)

        then:
        inside.reloadableScriptSource != null
        above.reloadableScriptSource == null
    }

    private Class<?> compilePage(String uri, String className, String compiledFrom) {
        GroovyPageParser parser = new GroovyPageParser(className, uri, uri,
                new ByteArrayInputStream('page'.bytes), 'UTF-8', 'HTML', null)
        parser.packageName = 'org.grails.web.gsp.io.pages'
        parser.className = className
        parser.sourceChecksum = GroovyPageParser.checksumOf(compiledFrom.bytes)
        StringWriter source = new StringWriter()
        parser.generateGsp(source)
        Class<?> page = pageClassLoader.parseClass(source.toString())
        // The locator loads a precompiled page by its name through the context class loader.
        if (contextClassLoader == null) {
            contextClassLoader = Thread.currentThread().contextClassLoader
            Thread.currentThread().contextClassLoader = pageClassLoader
        }
        page
    }

    void '/WEB-INF is removed from the start of a view name as before, and what is left is checked as it is looked up'() {
        given: 'a page named ...gsp in the views directory'
        Files.writeString(projectDir.resolve('grails-app/views/...gsp'), 'dots')

        expect: 'what is left of /WEB-INF...gsp is ...gsp, a page in the views directory'
        locator.findViewByPath('/WEB-INF..').scriptAsString == 'dots'
        locator.findViewByPath('/WEB-INF/grails-app/views/shared/main') != null

        and: 'what is left of /WEB-INF../outside reaches above the views directory'
        locator.findViewByPath('/WEB-INF../outside') == null
        locator.findViewByPath('/WEB-INF../../../outside') == null
    }
}

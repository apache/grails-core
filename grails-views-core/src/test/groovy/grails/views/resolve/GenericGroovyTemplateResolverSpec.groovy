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
package grails.views.resolve

import java.nio.file.Files
import java.nio.file.Path

import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import grails.plugins.GrailsPluginManager
import grails.views.ViewConfiguration
import org.grails.plugins.DefaultGrailsPlugin

class GenericGroovyTemplateResolverSpec extends Specification {

    @TempDir
    Path tempDir

    Path viewsDir

    def setup() {
        viewsDir = tempDir.resolve('a/b/app/grails-app/views')
        Files.createDirectories(viewsDir.resolve('book'))
        Files.createDirectories(viewsDir.resolve('shared'))
        // A view's path with a format suffix, as JSON views look it up: /book/show_json_<version>.gson.
        Files.createDirectories(viewsDir.resolve('book/show_json_'))
        Files.writeString(viewsDir.resolve('book/show.gson'), 'json {}')
        Files.writeString(viewsDir.resolve('shared/_item.gson'), 'json {}')
        // Above the views directory, which grails-app/views/../../../.. reaches.
        Files.writeString(tempDir.resolve('a/b/outside.gson'), 'json {}')
        // Above a binary plugin's project directory, which grails-app/views/../../.. reaches, and where the
        // application's views directory does not reach with as many segments.
        Files.createDirectories(tempDir.resolve('plugin/grails-app/views/book'))
        Files.writeString(tempDir.resolve('plugin-outside.gson'), 'json {}')
    }

    void 'a template path that uses .. and stays in the views directory resolves'() {
        given:
        GenericGroovyTemplateResolver resolver = new GenericGroovyTemplateResolver(baseDir: viewsDir.toFile())

        expect:
        resolver.resolveTemplate('/book/show.gson') != null
        resolver.resolveTemplate('/book/../shared/_item.gson') != null
    }

    @Unroll('a template path that reaches above the views directory resolves no template: #path')
    void 'a template path that reaches above the views directory resolves no template'() {
        given:
        GenericGroovyTemplateResolver resolver = new GenericGroovyTemplateResolver(baseDir: viewsDir.toFile())

        expect:
        resolver.resolveTemplate(path) == null

        where:
        path << ['/book/../../../../outside.gson', '/../../../outside.gson', '../../../outside.gson',
                 '/book/./../../../../outside.gson', '//../../../outside.gson',
                 '/book/show_json_/../../../../../outside.gson']
    }

    @Unroll('a template path that reaches above a binary plugin\'s views directory resolves no template: #path')
    void 'a template path that reaches above a binary plugin\'s views directory resolves no template'() {
        given: 'a binary plugin with a project directory, and an application where the path names no file'
        DefaultGrailsPlugin plugin = Stub {
            getProjectDirectory() >> tempDir.resolve('plugin').toFile()
        }
        GrailsPluginManager pluginManager = Stub {
            getAllPlugins() >> [plugin]
        }
        ViewConfiguration configuration = Stub {
            getTemplatePath() >> viewsDir.toString()
            getPackageName() >> ''
        }
        PluginAwareTemplateResolver resolver = new PluginAwareTemplateResolver(configuration)
        resolver.pluginManager = pluginManager

        expect:
        resolver.resolveTemplate(path) == null

        where:
        path << ['/../../../plugin-outside.gson', '/book/../../../../plugin-outside.gson']
    }

    @Requires({ !os.windows })
    void 'a directory whose name contains a backslash is one directory to climb out of, as on Unix'() {
        given: 'views directories that each have a directory named w\\x\\y\\z, which Unix reads as one name'
        Files.createDirectories(viewsDir.resolve('w\\x\\y\\z'))
        Files.createDirectories(tempDir.resolve('plugin/grails-app/views/w\\x\\y\\z'))
        GenericGroovyTemplateResolver resolver = new GenericGroovyTemplateResolver(baseDir: viewsDir.toFile())
        DefaultGrailsPlugin plugin = Stub {
            getProjectDirectory() >> tempDir.resolve('plugin').toFile()
        }
        ViewConfiguration configuration = Stub {
            getTemplatePath() >> viewsDir.toString()
            getPackageName() >> ''
        }
        PluginAwareTemplateResolver pluginResolver = new PluginAwareTemplateResolver(configuration)
        pluginResolver.pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> [plugin]
        }

        expect: 'four parent segments climb from it to the directory above the views directory, so neither resolves'
        resolver.resolveTemplate('/w\\x\\y\\z/../../../../outside.gson') == null
        pluginResolver.resolveTemplate('/w\\x\\y\\z/../../../../plugin-outside.gson') == null
    }

    @Requires({ !os.windows })
    void 'a backslash is part of a file name, as on Unix, so a path with one may stay in the views directory'() {
        given: 'a directory named ..\\..\\shared, which Unix reads as one name'
        Files.createDirectories(viewsDir.resolve('a/..\\..\\shared'))
        Files.writeString(viewsDir.resolve('a/..\\..\\shared/_item.gson'), 'item')
        GenericGroovyTemplateResolver resolver = new GenericGroovyTemplateResolver(baseDir: viewsDir.toFile())

        expect: 'no segment is .., so the path names the template'
        resolver.resolveTemplate('/a/..\\..\\shared/_item.gson') != null
    }

    @Requires({ os.windows })
    void 'a backslash is a separator, as on Windows, so .. after one may stay in the views directory'() {
        given:
        Files.createDirectories(viewsDir.resolve('book/chapter'))
        Files.createDirectories(viewsDir.resolve('shared'))
        Files.writeString(viewsDir.resolve('shared/_item.gson'), 'item')
        GenericGroovyTemplateResolver resolver = new GenericGroovyTemplateResolver(baseDir: viewsDir.toFile())

        expect: 'book\\chapter is two directories, so the two .. return to the views directory'
        resolver.resolveTemplate('/book\\chapter/../../shared/_item.gson') != null

        and: 'a third .. leaves it'
        resolver.resolveTemplate('/book\\chapter/../../../outside.gson') == null
    }

    void 'later plugin in topological order wins for both source and compiled views while the application still wins'() {
        given: 'two plugins in topological order [first, second] both shipping /book/show.gson, and an application without it'
        Path appViews = tempDir.resolve('precedence-app/grails-app/views')
        Files.createDirectories(appViews.resolve('book'))
        Path firstDir = tempDir.resolve('first-plugin')
        Path secondDir = tempDir.resolve('second-plugin')
        Files.createDirectories(firstDir.resolve('grails-app/views/book'))
        Files.createDirectories(secondDir.resolve('grails-app/views/book'))
        Path firstShow = Files.writeString(firstDir.resolve('grails-app/views/book/show.gson'), 'json { from "first" }')
        Path secondShow = Files.writeString(secondDir.resolve('grails-app/views/book/show.gson'), 'json { from "second" }')
        Path firstOnly = Files.writeString(firstDir.resolve('grails-app/views/book/list.gson'), 'json { from "first-only" }')

        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> firstShowClass = gcl.parseClass('class first_book_show_gson implements groovy.text.Template { Writable make() { null }; Writable make(Map b) { null } }')
        Class<?> secondShowClass = gcl.parseClass('class second_book_show_gson implements groovy.text.Template { Writable make() { null }; Writable make(Map b) { null } }')
        Class<?> firstListClass = gcl.parseClass('class first_book_list_gson implements groovy.text.Template { Writable make() { null }; Writable make(Map b) { null } }')

        DefaultGrailsPlugin first = Stub {
            getFileSystemShortName() >> 'first'
            getProjectDirectory() >> firstDir.toFile()
        }
        DefaultGrailsPlugin second = Stub {
            getFileSystemShortName() >> 'second'
            getProjectDirectory() >> secondDir.toFile()
        }
        ViewConfiguration configuration = Stub {
            getTemplatePath() >> appViews.toString()
            getPackageName() >> ''
        }
        PluginAwareTemplateResolver resolver = new PluginAwareTemplateResolver(configuration)
        resolver.classLoader = gcl
        resolver.pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> ([first, second] as grails.plugins.GrailsPlugin[])
        }

        expect: 'the later plugin wins when both plugins ship the view'
        resolver.resolveTemplate('/book/show.gson') == secondShow.toUri().toURL()
        resolver.resolveTemplateClass('/book/show.gson') == secondShowClass

        and: 'the earlier plugin still resolves views the later plugin does not provide'
        resolver.resolveTemplate('/book/list.gson') == firstOnly.toUri().toURL()
        resolver.resolveTemplateClass('/book/list.gson') == firstListClass

        when: 'the application supplies its own view'
        Path appShow = Files.writeString(appViews.resolve('book/show.gson'), 'json { from "app" }')
        Class<?> appShowClass = gcl.parseClass('class book_show_gson implements groovy.text.Template { Writable make() { null }; Writable make(Map b) { null } }')

        then: 'the application view wins over both plugins'
        resolver.resolveTemplate('/book/show.gson') == appShow.toUri().toURL()
        resolver.resolveTemplateClass('/book/show.gson') == appShowClass

        cleanup:
        gcl.close()
    }
}

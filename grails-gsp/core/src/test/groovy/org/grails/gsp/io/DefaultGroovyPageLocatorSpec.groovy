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

package org.grails.gsp.io

import java.nio.file.Files
import java.nio.file.Path

import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.core.io.UrlResource
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.gsp.GroovyPageBinding
import org.grails.gsp.GroovyPageResourceLoader
import org.grails.plugins.DefaultGrailsPlugin

class DefaultGroovyPageLocatorSpec extends Specification {

    @TempDir
    Path tempDir

    Path projectDir
    DefaultGroovyPageLocator locator

    def setup() {
        projectDir = tempDir.resolve('project')
        Files.createDirectories(projectDir.resolve('grails-app/views/shared'))
        Files.createDirectories(projectDir.resolve('grails-app/views/book'))
        Files.writeString(projectDir.resolve('grails-app/views/shared/main.gsp'), 'shared')
        // Above the project directory, which grails-app/views/../../.. reaches.
        Files.writeString(tempDir.resolve('outside.gsp'), 'outside')

        locator = new DefaultGroovyPageLocator()
        // Resolves a path against the project directory, as the GSP resource loader does in development: its base
        // resource is the file: URL of the project directory.
        locator.addResourceLoader(new DefaultResourceLoader() {
            @Override
            Resource getResource(String location) {
                new UrlResource(projectDir.toUri()).createRelative(location)
            }
        })
    }

    void 'a page URI that uses .. and stays in the application finds its page'() {
        expect:
        locator.findPage('/book/../shared/main.gsp') != null
        locator.findReloadablePage('/book/../shared/main.gsp') != null
    }

    @Requires({ File.separatorChar == ('\\' as char) })
    void 'on Windows a backslash in a page URI is a separator, so .. after one may stay in the application'() {
        expect: 'book\\chapter is two directories, so the two .. return to the views directory'
        locator.findPage('/book\\chapter/../../shared/main.gsp') != null
        locator.findPageInBinding('/book\\chapter/../../shared/main.gsp', null) != null
        locator.findPageInBinding(null, '/book\\chapter/../../shared/main.gsp', null) != null
        locator.findReloadablePage('/book\\chapter/../../shared/main.gsp') != null
    }

    // Where / is the only separator, as on Unix, a backslash may be part of a file name, so a directory named a\b
    // can be made; Windows reads it as two directories.
    @Requires({ File.separatorChar == ('/' as char) })
    void 'on Unix a backslash may be part of a directory name, so .. after one is counted from that directory'() {
        given: 'a directory named a\\b in the views directory, a page in it, and a page above the views directory'
        Files.createDirectories(projectDir.resolve('grails-app/views/a\\b'))
        Files.writeString(projectDir.resolve('grails-app/views/a\\b/page.gsp'), 'page')
        Files.writeString(projectDir.resolve('grails-app/secret.gsp'), 'secret')

        and: 'a locator whose resource loader reads the file system directly, as one whose base is a FileSystemResource does'
        DefaultGroovyPageLocator fileLocator = new DefaultGroovyPageLocator()
        fileLocator.addResourceLoader(new GroovyPageResourceLoader(baseResource: new FileSystemResource(projectDir.toString() + '/')))

        expect: 'that loader reads a\\b as one directory'
        fileLocator.findPage('/a\\b/page.gsp') != null

        and: 'so the second .. climbs from it out of the views directory, and the URI names no page'
        fileLocator.findPage('/a\\b/../../secret.gsp') == null
        fileLocator.findPageInBinding('/a\\b/../../secret.gsp', null) == null
        fileLocator.findPageInBinding(null, '/a\\b/../../secret.gsp', null) == null
        fileLocator.findReloadablePage('/a\\b/../../secret.gsp') == null

        and: 'the URI is checked the same way whatever loader looks it up, so it names no page with a loader that would read book\\chapter as two directories either'
        locator.findPage('/book\\chapter/../../shared/main.gsp') == null
        locator.findPageInBinding('/book\\chapter/../../shared/main.gsp', null) == null
    }

    void "a template looked up in a binding may step up into the binding's context path"() {
        given: 'a binding whose context path the template URI steps up into, staying inside the views directory'
        GroovyPageBinding binding = new GroovyPageBinding('/book')

        expect:
        locator.findPageInBinding(null, '/../shared/main.gsp', binding) != null

        and: 'stepping above the views directory from the context path still names no page'
        locator.findPageInBinding(null, '/../../../../outside.gsp', binding) == null
    }

    @Unroll('a page URI that reaches above the directory it is looked up in names no page: #uri')
    void 'a page URI that reaches above the directory it is looked up in names no page'() {
        expect:
        locator.findPage(uri) == null
        locator.findPageInBinding(uri, null) == null
        locator.findPageInBinding(null, uri, null) == null
        locator.findReloadablePage(uri) == null

        where:
        uri << ['/../../../outside.gsp', '/book/../../../../outside.gsp', '/../../../project/../outside.gsp',
                '\\..\\..\\..\\..\\outside.gsp', 'x:/../../../../outside.gsp', '/book\\chapter/../../../../../outside.gsp',
                // The views prefix is removed before the URI is looked up, so it cannot make up for the '..'.
                '/grails-app/views/book/../../outside.gsp', '/WEB-INF/grails-app/views/book/../../outside.gsp',
                // An empty segment is no directory to climb out of, though cleanPath counts it as one.
                '//../outside.gsp',
                // A URI that contains '%' names no page.
                '/%2e%2e/%2e%2e/%2e%2e/outside.gsp', '/%2E%2E/%2E%2E/%2E%2E/outside.gsp',
                '/..%2f..%2f..%2foutside.gsp', '/book/%2e%2e/%2e%2e/%2e%2e/%2e%2e/outside.gsp']
    }

    @Requires({ !os.windows })
    void 'a directory whose name contains a backslash is one directory to climb out of, as on Unix'() {
        given: 'a binary plugin whose views directory has a directory named w\\x\\y\\z, which Unix reads as one name'
        Path pluginDir = tempDir.resolve('plugin')
        Files.createDirectories(pluginDir.resolve('grails-app/views/w\\x\\y\\z'))
        locator.pluginManager = pluginManagerWith(pluginDir)

        expect: 'four parent segments climb from it to the directory above the plugin, so the URI names no page'
        locator.findPage('/w\\x\\y\\z/../../../../outside.gsp') == null
    }

    void "a page URI that does not start with a slash is looked up in a binary plugin's views directory"() {
        given: 'a binary plugin with a view, and a directory beside its views directory whose name starts with views'
        Path pluginDir = tempDir.resolve('plugin')
        Files.createDirectories(pluginDir.resolve('grails-app/views/shared'))
        Files.writeString(pluginDir.resolve('grails-app/views/shared/plugin.gsp'), 'plugin')
        Files.createDirectories(pluginDir.resolve('grails-app/viewsnested'))
        Files.writeString(pluginDir.resolve('grails-app/outside.gsp'), 'outside')
        locator.pluginManager = pluginManagerWith(pluginDir)

        expect: 'nested names no directory in the views directory, so the URI names no page'
        locator.findPage('nested/../outside.gsp') == null

        and:
        locator.findPage('shared/plugin.gsp') != null
        locator.findPage('/shared/plugin.gsp') != null
    }

    @Requires({ !os.windows })
    void "a binary plugin's project directory checks a URI as the file system reads it, whatever the locator checks"() {
        given: 'a binary plugin whose views directory has a directory named w\\x, which Unix reads as one name'
        Path pluginDir = tempDir.resolve('plugin')
        Files.createDirectories(pluginDir.resolve('grails-app/views/w\\x'))
        Files.createDirectories(pluginDir.resolve('grails-app/views/shared'))
        Files.writeString(pluginDir.resolve('grails-app/views/shared/plugin.gsp'), 'plugin')
        Files.writeString(pluginDir.resolve('grails-app/outside.gsp'), 'outside')

        and: 'a locator whose own check passes every URI, as a subclass that checks a URI as its search paths read it'
        DefaultGroovyPageLocator passingLocator = new DefaultGroovyPageLocator() {
            @Override
            protected boolean reachesAboveRoot(String uri) {
                false
            }
        }
        passingLocator.pluginManager = pluginManagerWith(pluginDir)

        expect: 'the second .. climbs from w\\x out of the views directory, so the project directory finds nothing'
        passingLocator.findPage('/w\\x/../../outside.gsp') == null
        passingLocator.findPageInBinding('/w\\x/../../outside.gsp', null) == null
        passingLocator.findPageInBinding('plugin', '/w\\x/../../outside.gsp', null) == null

        and: 'a URI that stays in the views directory is found there'
        passingLocator.findPage('/shared/plugin.gsp') != null
        passingLocator.findPageInBinding('plugin', '/shared/plugin.gsp', null) != null
    }

    @Requires({ !os.windows })
    void "a binary plugin's project directory reads a backslash as part of a file name, as Unix does"() {
        given: 'a directory named ..\\..\\shared, which Unix reads as one name, inside a plugin views directory'
        Path pluginDir = tempDir.resolve('plugin')
        Files.createDirectories(pluginDir.resolve('grails-app/views/a/..\\..\\shared'))
        Files.writeString(pluginDir.resolve('grails-app/views/a/..\\..\\shared/plugin.gsp'), 'plugin')
        and: 'a directory named a\\b, from which ../.. reaches a file above the views directory'
        Files.createDirectories(pluginDir.resolve('grails-app/views/a\\b'))
        Files.writeString(pluginDir.resolve('grails-app/outside.gsp'), 'outside')
        DefaultGroovyPageLocator locator = new DefaultGroovyPageLocator(pluginManager: pluginManagerWith(pluginDir))

        and: 'a binding whose page comes from the plugin'
        GroovyPageBinding binding = new GroovyPageBinding()
        binding.pagePlugin = locator.pluginManager.getGrailsPlugin('plugin')

        expect: 'no segment is .., so the URI stays in the views directory and names the file'
        locator.findPage('/a/..\\..\\shared/plugin.gsp') != null
        locator.findPageInBinding('/a/..\\..\\shared/plugin.gsp', null) != null
        locator.findPageInBinding('/a/..\\..\\shared/plugin.gsp', binding) != null
        locator.findPageInBinding('plugin', '/a/..\\..\\shared/plugin.gsp', null) != null

        and: 'read with / alone, a .. still climbs out of it'
        locator.findPage('/a\\b/../../outside.gsp') == null
        locator.findPageInBinding('/a\\b/../../outside.gsp', null) == null
        locator.findPageInBinding('/a\\b/../../outside.gsp', binding) == null
        locator.findPageInBinding('plugin', '/a\\b/../../outside.gsp', null) == null
    }

    @Requires({ File.separatorChar == ('\\' as char) })
    void "a binary plugin's project directory reads a backslash as a separator, as Windows does"() {
        given:
        Path pluginDir = tempDir.resolve('plugin')
        Files.createDirectories(pluginDir.resolve('grails-app/views/book/chapter'))
        Files.createDirectories(pluginDir.resolve('grails-app/views/shared'))
        Files.writeString(pluginDir.resolve('grails-app/views/shared/plugin.gsp'), 'plugin')
        // Above the views directory, which the third .. reaches.
        Files.writeString(pluginDir.resolve('grails-app/outside.gsp'), 'outside')
        DefaultGroovyPageLocator locator = new DefaultGroovyPageLocator(pluginManager: pluginManagerWith(pluginDir))

        and: 'a binding whose page comes from the plugin'
        GroovyPageBinding binding = new GroovyPageBinding()
        binding.pagePlugin = locator.pluginManager.getGrailsPlugin('plugin')

        expect: 'book\\chapter is two directories, so the two .. return to the views directory'
        locator.findPage('/book\\chapter/../../shared/plugin.gsp') != null
        locator.findPageInBinding('/book\\chapter/../../shared/plugin.gsp', null) != null
        locator.findPageInBinding('/book\\chapter/../../shared/plugin.gsp', binding) != null
        locator.findPageInBinding('plugin', '/book\\chapter/../../shared/plugin.gsp', null) != null

        and: 'a third .. leaves it'
        locator.findPage('/book\\chapter/../../../outside.gsp') == null
        locator.findPageInBinding('/book\\chapter/../../../outside.gsp', null) == null
        locator.findPageInBinding('/book\\chapter/../../../outside.gsp', binding) == null
        locator.findPageInBinding('plugin', '/book\\chapter/../../../outside.gsp', null) == null
    }

    private GrailsPluginManager pluginManagerWith(Path projectDirectory) {
        DefaultGrailsPlugin plugin = Stub {
            getProjectDirectory() >> projectDirectory.toFile()
            resolveView(_) >> null
        }
        Stub(GrailsPluginManager) {
            getAllPlugins() >> ([plugin] as GrailsPlugin[])
            getGrailsPlugin('plugin') >> plugin
        }
    }
}

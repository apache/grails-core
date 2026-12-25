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
package grails.gsp.boot

import java.nio.file.Files
import java.nio.file.Path

import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

import org.springframework.core.io.DefaultResourceLoader

import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.plugins.DefaultGrailsPlugin
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator

class GspTemplateRootLocatorSpec extends Specification {

    @TempDir
    Path tempDir

    GrailsConventionGroovyPageLocator locator

    def setup() {
        Path templateRoot = tempDir.resolve('templates')
        Files.createDirectories(templateRoot.resolve('grails-app/shared'))
        Files.writeString(templateRoot.resolve('grails-app/shared/_main.gsp'), 'main')
        // Above the template root, which /.. reaches.
        Files.writeString(tempDir.resolve('outside.gsp'), 'outside')

        GspAutoConfiguration.GspTemplateEngineAutoConfiguration config = new GspAutoConfiguration.GspTemplateEngineAutoConfiguration()
        config.templateRoots = [templateRoot.toUri().toString()] as String[]
        locator = config.groovyPageLocator()
        locator.resourceLoader = new DefaultResourceLoader()
    }

    void 'a template URI is looked up under the template root with grails-app/views, which .. may step out of'() {
        expect: 'the URI keeps grails-app/views under the template root, so .. stays below the root'
        locator.findPage('/grails-app/views/../shared/_main.gsp') != null
    }

    void 'a template URI that reaches above the template root names no page'() {
        expect:
        locator.findPage('/../outside.gsp') == null
        locator.findPage('/grails-app/views/../../../outside.gsp') == null
    }

    void 'a template URI is looked up with each \\ read as a /, as cleanPath reads it, so .. after one may stay below the root'() {
        expect: 'book\\chapter is two directories, so the two .. return to the template root'
        locator.findPage('/book\\chapter/../../grails-app/shared/_main.gsp') != null
        locator.findPage('/grails-app\\shared\\_main.gsp') != null
        locator.findTemplateByPath('/grails-app/book\\chapter/../../shared/main') != null
    }

    void 'a template URI with \\ that reaches above the template root names no page'() {
        expect:
        locator.findPage('/book\\chapter/../../../outside.gsp') == null
        locator.findPage('\\..\\outside.gsp') == null
        locator.findPage('/grails-app\\..\\..\\outside.gsp') == null
        locator.findPage('/%2e%2e/outside.gsp') == null
    }

    void 'with a plugin manager, a template URI is still checked as it is looked up under the template root'() {
        given: 'a plugin manager without plugins'
        locator.pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> new GrailsPlugin[0]
        }

        expect: 'book\\chapter is two directories under the template root, so the two .. return to the root'
        locator.findPage('/book\\chapter/../../grails-app/shared/_main.gsp') != null
        locator.findPage('/grails-app/views/../shared/_main.gsp') != null

        and: 'a URI that climbs above the template root names no page'
        locator.findPage('/book\\chapter/../../../outside.gsp') == null
    }

    @Requires({ !os.windows })
    void 'a binary plugin\'s project directory is looked up with the URI as given, as the file system reads it'() {
        given: 'a binary plugin whose views directory has a directory named book\\chapter, which Unix reads as one name'
        Path pluginDir = tempDir.resolve('plugin')
        Files.createDirectories(pluginDir.resolve('grails-app/views/book\\chapter'))
        Files.writeString(pluginDir.resolve('grails-app/views/plugin.gsp'), 'plugin')
        Files.writeString(pluginDir.resolve('grails-app/outside.gsp'), 'outside')
        DefaultGrailsPlugin plugin = Stub {
            getProjectDirectory() >> pluginDir.toFile()
            resolveView(_) >> null
        }
        locator.pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> ([plugin] as GrailsPlugin[])
        }

        expect: 'under the template root the URI names outside.gsp, which is not there, and the project directory reads book\\chapter as one directory, so the second .. leaves its views directory'
        locator.findPage('/book\\chapter/../../outside.gsp') == null

        and: 'a URI that stays under the template root is still found there with a binary plugin present'
        locator.findPage('/book\\chapter/../../grails-app/shared/_main.gsp') != null

        and: 'a URI that stays in the plugin\'s views directory is found there'
        locator.findPage('/plugin.gsp') != null
    }
}

/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.grails.gradle.plugin.urlmappings

import java.util.zip.ZipFile

import org.gradle.testkit.runner.GradleRunner

import org.grails.gradle.plugin.core.GradleSpecification

class GenerateUrlMappingsIndexTaskSpec extends GradleSpecification {

    void 'the #type project packages and refreshes its own index with the configuration cache'() {
        given: 'a project with the Grails plugin applied and no manually registered index task'
        GradleRunner runner = setupTestResourceProject(projectName)
        new File(runner.projectDir, 'build.gradle') << '''
            grails {
                bom = null
                cliAutoProvision = false
            }
        '''.stripIndent()
        File controllers = new File(runner.projectDir, 'grails-app/controllers/demo')
        controllers.mkdirs()
        File books = new File(controllers, 'UrlMappings.groovy')
        books.setText('''\
class UrlMappings {
    static mappings = {
        "/books"(controller: "book", action: "list")
        "/$controller/$action?"()
        "/dynamic"(controller: name, action: "list")
        get "/admin"(controller: "admin", action: "index")
        query "/books/search"(controller: "book", action: "search")
        group "/api", {
            "/status"(controller: "status", action: "health")
        }
    }
}
''', 'UTF-8')
        File reports = new File(controllers, 'ReportsUrlMappings.groovy')
        reports.setText('''\
class ReportsUrlMappings {
    static mappings = {
        "/reports"(controller: "report", action: "index")
    }
}
''', 'UTF-8')

        when: 'building the jar without resolving the fixture application dependencies'
        List<String> args = ['--configuration-cache', '-x', 'compileGroovy', '-x', 'compileJava']
        def initial = executeTask('jar', args)

        then:
        assertTaskSuccess('generateUrlMappingsIndex', initial)
        assertTaskSuccess('jar', initial)
        Properties index = packagedIndex(runner)
        index.'format.version' == '1'
        index.'artifact.type' == type
        index.'artifact.name' == artifact
        index.'mapping.count' == '5'
        patterns(index) == ['/admin', '/api/status', '/books', '/books/search', '/reports']
        index.'mapping.0.method' == 'GET'
        index.'mapping.0.controller' == 'admin'
        index.'mapping.2.controller' == 'book'
        index.'mapping.2.action' == 'list'
        index.'mapping.3.method' == 'QUERY'
        index.'mapping.3.controller' == 'book'
        index.'mapping.3.action' == 'search'

        when: 'a pattern changes without invalidating the configured task graph'
        books.setText(books.getText('UTF-8').replace('"/books"', '"/bücher"'), 'UTF-8')
        def changed = executeTask('jar', args)

        then:
        changed.output.contains('Configuration cache entry reused')
        assertTaskSuccess('generateUrlMappingsIndex', changed)
        patterns(packagedIndex(runner)) == ['/admin', '/api/status', '/books/search', '/bücher', '/reports']

        when: 'every mappings source has been removed'
        assert books.delete()
        assert reports.delete()
        def removed = executeTask('jar', args)

        then:
        assertTaskSuccess('generateUrlMappingsIndex', removed)
        Properties empty = packagedIndex(runner)
        empty.'mapping.count' == '0'
        !empty.containsKey('mapping.0.pattern')
        empty.'artifact.type' == type
        empty.'artifact.name' == artifact

        where:
        projectName              | type          | artifact
        'i18n-descriptor-app'    | 'application' | 'i18n-descriptor-app'
        'i18n-descriptor-plugin' | 'plugin'      | 'spring-security-demo'
    }

    private static Properties packagedIndex(GradleRunner runner) {
        File jar = new File(runner.projectDir, 'build/libs').listFiles().find { it.name.endsWith('.jar') }
        assert jar
        Properties index = new Properties()
        new ZipFile(jar).withCloseable { zip ->
            def entry = zip.getEntry('META-INF/grails/url-mappings.index')
            assert entry
            zip.getInputStream(entry).withReader('UTF-8') { reader -> index.load(reader) }
        }
        index
    }

    private static List<String> patterns(Properties index) {
        int count = Integer.parseInt(index.getProperty('mapping.count'))
        (0..<count).collect { int i -> index.getProperty("mapping.${i}.pattern") }
    }
}

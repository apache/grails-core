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
package org.grails.gradle.plugin.core

import java.util.jar.JarFile

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome

class ArtefactIndexFunctionalSpec extends GradleSpecification {

    private static final String OPTION = '-Pgrails.artefactIndex=true'

    void 'bootJar indexes only eligible classes and replaces the index when classes change or disappear'() {
        given:
        GradleRunner runner = setupTestResourceProject('main-class-configuration-cache')
        File sources = new File(runner.projectDir, 'src/main/groovy/example')
        new File(sources, 'Marker.groovy').text = '''
            package grails.example

            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy

            @Retention(RetentionPolicy.RUNTIME)
            @interface Marker {}

            @Retention(RetentionPolicy.CLASS)
            @interface Invisible {}
        '''.stripIndent()
        File models = new File(sources, 'Models.groovy')
        models.text = '''
            package example

            import grails.example.Marker
            import grails.example.Invisible

            @Marker class Order {
                @Marker static class Detail {}
            }
            @Marker class Book {}
            @Marker class gsp_index {}
            @Marker class model_gson {}
            @Invisible class Hidden {}
            @Deprecated class Other {}
            class Helper {}
        '''.stripIndent()

        when:
        BuildResult initial = executeTask('bootJar', [OPTION])

        then:
        assertTaskSuccess('generateArtefactIndex', initial)
        indexIn(runner) == 'grails-artefacts-v1 2\nexample.Book\nexample.Order\n'

        when:
        BuildResult unchanged = executeTask('bootJar', [OPTION])

        then:
        unchanged.output.contains('Configuration cache entry reused')
        unchanged.task(':generateArtefactIndex').outcome == TaskOutcome.UP_TO_DATE

        when:
        models.text = 'package example\n@grails.example.Marker class Customer {}'
        executeTask('bootJar', [OPTION])

        then:
        indexIn(runner) == 'grails-artefacts-v1 1\nexample.Customer\n'

        when:
        models.delete()
        executeTask('bootJar', [OPTION])

        then:
        indexIn(runner) == 'grails-artefacts-v1 0\n'

        when: 'the next build omits the opt-in'
        BuildResult disabled = executeTask('bootJar')

        then:
        disabled.task(':generateArtefactIndex') == null
        indexIn(runner) == null
    }

    void 'bootJar records a class with a compileOnly grails annotation without packaging that annotation'() {
        given:
        GradleRunner runner = setupTestResourceProject('main-class-configuration-cache')
        new File(runner.projectDir, 'build.gradle') << '''

            sourceSets {
                marker
            }
            dependencies {
                markerImplementation localGroovy()
                compileOnly sourceSets.marker.output
            }
        '''.stripIndent()
        File markerSources = new File(runner.projectDir, 'src/marker/groovy/grails/example')
        markerSources.mkdirs()
        new File(markerSources, 'CompileOnlyMarker.groovy').text = '''
            package grails.example

            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy

            @Retention(RetentionPolicy.RUNTIME)
            @interface CompileOnlyMarker {}
        '''.stripIndent()
        File appSources = new File(runner.projectDir, 'src/main/groovy/example')
        new File(appSources, 'BookController.groovy').text = '''
            package example

            import grails.example.CompileOnlyMarker

            @CompileOnlyMarker
            class BookController {}
        '''.stripIndent()

        when:
        BuildResult result = executeTask('bootJar', [OPTION])

        then:
        assertTaskSuccess('generateArtefactIndex', result)
        indexIn(runner) == 'grails-artefacts-v1 1\nexample.BookController\n'
        !archiveContains(runner, 'CompileOnlyMarker.class')
    }

    void 'an opt-in shared by a multi-project build leaves plugin projects alone'() {
        given:
        setupTestResourceProject('i18n-descriptor-plugin')

        when:
        BuildResult result = executeTask('tasks', [OPTION, '--all'])

        then:
        !result.output.contains('generateArtefactIndex')
    }

    private static boolean archiveContains(GradleRunner runner, String suffix) {
        File archive = new File(runner.projectDir, 'build/libs/main-class-configuration-cache.jar')
        new JarFile(archive).withCloseable { JarFile jar ->
            jar.entries().toList().any { it.name.endsWith(suffix) }
        }
    }

    private static String indexIn(GradleRunner runner) {
        File archive = new File(runner.projectDir, 'build/libs/main-class-configuration-cache.jar')
        new JarFile(archive).withCloseable { JarFile jar ->
            def entry = jar.getJarEntry('BOOT-INF/classes/META-INF/grails/artefacts.idx')
            entry == null ? null : jar.getInputStream(entry).getText('UTF-8')
        }
    }
}

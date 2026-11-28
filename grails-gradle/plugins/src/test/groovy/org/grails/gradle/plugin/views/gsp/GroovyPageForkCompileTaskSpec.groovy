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
package org.grails.gradle.plugin.views.gsp

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification

/**
 * Covers the inputs a page compilation the build registers itself is fingerprinted by.
 *
 * @since 9.0
 */
class GroovyPageForkCompileTaskSpec extends Specification {

    void 'a task without a classpath has no libraries, and no order of them, to compare'() {
        given:
            Project project = ProjectBuilder.builder().build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            task.projectClasses.from(project.file('classes'))

        when: 'the classpath is cleared, as AbstractCompile allows'
            task.classpath = null

        then:
            task.libraryClasspath.files.empty
            task.classpathLayout == []
            task.libraryGaps == []
    }
}

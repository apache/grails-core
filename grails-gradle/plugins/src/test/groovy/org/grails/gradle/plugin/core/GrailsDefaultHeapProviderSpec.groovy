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

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.JavaExec
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

/**
 * The heap the Grails Gradle plugin gives a forked JVM whose task does not name it: the maximum is never
 * below an initial heap that is named, whichever way its size is written.
 */
class GrailsDefaultHeapProviderSpec extends Specification {

    @TempDir
    File projectDir

    def "a JVM with #options is given #given"() {
        given:
        JavaExec task = javaExec()
        task.jvmArgs(jvmArgs)
        task.minHeapSize = minHeapSize

        expect:
        GrailsDefaultHeapProvider.heapOptionsFor(task) == given

        where:
        jvmArgs                                         | minHeapSize || given
        []                                              | null        || ['-Xms768m', '-Xmx768m']
        ['-Xms1073741824']                              | null        || ['-Xmx1073741824']
        ['-Xms786432k']                                 | null        || ['-Xmx768m']
        ['-Xms786433K']                                 | null        || ['-Xmx786433K']
        ['-Xms2g', '-XX:InitialHeapSize=3G']            | null        || ['-Xmx3G']
        ['-XX:MinHeapSize=1t', '-Xms2g']                | null        || ['-Xmx1t']
        ['-Xmsplenty']                                  | null        || ['-Xmx768m']
        []                                              | '1g'        || ['-Xmx1g']
        ['-Xms512m']                                    | '900m'      || ['-Xmx900m']
        ['-Xmx2g']                                      | '1g'        || []

        options = "the options ${jvmArgs}${minHeapSize == null ? '' : ' and minHeapSize ' + minHeapSize}"
    }

    def "a heap the task is given as it starts counts, and the other providers of its arguments are left as they are"() {
        given: 'a task with the provider of the plugin and one of its own'
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        JavaExec task = project.tasks.register('runIt', JavaExec).get()
        GrailsDefaultHeapProvider.addTo(task, project.providers)
        CommandLineArgumentProvider own = { ['-Dmine=true'] } as CommandLineArgumentProvider
        task.jvmArgumentProviders.add(own)
        GrailsDefaultHeapProvider plugin = task.jvmArgumentProviders.find { it instanceof GrailsDefaultHeapProvider } as GrailsDefaultHeapProvider

        expect: 'as the task is configured'
        plugin.asArguments().toList() == ['-Xms768m', '-Xmx768m']

        when: 'an action of the build names the maximum before the action of the plugin reads the task'
        task.jvmArgs('-Xmx2g')
        Action<? super Task> readsTheTask = task.actions.find { it.displayName.contains(GrailsDefaultHeapProvider.ACTION_NAME) }
        readsTheTask.execute(task)

        then:
        plugin.asArguments().toList() == []
        own.asArguments().toList() == ['-Dmine=true']
    }

    private JavaExec javaExec() {
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.tasks.register('runIt', JavaExec).get()
    }
}

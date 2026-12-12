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
package org.apache.grails.gradle.testselection.selection

import spock.lang.Specification
import spock.lang.Unroll

class ProjectGroupsSpec extends Specification {

    /**
     * The group of the root project ({@code :}, {@code :app}, {@code :app-shared} nested in {@code tools}), the group of
     * {@code :tools} ({@code :tools}, {@code :tools-cli}, and {@code :app-reports} nested in {@code app}), and
     * {@code :tools-docs}, which applies no plugin, nested in {@code tools}.
     */
    ProjectGroups groups = new ProjectGroups(aggregator: ':',
            projectDirs: [':': '', ':app': 'app', ':app-reports': 'app/reports', ':tools': 'tools', ':tools-cli': 'tools/cli',
                          ':app-shared': 'tools/shared', ':tools-docs': 'tools/docs'],
            foreignProjects: [':tools': ':tools', ':tools-cli': ':tools', ':app-reports': ':tools'])

    @Unroll
    void '#path belongs to #owner'() {
        expect:
        groups.foreignProjectOf(path) == owner
        groups.isOutside(path) == (owner != null)

        where:
        path                                                     || owner
        'tools/src/main/groovy/com/example/Tool.groovy'          || ':tools'
        'tools/build.gradle'                                     || ':tools'
        'tools/cli/src/main/groovy/com/example/Cli.groovy'       || ':tools-cli'
        // a foreign project nested in a member's directory is foreign
        'app/reports/src/main/groovy/com/example/Report.groovy'  || ':app-reports'
        // a member nested in a foreign project's directory is a member
        'tools/shared/src/main/groovy/com/example/Shared.groovy' || null
        // a project without the plugin nested in a foreign project's directory is not foreign
        'tools/docs/src/main/java/com/example/Docs.java'         || null
        'app/src/main/groovy/com/example/BookService.groovy'     || null
        // the root project's own files, and files of no project, go through the rules
        'build.gradle'                                           || null
        'gradle/libs.versions.toml'                              || null
        'scripts/deploy.sh'                                      || null
        // a directory name that only starts like a project's
        'toolsets/notes.groovy'                                  || null
        'tools\\src\\main\\groovy\\Tool.groovy'                  || ':tools'
    }

    void 'the root project is never foreign, so its files go through the rules in every group'() {
        given: 'the group of :tools, for which the root project belongs to another group'
        ProjectGroups tools = new ProjectGroups(aggregator: ':tools', projectDirs: [':': '', ':app': 'app', ':tools': 'tools'],
                foreignProjects: [':': ':', ':app': ':'])

        expect:
        !tools.isOutside('settings.gradle')
        !tools.isOutside('gradle/wrapper/gradle-wrapper.properties')
        !tools.isOutside('src/main/groovy/com/example/Root.groovy')
        tools.isOutside('app/src/main/groovy/com/example/BookService.groovy')
        !tools.isOutside('tools/src/main/groovy/com/example/Tool.groovy')
    }

    void 'without groups nothing is outside'() {
        expect:
        !new ProjectGroups().isOutside('tools/build.gradle')
    }
}

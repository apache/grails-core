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
package org.grails.gradle.plugin.commands

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.lang.TempDir

/**
 * Whether a project has a source of a tool, which decides whether a Grails plugin makes the companions
 * of its tools: a file of a source of Groovy or Java below a folder of sources, or any file below
 * {@code src/main/scripts}, and no file whose name starts with a dot.
 */
class ToolSourcesValueSourceSpec extends Specification {

    @TempDir
    Path projectDir

    def "a project with #files has a source of a tool the build runs: #has"() {
        given:
        Project project = ProjectBuilder.builder().withProjectDir(projectDir.toFile()).build()
        files.each { String file -> write(file) }

        expect:
        ToolSourceSets.hasCliSources(project) == has

        where:
        files                                                || has
        []                                                   || false
        ['src/cli/groovy/.gitkeep', 'src/cli/README.md']     || false
        ['src/cli/groovy/example/HelloTool.groovy']          || true
        ['grails-app/commands/example/HelloCommand.java']    || true
        ['src/main/scripts/.gitkeep']                        || false
        ['src/main/scripts/hello']                           || true
        ['src/standalone/groovy/example/LintTool.groovy']    || false
    }

    def "a source #depth folders below the folder is #seen"() {
        given:
        Path folder = projectDir.resolve('src/standalone')
        Path deepest = (1..depth).inject(folder) { Path parent, int level -> parent.resolve('d') }
        Files.createDirectories(deepest)
        Files.writeString(deepest.resolve('LintTool.groovy'), 'class LintTool {}')

        expect:
        ToolSourcesValueSource.has(folder, ToolSourcesValueSource.SOURCE_ENDINGS) == found

        where:
        depth                                     || found
        ToolSourcesValueSource.MAX_WALK_DEPTH - 1 || true
        ToolSourcesValueSource.MAX_WALK_DEPTH     || false

        seen = found ? 'seen' : 'not looked at'
    }

    // a folder that cannot be read is no folder of a user that has every right, as root has
    @IgnoreIf({ os.windows || System.getProperty('user.name') == 'root' })
    def "a folder that cannot be read is passed over, and the folders beside it are looked at"() {
        given:
        Path folder = projectDir.resolve('src/standalone/groovy')
        Path locked = Files.createDirectories(folder.resolve('locked'))
        Files.writeString(locked.resolve('LockedTool.groovy'), 'class LockedTool {}')
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString('---------'))

        expect:
        !ToolSourcesValueSource.has(folder, ToolSourcesValueSource.SOURCE_ENDINGS)

        when:
        write('src/standalone/groovy/open/OpenTool.groovy')

        then:
        ToolSourcesValueSource.has(folder, ToolSourcesValueSource.SOURCE_ENDINGS)

        cleanup:
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString('rwx------'))
    }

    private void write(String file) {
        Path path = projectDir.resolve(file)
        Files.createDirectories(path.parent)
        Files.writeString(path, 'content')
    }
}

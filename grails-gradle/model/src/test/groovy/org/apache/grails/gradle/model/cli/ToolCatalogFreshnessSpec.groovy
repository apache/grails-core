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
package org.apache.grails.gradle.model.cli

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit

import spock.lang.IgnoreIf
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * When a catalog of commands may be out of date: by the times the files it is made from were changed,
 * as the command line of Grails reads it and as the task that writes it holds itself to.
 */
class ToolCatalogFreshnessSpec extends Specification {

    private static final long WRITTEN = 1_700_000_000_000L

    @TempDir
    File project

    @TempDir
    File elsewhere

    File classes

    void setup() {
        classes = new File(project, 'build/classes/groovy/main')
        file('build.gradle', WRITTEN - 1000)
        file('settings.gradle', WRITTEN - 1000)
        file('gradle.properties', WRITTEN - 1000)
        file('grails-app/commands/example/GreetCommand.groovy', WRITTEN - 1000)
        file('src/cli/groovy/example/ReportTool.groovy', WRITTEN - 1000)
        file('src/standalone/java/example/CopyTool.java', WRITTEN - 1000)
        file('build/classes/groovy/main/META-INF/grails-tools/example.GreetCommand.json', WRITTEN - 1000)
        // the directories were changed when their files were written, which was before the catalog
        ['grails-app/commands/example', 'grails-app/commands', 'src/cli/groovy/example', 'src/cli/groovy', 'src/cli',
         'src/standalone/java/example', 'src/standalone/java', 'src/standalone', 'build/classes/groovy/main/META-INF/grails-tools'].each { String path ->
            new File(project, path).setLastModified(WRITTEN - 1000)
        }
    }

    def "a catalog that is as new as everything it is made from is not out of date"() {
        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null

        when: 'something is exactly as old as the catalog'
        file('build.gradle', WRITTEN)

        then: 'it is not newer'
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null
    }

    @Unroll
    def "a catalog that is older than #path is out of date, and that is named"() {
        given:
        file(path, WRITTEN + 1000)

        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == named

        where:
        path                                                                    | named
        'build.gradle'                                                          | 'build.gradle'
        'build.gradle.kts'                                                      | 'build.gradle.kts'
        'settings.gradle'                                                       | 'settings.gradle'
        'settings.gradle.kts'                                                   | 'settings.gradle.kts'
        'gradle.properties'                                                     | 'gradle.properties'
        'grails-app/commands/example/GreetCommand.groovy'                       | 'grails-app/commands'
        'grails-app/commands/example/deeper/OtherCommand.groovy'                | 'grails-app/commands'
        'grails-app/commands/example/OtherCommand.java'                         | 'grails-app/commands'
        'src/cli/groovy/example/ReportTool.groovy'                              | 'src/cli'
        'src/cli/groovy/example/deeper/OtherTool.groovy'                        | 'src/cli'
        'src/cli/java/example/OtherTool.java'                                   | 'src/cli'
        'src/standalone/java/example/CopyTool.java'                             | 'src/standalone'
        'src/standalone/groovy/example/OtherTool.groovy'                        | 'src/standalone'
        'build/classes/groovy/main/META-INF/grails-tools/example.Other.json' | 'build/classes/groovy/main/META-INF/grails-tools'
    }

    def "the directories of the sources of tools are looked at in their order: src/cli, src/standalone, grails-app/commands"() {
        given: 'a newer source in each of them'
        file('grails-app/commands/example/GreetCommand.groovy', WRITTEN + 1000)
        file('src/standalone/java/example/CopyTool.java', WRITTEN + 1000)
        file('src/cli/groovy/example/ReportTool.groovy', WRITTEN + 1000)

        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == 'src/cli'

        when:
        file('src/cli/groovy/example/ReportTool.groovy', WRITTEN - 1000)

        then:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == 'src/standalone'

        when:
        file('src/standalone/java/example/CopyTool.java', WRITTEN - 1000)

        then:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == 'grails-app/commands'
    }

    def "a resource of a source set of tools is not looked at, and its directory is"() {
        given: 'a resource written again, in a directory that is as old as the catalog'
        file('src/cli/resources/META-INF/grails-cli.factories', WRITTEN + 1000)
        file('src/standalone/resources/templates/report.txt', WRITTEN + 1000)
        ['src/cli/resources/META-INF', 'src/cli/resources', 'src/cli', 'src/standalone/resources/templates', 'src/standalone/resources',
         'src/standalone'].each { String path ->
            new File(project, path).setLastModified(WRITTEN - 1000)
        }

        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null
    }

    @Unroll
    def "without the directories of classes, those the Grails Gradle plugin has are looked at: #path"() {
        given:
        file(path, WRITTEN + 1000)
        new File(project, path).parentFile.setLastModified(WRITTEN - 1000)

        expect:
        ToolCatalogFreshness.changedSince(project, at(WRITTEN)) == named

        and: 'a reader that is given only the directory of the main classes does not see the others'
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == (path.contains('/main/') ? named : null)

        where:
        path                                                                          | named
        'build/classes/groovy/main/META-INF/grails-tools/example.Other.json'       | 'build/classes/groovy/main/META-INF/grails-tools'
        'build/classes/groovy/cli/META-INF/grails-tools/example.ReportTool.json'   | 'build/classes/groovy/cli/META-INF/grails-tools'
        'build/classes/groovy/standalone/META-INF/grails-tools/example.Copy.json'  | 'build/classes/groovy/standalone/META-INF/grails-tools'
    }

    def "a file of another ending is not looked at, and its directory is"() {
        given: 'a file of another ending, written again in a directory that is as old as the catalog'
        file('grails-app/commands/example/notes.txt', WRITTEN + 1000)
        new File(project, 'grails-app/commands/example').setLastModified(WRITTEN - 1000)

        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null

        when: 'a file is deleted, which changes its directory'
        new File(project, 'grails-app/commands/example/notes.txt').delete()
        new File(project, 'grails-app/commands/example').setLastModified(WRITTEN + 1000)

        then:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == 'grails-app/commands'
    }

    def "the descriptors of every directory of classes are looked at, also outside the project, which is then named by its path"() {
        given:
        File elsewhere = File.createTempDir()
        File descriptor = new File(elsewhere, 'META-INF/grails-tools/example.Elsewhere.json')
        descriptor.parentFile.mkdirs()
        descriptor.text = '{}'
        descriptor.setLastModified(WRITTEN + 1000)
        descriptor.parentFile.setLastModified(WRITTEN - 1000)

        expect:
        ToolCatalogFreshness.changedSince(project, [classes, elsewhere], at(WRITTEN)) == new File(elsewhere, 'META-INF/grails-tools').toPath().toString()

        cleanup:
        elsewhere.deleteDir()
    }

    def "places that are not there are not changed"() {
        given:
        File empty = File.createTempDir()

        expect:
        ToolCatalogFreshness.changedSince(empty, [new File(empty, 'build/classes/groovy/main')], at(WRITTEN)) == null

        cleanup:
        empty.deleteDir()
    }

    def "a directory with more entries than are looked at is taken for changed"() {
        given:
        File many = new File(project, 'grails-app/commands/many')
        many.mkdirs()
        (0..ToolCatalogFreshness.MAX_WALKED).each { int i ->
            File each = new File(many, "Command${i}.txt")
            each.text = ''
            each.setLastModified(WRITTEN - 1000)
        }
        many.setLastModified(WRITTEN - 1000)
        new File(project, 'grails-app/commands').setLastModified(WRITTEN - 1000)

        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == 'grails-app/commands'
    }

    @Unroll
    def "a directory at the deepest level that is looked at counts with its own time, and nothing below it is looked at: #what"() {
        given: 'a directory 24 levels below src/cli, with a source in it'
        String deepest = 'src/cli/' + (1..ToolCatalogFreshness.MAX_WALK_DEPTH).collect { "d${it}" }.join('/')
        file(deepest + '/Deep.groovy', WRITTEN + (long) sourceChanged)
        for (File each = new File(project, deepest); each != project; each = each.parentFile) {
            each.setLastModified(WRITTEN - 1000)
        }
        new File(project, deepest).setLastModified(WRITTEN + (long) directoryChanged)

        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == named

        where:
        what                                                      | directoryChanged | sourceChanged || named
        'the directory, which was changed after the catalog'      | 1000             | -1000         || 'src/cli'
        'a source in it, which was changed after the catalog'     | -1000            | 1000          || null
    }

    @Requires({ !os.windows && System.getProperty('user.name') != 'root' })
    def "a directory below the sources that cannot be read is passed over, and the rest is looked at"() {
        given: 'a directory that cannot be read, with a source in it that was changed after the catalog'
        File locked = new File(project, 'src/cli/groovy/locked')
        file('src/cli/groovy/locked/Newer.groovy', WRITTEN + 1000)
        locked.setLastModified(WRITTEN - 1000)
        new File(project, 'src/cli/groovy').setLastModified(WRITTEN - 1000)
        assert locked.setReadable(false, false)
        assert locked.list() == null

        expect:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null

        when: 'a source that can be read is written again'
        file('src/cli/groovy/example/ReportTool.groovy', WRITTEN + 1000)

        then:
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == 'src/cli'

        cleanup:
        locked.setReadable(true, false)
    }

    @IgnoreIf({ os.windows })
    def "a link with the ending of a source that leads to a directory counts for nothing, as new as it and the directory are"() {
        given: 'a directory that was changed after the catalog, and a link to it that is made now'
        File target = new File(elsewhere, 'sources')
        target.mkdirs()
        new File(target, 'Newer.groovy').text = ''
        target.setLastModified(WRITTEN + 1000)
        File link = new File(project, 'src/cli/groovy/example/Linked.groovy')
        Files.createSymbolicLink(link.toPath(), target.toPath())
        link.parentFile.setLastModified(WRITTEN - 1000)

        expect:
        Files.getLastModifiedTime(link.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis() > WRITTEN
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null
    }

    @IgnoreIf({ os.windows })
    def "a pipe with the ending of a source is no source, as new as it is"() {
        given: 'a named pipe made now, in a directory that was changed before the catalog'
        File pipe = new File(project, 'src/cli/groovy/example/Piped.groovy')
        Process mkfifo = new ProcessBuilder('mkfifo', pipe.path).redirectErrorStream(true).start()
        assert mkfifo.waitFor(30, TimeUnit.SECONDS) && mkfifo.exitValue() == 0
        pipe.parentFile.setLastModified(WRITTEN - 1000)

        expect:
        !Files.isRegularFile(pipe.toPath())
        Files.getLastModifiedTime(pipe.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis() > WRITTEN
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null
    }

    @IgnoreIf({ os.windows })
    def "a link below the sources is not followed"() {
        given: 'a link to a directory with a newer source'
        File target = File.createTempDir()
        File newer = new File(target, 'NewerCommand.groovy')
        newer.text = ''
        newer.setLastModified(WRITTEN + 1000)
        target.setLastModified(WRITTEN + 1000)
        Files.createSymbolicLink(new File(project, 'grails-app/commands/example/linked').toPath(), target.toPath())
        new File(project, 'grails-app/commands/example').setLastModified(WRITTEN - 1000)

        expect: 'the link is an entry of its directory and not a file of the ending, and what it points to is not looked at'
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == null

        cleanup:
        target.deleteDir()
    }

    @IgnoreIf({ os.windows })
    @Unroll
    def "#path as a link counts with the time of the file it leads to: #scenario"() {
        given: 'the place as a link, which is itself as new as this moment, later than the catalog'
        File target = new File(elsewhere, 'target')
        if (targetModified != null) {
            target.text = ''
            target.setLastModified(WRITTEN + (long) targetModified)
        }
        File link = new File(project, path)
        link.delete()
        Files.createSymbolicLink(link.toPath(), target.toPath())
        link.parentFile.setLastModified(WRITTEN - 1000)

        expect:
        Files.getLastModifiedTime(link.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis() > WRITTEN
        ToolCatalogFreshness.changedSince(project, [classes], at(WRITTEN)) == named

        where:
        path                                                                           | scenario                                | targetModified || named
        'build.gradle'                                                                 | 'a file that is newer than the catalog' | 1000           || 'build.gradle'
        'build.gradle'                                                                 | 'an older file behind a newer link'     | -1000          || null
        'build.gradle'                                                                 | 'no file'                               | null           || null
        'settings.gradle'                                                              | 'a file that is newer than the catalog' | 1000           || 'settings.gradle'
        'settings.gradle'                                                              | 'an older file behind a newer link'     | -1000          || null
        'gradle.properties'                                                            | 'a file that is newer than the catalog' | 1000           || 'gradle.properties'
        'gradle.properties'                                                            | 'no file'                               | null           || null
        'grails-app/commands/example/GreetCommand.groovy'                              | 'a file that is newer than the catalog' | 1000           || 'grails-app/commands'
        'grails-app/commands/example/GreetCommand.groovy'                              | 'an older file behind a newer link'     | -1000          || null
        'grails-app/commands/example/GreetCommand.groovy'                              | 'no file'                               | null           || null
        'build/classes/groovy/main/META-INF/grails-tools/example.GreetCommand.json' | 'a file that is newer than the catalog' | 1000           || 'build/classes/groovy/main/META-INF/grails-tools'
        'build/classes/groovy/main/META-INF/grails-tools/example.GreetCommand.json' | 'an older file behind a newer link'     | -1000          || null
    }

    @IgnoreIf({ os.windows })
    def "a file that is newer than the catalog is seen behind a link that is older than the catalog, and through a link to a link"() {
        given: 'a catalog that is written after the links were made, and a file that is written after the catalog'
        long written = System.currentTimeMillis() + 3_600_000L
        File target = new File(elsewhere, 'target')
        target.text = ''
        target.setLastModified(written + 1000)
        File between = new File(elsewhere, 'between')
        Files.createSymbolicLink(between.toPath(), target.toPath())
        File link = new File(project, 'build.gradle')
        link.delete()
        Files.createSymbolicLink(link.toPath(), between.toPath())

        expect:
        Files.getLastModifiedTime(link.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis() < written
        ToolCatalogFreshness.changedSince(project, [classes], at(written)) == 'build.gradle'

        when: 'the file is as old as the catalog'
        target.setLastModified(written)

        then:
        ToolCatalogFreshness.changedSince(project, [classes], at(written)) == null
    }

    def "the rule names the places the command line reads the catalog by"() {
        expect:
        ToolCatalogFreshness.BUILD_FILES == ['build.gradle', 'build.gradle.kts', 'settings.gradle', 'settings.gradle.kts', 'gradle.properties', 'gradle/libs.versions.toml']
        ToolCatalogFreshness.TOOL_SOURCES == ['src/cli', 'src/standalone', 'grails-app/commands']
        ToolCatalogFreshness.TOOL_SOURCES == [ToolBuildNames.CLI_SOURCE_FOLDER, ToolBuildNames.STANDALONE_SOURCE_FOLDER, ToolBuildNames.LEGACY_SOURCE_FOLDER]
        ToolCatalogFreshness.SOURCE_ENDINGS == ['.groovy', '.java']
        ToolCatalogFreshness.CLASSES_DIRECTORIES == ['build/classes/groovy/main', 'build/classes/groovy/cli', 'build/classes/groovy/standalone']
        ToolCatalogFreshness.COMMAND_SOURCES == 'grails-app/commands'
        ToolCatalogFreshness.SOURCE_ENDING == '.groovy'
        ToolCatalogFreshness.DESCRIPTORS == 'META-INF/grails-tools'
        ToolCatalogFreshness.DESCRIPTORS == ToolDescriptor.DIRECTORY
        ToolCatalogFreshness.DESCRIPTOR_ENDING == '.json'
        ToolCatalogFreshness.MAX_WALKED == 4096
        ToolCatalogFreshness.MAX_WALK_DEPTH == 24
    }

    private File file(String path, long modified) {
        File file = new File(project, path)
        file.parentFile.mkdirs()
        if (!file.exists()) {
            file.text = ''
        }
        file.setLastModified(modified)
        file
    }

    private static FileTime at(long millis) {
        FileTime.fromMillis(millis)
    }
}

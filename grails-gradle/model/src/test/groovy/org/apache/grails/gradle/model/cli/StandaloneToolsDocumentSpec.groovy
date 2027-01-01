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
import java.nio.file.attribute.FileTime

import spock.lang.IgnoreIf
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

class StandaloneToolsDocumentSpec extends Specification {

    @TempDir
    File dir

    def "the commands of a catalog that run as a process of their own are the ones with the target standalone, each with the class path it runs with"() {
        given:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add(ToolCatalogBuilder.ORIGIN_APPLICATION, element('application', [['demo.LocalCommand', 'local', 'standalone'], ['demo.ReportCommand', 'report', 'application']]))
        builder.add('org.example:tool-cli:1.0', element('tool', [['tool.ToolCommand', 'tool', 'standalone'], ['tool.BuildCommand', 'build-tool', 'application']]))

        expect:
        StandaloneToolsDocument.toolsOf(builder.toJson().getBytes('US-ASCII')) == [local: 'application', tool: 'dependencies']
        StandaloneToolsDocument.toolsOf('not a catalog'.bytes) == [:]
        StandaloneToolsDocument.toolsOf('{"tools":[{"name":"Not A Name","target":"standalone"},7]}'.bytes) == [:]
        StandaloneToolsDocument.toolsOf('{"commands":[{"name":"local","target":"standalone"}]}'.bytes) == [:]
        StandaloneToolsDocument.toolsOf('[{"name":"local","target":"standalone"}]'.bytes) == [:]
        StandaloneToolsDocument.toolsOf('{"tools":[{"name":7,"target":"standalone"},{"name":"local","target":"standalone"}]}'.bytes) == [local: 'dependencies']
    }

    @Unroll
    def "#shown is a path a document has: #taken"() {
        expect:
        StandaloneToolsDocument.isPath(path) == taken

        where:
        path                                  || taken
        '/h/a b.jar'                          || true
        '/h/' + 'a' * 1021                    || true
        '/h/' + 'a' * 1022                    || false
        ''                                    || false
        null                                  || false
        '/h/a' + File.pathSeparator + 'b.jar' || false
        '/h/a\u0007.jar'                      || false
        '/h/a\u2028.jar'                      || false
        '/h/a\u2029.jar'                      || false

        shown = path == null ? 'nothing' : path.length() > 40 ? "a path of ${path.length()} characters".toString() : StrictJson.write(path)
    }

    def "a document has the class path of the commands it lists, the same text for the same values"() {
        when:
        String json = StandaloneToolsDocument.write(['local', 'tool'], ['/p/build/classes', '/h/a.jar', '/h/b \u00e9.jar'], ['/p/src/main/groovy'], 21, null)

        then:
        json == '{"format":1,"tools":["local","tool"],"classpath":["/p/build/classes","/h/a.jar","/h/b \\u00e9.jar"],' +
                '"sources":["/p/src/main/groovy"],"java":21}\n'
        ((Map) StrictJson.parse(json, 4)).classpath == ['/p/build/classes', '/h/a.jar', '/h/b \u00e9.jar']
    }

    def "a document without a tool has no path, and one for tools that are compiled from no source of the project names no source"() {
        expect:
        StandaloneToolsDocument.write([], ['/p/build/classes', '/h/a.jar'], ['/p/src'], 21, 'never said') ==
                '{"format":1,"tools":[],"classpath":[],"sources":[],"java":21}\n'
        StandaloneToolsDocument.write(['tool'], ['/h/a.jar'], [], 21, null) ==
                '{"format":1,"tools":["tool"],"classpath":["/h/a.jar"],"sources":[],"java":21}\n'
    }

    @Unroll
    def "a class path that #what is not written down, and the document says that the build runs the tools"() {
        when:
        Map document = (Map) StrictJson.parse(StandaloneToolsDocument.write(['tool', 'local'], application + dependencies, sources, 21, given), 4)

        then:
        document.tools == ['tool', 'local']
        document.classpath == []
        document.sources == []
        document.throughGradle == reason

        where:
        what                                 | application | dependencies                         | sources                           | given                 || reason
        'the build says it runs itself'      | ['/p/c']    | ['/h/a.jar']                         | ['/p/s']                          | "of the\nbuild \u00e9" || 'of the?build ?'
        'has too many entries'               | ['/p/c']    | (1..4096).collect { "/h/${it}.jar" } | ['/p/s']                          | null                  || 'the class path of the tools has more than 4096 entries'
        'has a path that is too long'        | ['/p/c']    | ['/h/' + ('a' * 1024)]               | ['/p/s']                          | null                  || 'a path of the class path of the tools has more than 1024 characters, a control character or the character that separates the entries of a class path'
        'has a path with a line break'       | ['/p/c']    | ['/h/a\n.jar']                       | ['/p/s']                          | null                  || 'a path of the class path of the tools has more than 1024 characters, a control character or the character that separates the entries of a class path'
        'has a path with the separator'      | ['/p/c']    | ['/h/a' + File.pathSeparator + 'b']  | ['/p/s']                          | null                  || 'a path of the class path of the tools has more than 1024 characters, a control character or the character that separates the entries of a class path'
        'is of too many source directories'  | ['/p/c']    | ['/h/a.jar']                         | (1..257).collect { "/p/s${it}" }  | null                  || 'the project has more than 256 directories of sources'
        'has an empty path'                  | ['/p/c']    | ['']                                 | ['/p/s']                          | null                  || 'a path of the class path of the tools has more than 1024 characters, a control character or the character that separates the entries of a class path'
        'the build says it runs, at length'  | ['/p/c']    | ['/h/a.jar']                         | ['/p/s']                          | 'why ' * 150          || ('why ' * 100)
    }

    def "a document is never longer than what reads it reads"() {
        when: 'as many entries as a document has, each as long as a path can be'
        List<String> dependencies = (1..4095).collect { '/h/' + ('a' * 1015) + String.format('%05d', it) }
        String json = StandaloneToolsDocument.write(['tool'], dependencies, [], 21, null)

        then:
        json.length() <= StandaloneToolsDocument.MAX_BYTES
        ((Map) StrictJson.parse(json, 4)).throughGradle == "the class path of the tools does not fit into ${StandaloneToolsDocument.MAX_BYTES} bytes"
    }

    def "a source that was changed after an instant is found: a file written again, a new file, and nothing in a directory that is not there"() {
        given:
        File sources = new File(dir, 'src/main/groovy')
        File nested = new File(sources, 'demo')
        nested.mkdirs()
        File source = new File(nested, 'Thing.groovy')
        source.text = 'class Thing { }\n'
        long then = System.currentTimeMillis() - 60_000
        [source, nested, sources, sources.parentFile, sources.parentFile.parentFile, dir]*.setLastModified(then)
        List<String> directories = [new File(dir, 'not/there').path, sources.path]

        expect: 'nothing was changed after the newest of them'
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(then)) == null

        when: 'a file is written again'
        source.setLastModified(then + 5000)

        then:
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(then)) == sources.path
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(then + 5000)) == null

        when: 'a file is added, which changes its directory'
        new File(nested, 'Other.groovy').text = 'class Other { }\n'

        then:
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(then + 5000)) == sources.path
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(System.currentTimeMillis() + 60_000)) == null
    }

    def "a directory of sources that was deleted after an instant is found, and one that never was there is not"() {
        given:
        File sources = new File(dir, 'src/standalone')
        File groovy = new File(sources, 'groovy')
        groovy.mkdirs()
        new File(groovy, 'Thing.groovy').text = 'class Thing { }\n'
        long then = System.currentTimeMillis() - 60_000
        groovy.eachFile { File each -> assert each.setLastModified(then) }
        [groovy, sources, sources.parentFile, dir]*.setLastModified(then)
        List<String> directories = [groovy.path, new File(sources, 'java').path]

        expect: 'the directory that never was there counts for nothing'
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(then)) == null

        when: 'one directory of the sources is deleted, which changes the directory it was in'
        assert groovy.deleteDir()

        then:
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(then)) == groovy.path
        StandaloneToolsDocument.changedSince(directories, FileTime.fromMillis(System.currentTimeMillis() + 60_000)) == null

        when: 'all of the sources are deleted, which changes the directory above them'
        assert sources.setLastModified(then)
        assert sources.deleteDir()

        then:
        StandaloneToolsDocument.changedSince([sources.path], FileTime.fromMillis(then)) == sources.path
    }

    @IgnoreIf({ os.windows })
    @Unroll
    def "a link among the sources counts with the time of the file it leads to, and any other link with its own: a link to #what"() {
        given: 'sources that were changed before an instant, and a link made after it'
        File sources = new File(dir, 'src/standalone/groovy')
        sources.mkdirs()
        long then = System.currentTimeMillis() - 60_000
        File target = new File(dir, 'elsewhere/Target.groovy')
        if (kind == 'file') {
            target.parentFile.mkdirs()
            target.text = 'class Target { }\n'
            assert target.setLastModified(then + (long) changed)
        } else if (kind == 'directory') {
            target.mkdirs()
            assert target.setLastModified(then - 1000)
        }
        Files.createSymbolicLink(new File(sources, 'Linked.groovy').toPath(), target.toPath())
        assert sources.setLastModified(then - 1000)

        expect:
        StandaloneToolsDocument.changedSince([sources.path], FileTime.fromMillis(then)) == (isChanged ? sources.path : null)

        where:
        what                                           | kind        | changed || isChanged
        'a file changed before the instant'            | 'file'      | -1000   || false
        'a file changed after the instant'             | 'file'      | 1000    || true
        'nothing, which counts as the new link it is'  | 'nothing'   | null    || true
        'a directory, which counts as the new link'    | 'directory' | null    || true
    }

    @Requires({ !os.windows && System.getProperty('user.name') != 'root' })
    def "a directory among the sources that cannot be read is passed over, and the rest is looked at"() {
        given: 'sources that were changed before an instant, with a directory that cannot be read and has a newer file in it'
        File sources = new File(dir, 'src/standalone/groovy')
        File locked = new File(sources, 'locked')
        locked.mkdirs()
        File source = new File(sources, 'Thing.groovy')
        source.text = 'class Thing { }\n'
        new File(locked, 'Newer.groovy').text = 'class Newer { }\n'
        long then = System.currentTimeMillis() - 60_000
        [source, locked, sources]*.setLastModified(then - 1000)
        assert locked.setReadable(false, false)
        assert locked.list() == null

        expect:
        StandaloneToolsDocument.changedSince([sources.path], FileTime.fromMillis(then)) == null

        when: 'a file it can read is written again'
        source.setLastModified(then + 1000)

        then:
        StandaloneToolsDocument.changedSince([sources.path], FileTime.fromMillis(then)) == sources.path

        cleanup:
        locked.setReadable(true, false)
    }

    def "the entries of the directories of sources are counted together, and the directory that passes 100000 is taken for changed"() {
        given: 'a directory of 999 files, which is 1000 entries with itself, and an empty one: nothing in them is newer than the instant'
        File many = new File(dir, 'many')
        many.mkdirs()
        (1..999).each { int number -> new File(many, "Source${number}.groovy").text = '' }
        File empty = new File(dir, 'empty')
        empty.mkdirs()
        FileTime later = FileTime.fromMillis(System.currentTimeMillis() + 3_600_000)

        expect: 'a directory given again is looked at again, and 100 times 1000 entries are as many as are looked at'
        StandaloneToolsDocument.changedSince([many.path] * 100, later) == null

        and: 'one entry more cannot be said to be unchanged'
        StandaloneToolsDocument.changedSince([many.path] * 100 + [empty.path], later) == empty.path
        StandaloneToolsDocument.changedSince([empty.path] + [many.path] * 100, later) == many.path
    }

    private File element(String name, List<List<String>> commands) {
        File element = new File(dir, name)
        new File(element, 'META-INF').mkdirs()
        new File(element, 'META-INF/grails-cli.factories').text = 'org.apache.grails.core.cli.ApplicationCommand=' + commands.collect { it[0] }.join(',') + '\n'
        commands.each { List<String> command ->
            File descriptor = new File(element, ToolDescriptor.location(command[0]))
            descriptor.parentFile.mkdirs()
            descriptor.text = ToolDescriptor.describe(command[0], command[1], 'Does it', command[2], command[0] != 'tool.BuildCommand', [])
        }
        element
    }
}

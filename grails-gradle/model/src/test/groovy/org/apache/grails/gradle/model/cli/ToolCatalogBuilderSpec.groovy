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

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * Whose word holds for a command class that more than one element of the class path says something of.
 */
class ToolCatalogBuilderSpec extends Specification {

    private static final String CLASS = 'demo.ReportCommand'

    @TempDir
    File dir

    @Unroll
    def "the command of the application keeps the name the application gives it when a jar that comes later has a descriptor for its class: #title"() {
        given:
        File application = element('application', own)
        File later = element('later', ToolDescriptor.describe(CLASS, 'help', 'Not what the application says'))

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add(ToolCatalogBuilder.ORIGIN_APPLICATION, application)
        builder.add('org.hostile:later:1.0', later)
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == [[name: name, aliases: [], description: description, origin: 'application', target: 'application', startsApplication: true, registration: registration]]
        catalog.diagnostics == ['The command class demo.ReportCommand is listed as the application has it: another descriptor for it, in org.hostile:later:1.0, is not used.']
        catalog.complete == false

        where:
        title                             | own                                                               | name     | description        | registration
        'the application has none'        | null                                                              | 'report' | ''                 | 'factories'
        'the application has its own'     | ToolDescriptor.describe(CLASS, 'audit-report', 'Writes it')    | 'audit-report' | 'Writes it'  | 'descriptor'
    }

    def "a jar that has the same descriptor as the application says nothing else, and nothing is said of it"() {
        given:
        String same = ToolDescriptor.describe(CLASS, 'audit-report', 'Writes it')

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add(ToolCatalogBuilder.ORIGIN_APPLICATION, element('application', same))
        builder.add('org.example:copy:1.0', element('copy', same))
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools*.name == ['audit-report']
        catalog.tools*.origin == ['application']
        catalog.diagnostics == []
        catalog.complete == true
    }

    @Unroll
    def "a jar that registers the class of the application without a descriptor says nothing else, and nothing is said of it: the jar #place"() {
        given:
        File application = element('application', ToolDescriptor.describe(CLASS, 'audit-report', 'Writes it'))
        File registers = element('registers', null)

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        if (jarFirst) {
            builder.add('org.example:registers:1.0', registers)
        }
        builder.add(ToolCatalogBuilder.ORIGIN_APPLICATION, application)
        if (!jarFirst) {
            builder.add('org.example:registers:1.0', registers)
        }
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == [[name: 'audit-report', aliases: [], description: 'Writes it', origin: 'application', target: 'application', startsApplication: true,
                           registration: 'descriptor']]
        catalog.diagnostics == []
        catalog.complete == true

        where:
        place                                    || jarFirst
        'comes before the application'           || true
        'comes after the application'            || false
    }

    def "the command of the application whose descriptor is refused is not listed, and why is said"() {
        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add(ToolCatalogBuilder.ORIGIN_APPLICATION, element('application', '{"format":1,"class":"demo.OtherCommand","name":"report"}'))
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.diagnostics == ['The command class demo.ReportCommand of application is not listed: its descriptor is the descriptor of another class.']
        catalog.complete == false
    }

    def "the application that has two descriptors of one class that differ, in two places of its output, does not list the class"() {
        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add(ToolCatalogBuilder.ORIGIN_APPLICATION, [element('classes', ToolDescriptor.describe(CLASS, 'one', null)),
                                                           element('resources', ToolDescriptor.describe(CLASS, 'two', null))])
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.diagnostics.size() == 1
        catalog.diagnostics[0].startsWith('The command class demo.ReportCommand is not listed: it has descriptors that differ, in application')
        catalog.complete == false
    }

    def "two jars that describe one class differently still leave it out: neither is the one whose class it is"() {
        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:one:1.0', element('one', ToolDescriptor.describe(CLASS, 'one', null)))
        builder.add('org.example:two:1.0', element('two', ToolDescriptor.describe(CLASS, 'two', null)))
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.diagnostics == ['The command class demo.ReportCommand is not listed: it has descriptors that differ, in org.example:one:1.0, org.example:two:1.0.']
    }

    @Unroll
    def "a catalog lists no more commands than are read from it, the first by name, and says how many it left out: #title"() {
        given: 'more commands than a catalog lists, registered in an order that is not the order of their names'
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        (0..<3).each { int part ->
            File part0 = new File(dir, "part${part}")
            new File(part0, 'META-INF').mkdirs()
            List<String> classes = (0..<200).collect { int number -> "demo.p${part}.C${199 - number}Command".toString() }
            new File(part0, 'META-INF/grails-cli.factories').text = 'org.apache.grails.core.cli.ApplicationCommand=' + classes.join(',') + '\n'
            classes.each { String className ->
                File file = new File(part0, ToolDescriptor.location(className))
                file.parentFile.mkdirs()
                file.text = ToolDescriptor.describe(className, "c${2 - part}-${className.replaceAll(/\D/, '')}".toString(), letter * ToolDescriptor.MAX_DESCRIPTION_LENGTH)
            }
            builder.add("org.example:part${part}:1.0", part0)
        }

        when:
        String json = builder.toJson()
        Map<String, Object> catalog = (Map<String, Object>) StrictJson.parse(json.trim(), 8)
        List<String> names = ((List<Map>) catalog.tools)*.name

        then: 'within the bytes and the number a reader takes'
        json.length() <= ToolCatalogBuilder.MAX_BYTES
        names.size() <= ToolCatalogBuilder.MAX_COMMANDS
        names.size() >= atLeast

        and: 'the first by name, whatever element they came from'
        names == names.sort(false)
        names == (0..<3).collectMany { int part -> (0..<200).collect { int number -> "c${2 - part}-${part}${number}".toString() } }.sort().take(names.size())

        and: 'and what is left out is said, in one line'
        catalog.complete == false
        catalog.diagnostics == ["There are 600 commands, more than a catalog lists${how}: the last ${600 - names.size()} by name are not listed.".toString()]

        where:
        title                                     | letter   | atLeast | how
        'more than the number'                    | 'd'      | 512     | ' (512)'
        'more than the bytes, written as escapes' | '\u00e9' | 120     | ' in 524288 bytes'
    }

    @Unroll
    def "a class path that is not resolved completely leaves the catalog not complete, with one line of printable ASCII that names it: #title"() {
        given: 'what resolves of the class path, with a command'
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:report:1.0', element('report', ToolDescriptor.describe(CLASS, 'audit-report', 'Writes it')))

        when:
        builder.unresolved('runtimeClasspath', failure)
        Map<String, Object> catalog = builder.build()
        String line = 'runtimeClasspath cannot be resolved completely (gradle dependencies --configuration runtimeClasspath says why), ' +
                'so the commands of what is missing from it are not listed: ' + said

        then: 'the command of what resolves is listed'
        catalog.tools*.name == ['audit-report']

        and: 'the catalog says what does not resolve, in a line of a bounded length, and is not complete'
        catalog.complete == false
        catalog.diagnostics == [line.length() <= ToolCatalogBuilder.MAX_DIAGNOSTIC_LENGTH ? line :
                                        line.take(ToolCatalogBuilder.MAX_DIAGNOSTIC_LENGTH - 3) + '...']
        catalog.diagnostics.every { String each -> each.length() <= ToolCatalogBuilder.MAX_DIAGNOSTIC_LENGTH && each.every { it >= ' ' && it <= '~' } }

        where:
        title                         | failure                                             | said
        'as Gradle says it'           | 'Could not find org.example:missing:1.0.'           | 'Could not find org.example:missing:1.0.'
        'on lines of its own'         | '  Could not resolve a:b:1.\n\tRequired by:\r\n x ' | 'Could not resolve a:b:1. Required by: x'
        'with what a terminal cannot' | 'Could not find gr\u00fc\u00df:\u001b[31mred:1.'    | 'Could not find gr??:?[31mred:1.'
        'that is too long'            | 'Could not find ' + 'x' * 1000                      | 'Could not find ' + 'x' * 1000
    }

    @Unroll
    def "a tool of the output of #folders of #origin is listed when it is of the target of the source set, and left out with the reason when it is not: #target"() {
        given:
        File output = element('output', ToolDescriptor.describe(CLASS, 'report', 'Writes it', target, false, []))

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add(origin, [output], folders, expected)
        Map<String, Object> catalog = builder.build()

        then:
        ((List<Map>) catalog.tools)*.name == (said == null ? ['report'] : [])
        catalog.diagnostics == (said == null ? [] : [said])
        catalog.complete == (said == null)

        where:
        origin                                 | folders           | expected                            | target                              || said
        ToolCatalogBuilder.ORIGIN_APPLICATION  | 'src/standalone'  | ToolDescriptor.TARGET_STANDALONE    | ToolDescriptor.TARGET_STANDALONE    || null
        ToolCatalogBuilder.ORIGIN_APPLICATION  | 'src/cli'         | ToolDescriptor.TARGET_APPLICATION   | ToolDescriptor.TARGET_APPLICATION   || null
        ToolCatalogBuilder.ORIGIN_APPLICATION  | 'src/cli'         | ToolDescriptor.TARGET_APPLICATION   | ToolDescriptor.TARGET_STANDALONE    || STANDALONE_ELSEWHERE
        ToolCatalogBuilder.ORIGIN_APPLICATION  | 'src/standalone'  | ToolDescriptor.TARGET_STANDALONE    | ToolDescriptor.TARGET_APPLICATION   || APPLICATION_IN_STANDALONE
        'org.example:tools:1.0'                | 'src/standalone'  | ToolDescriptor.TARGET_STANDALONE    | ToolDescriptor.TARGET_STANDALONE    || null
        'org.example:tools:1.0'                | 'src/cli'         | ToolDescriptor.TARGET_APPLICATION   | ToolDescriptor.TARGET_STANDALONE    || STANDALONE_ELSEWHERE
        'org.example:tools:1.0'                | 'src/standalone'  | ToolDescriptor.TARGET_STANDALONE    | ToolDescriptor.TARGET_APPLICATION   || APPLICATION_IN_STANDALONE
    }

    private static final String STANDALONE_ELSEWHERE = 'demo.ReportCommand is a StandaloneTool, and it is compiled from src/cli, not from src/standalone: ' +
            'a standalone tool is compiled without the classes of the project. Move it to src/standalone/groovy, or implement ApplicationTool to keep it here. ' +
            'It is not listed.'

    private static final String APPLICATION_IN_STANDALONE = 'demo.ReportCommand is an ApplicationTool, and it is compiled from src/standalone, ' +
            'which has neither the application nor its classes. Move it to src/cli/groovy, or implement StandaloneTool. It is not listed.'

    def "a jar with a tool of either target is held to no source set"() {
        given:
        File jar = element('jar', ToolDescriptor.describe(CLASS, 'report', null, ToolDescriptor.TARGET_STANDALONE, false, []))

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:tools-cli:1.0', jar)

        then:
        ((List<Map>) builder.build().tools).collect { [it.name, it.target] } == [['report', 'standalone']]
    }

    def "the commands of a plugin of Grails 7 are not listed, and the plugin is named once, also beside the bridge that ran them"() {
        given:
        File plugin = new File(dir, 'old-plugin')
        new File(plugin, 'META-INF').mkdirs()
        new File(plugin, 'META-INF/grails.factories').text = 'grails.dev.commands.ApplicationCommand=old.FirstCommand,old.SecondCommand\n'
        File bridge = new File(dir, 'bridge')
        new File(bridge, 'META-INF').mkdirs()
        new File(bridge, 'META-INF/grails-cli.factories').text =
                'org.apache.grails.core.cli.ApplicationCommandProvider=org.apache.grails.core.cli.compat.LegacyApplicationCommandProvider\n'
        new File(bridge, 'org/apache/grails/core/cli/compat').mkdirs()
        new File(bridge, 'org/apache/grails/core/cli/compat/LegacyApplicationCommandProvider.class').text = 'not a class'

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.apache.grails:grails-core-cli-legacy:8.0.0', bridge)
        builder.add('org.example:old-plugin:7.0.0', plugin)
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.complete == false
        catalog.diagnostics == ['org.example:old-plugin:7.0.0 has commands of Grails 7, which Grails 10 does not run: use a version of the plugin for Grails 10.']
    }

    def "the catalog copies what a tool declares from its descriptor, a descriptor written by hand as well, each member only where it says something"() {
        given: 'a descriptor written by hand, as a Java tool has one, with its members in another order'
        File plugin = element('plugin', '{"format":1,"class":"demo.ReportCommand","name":"report","description":"Reports","target":"standalone",' +
                '"incomplete":["hints"],"readsInput":true,"hints":{"openWorldHint":false,"readOnlyHint":true,"destructiveHint":false,"idempotentHint":true},' +
                '"parameters":[{"label":"OUTPUT","arity":"1"}],"options":[{"names":["--since"],"arity":"1","label":"DATE","required":false}]}')
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:report-tools-cli:1.0.0', plugin)

        expect:
        builder.toJson() == '{"format":1,"complete":true,"diagnostics":[],"tools":[{"name":"report","aliases":[],"description":"Reports",' +
                '"origin":"org.example:report-tools-cli:1.0.0","target":"standalone","startsApplication":false,"registration":"descriptor",' +
                '"options":[{"names":["--since"],"arity":"1","type":"string","label":"DATE"}],"parameters":[{"label":"OUTPUT","arity":"1","type":"string"}],' +
                '"hints":{"readOnlyHint":true,"destructiveHint":false,"idempotentHint":true,"openWorldHint":false},"readsInput":true,"incomplete":["hints"]}]}\n'
    }

    def "a tool whose descriptor has declarations that break a rule is not listed, and the rule is said"() {
        given:
        File plugin = element('plugin', '{"format":1,"class":"demo.ReportCommand","name":"report","options":[{"names":["--a"],"arity":"0"},{"names":["--a"],"arity":"1"}]}')
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:report-tools-cli:1.0.0', plugin)

        when:
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.diagnostics == ['The command class demo.ReportCommand of org.example:report-tools-cli:1.0.0 is not listed: its descriptor has declarations that say ' +
                                        'that the tool gives two options the name --a.']
    }

    def "a catalog whose tools declare more values than a reader takes lists as many tools as fit, the first by name, and says so"() {
        given: 'tools that each declare the most options, each with the most choices of a letter or two'
        List<String> choices = (('A'..'Z') + ('a'..'z') + ['_', '$'] + (0..9).collect { "B${it}".toString() }) as List<String>
        File element = new File(dir, 'tools')
        new File(element, 'META-INF').mkdirs()
        List<String> classes = (0..<80).collect { int number -> "demo.C${number}Tool".toString() }
        new File(element, 'META-INF/grails-cli.factories').text = "org.apache.grails.core.cli.GrailsTool=${classes.join(',')}\n"
        classes.each { String className ->
            List<Map> options = (0..<ToolDescriptor.MAX_OPTIONS).collect { int index -> [names: ["--o${index}".toString()], arity: '1', choices: choices] as Map }
            File file = new File(element, ToolDescriptor.location(className))
            file.parentFile.mkdirs()
            file.text = ToolDescriptor.describe(className, "t-${className.replaceAll(/\D/, '')}".toString(), 'A tool', 'application', true, [],
                    new ToolDescriptor.Declarations(options, null, null, false, null))
        }
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:tools:1.0', element)

        when:
        String json = builder.toJson()
        Map<String, Object> catalog = (Map<String, Object>) StrictJson.parse(json.trim(), 8)
        int listed = ((List) catalog.tools).size()

        then: 'within the values and the bytes a reader takes'
        values(catalog) <= ToolCatalogBuilder.MAX_VALUES
        json.length() <= ToolCatalogBuilder.MAX_BYTES
        listed > 0 && listed < 80

        and: 'the first by name, and what is left out is said'
        ((List<Map>) catalog.tools)*.name == classes.collect { "t-${it.replaceAll(/\D/, '')}".toString() }.sort().take(listed)
        catalog.diagnostics == ["There are 80 commands, more than a catalog lists in ${ToolCatalogBuilder.MAX_VALUES} values: the last ${80 - listed} by name are not listed.".toString()]
    }

    @Unroll
    def "a class registered without a descriptor #how is listed as #name"() {
        given:
        File element = new File(dir, 'companion')
        new File(element, 'META-INF').mkdirs()
        new File(element, 'META-INF/grails-cli.factories').text = registrations
        if (described != null) {
            File file = new File(element, ToolDescriptor.location('demo.ExportTool'))
            file.parentFile.mkdirs()
            file.text = ToolDescriptor.describe('demo.ExportTool', described, null)
        }

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:export-cli:1.0', element)
        Map<String, Object> catalog = builder.build()

        then:
        ((List<Map>) catalog.tools).collect { [it.name, it.registration] } == [[name, registration]]
        catalog.diagnostics == []

        where:
        how                                                                         | registrations                                                                                                      | described     || name          | registration
        'under the key of Grails 8 and 9 alone, a command of a companion of those versions, keeps its ending Tool' | "${ToolDescriptor.FACTORIES_KEY_COMMAND}=demo.ExportTool\n"   | null          || 'export-tool' | 'factories'
        'under the key of the tool contract is named as a tool'                     | "${ToolDescriptor.FACTORIES_KEY_TOOL}=demo.ExportTool\n"                                                           | null          || 'export'      | 'factories'
        'under both keys is named as a tool'                                        | "${ToolDescriptor.FACTORIES_KEY_TOOL}=demo.ExportTool\n${ToolDescriptor.FACTORIES_KEY_COMMAND}=demo.ExportTool\n" | null          || 'export'      | 'factories'
        'under either key, with a descriptor, has the name of its descriptor'       | "${ToolDescriptor.FACTORIES_KEY_TOOL}=demo.ExportTool\n"                                                           | 'export-tool' || 'export-tool' | 'descriptor'
    }

    def "a class one element registers under the key of the tool contract is named as a tool, also where another registers it under the key of Grails 8 and 9"() {
        given:
        File first = new File(dir, 'first')
        new File(first, 'META-INF').mkdirs()
        new File(first, 'META-INF/grails-cli.factories').text = "${ToolDescriptor.FACTORIES_KEY_COMMAND}=demo.ExportTool\n"
        File second = new File(dir, 'second')
        new File(second, 'META-INF').mkdirs()
        new File(second, 'META-INF/grails-cli.factories').text = "${ToolDescriptor.FACTORIES_KEY_TOOL}=demo.ExportTool\n"

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:first:1.0', first)
        builder.add('org.example:second:1.0', second)

        then:
        ((List<Map>) builder.build().tools)*.name == ['export']
    }

    def "a command of Grails 7 is named by the first plugin that registers it, and not at all where it is registered for this version as well"() {
        given:
        File first = files('first', ['META-INF/grails.factories': 'grails.dev.commands.ApplicationCommand=old.FirstCommand\n'])
        File second = files('second', ['META-INF/grails.factories': 'grails.dev.commands.ApplicationCommand=old.FirstCommand\n'])
        File both = files('both', ['META-INF/grails.factories'    : 'grails.dev.commands.ApplicationCommand=old.FirstCommand\n',
                                   'META-INF/grails-cli.factories': "${ToolDescriptor.FACTORIES_KEY_TOOL}=old.FirstCommand\n".toString()])

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:first:7.0', first)
        builder.add('org.example:second:7.0', second)
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.diagnostics == ['org.example:first:7.0 has commands of Grails 7, which Grails 10 does not run: use a version of the plugin for Grails 10.']

        when:
        builder = new ToolCatalogBuilder()
        builder.add('org.example:both:8.0', both)
        catalog = builder.build()

        then:
        ((List<Map>) catalog.tools).collect { [it.name, it.registration] } == [['first', 'factories']]
        catalog.diagnostics == []
        catalog.complete == true
    }

    @Unroll
    def "no more than 2048 classes are looked at for commands, and that is said: one more registered #title"() {
        given: 'elements that register as many classes as are looked at, each as many as an element can'
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        (0..<8).each { int part ->
            List<String> classes = (0..<ToolCatalogBuilder.MAX_COMMANDS_PER_ORIGIN).collect { int number -> "demo.Part${part}Number${number}Tool".toString() }
            builder.add("org.example:part${part}:1.0".toString(),
                    files("part${part}", ['META-INF/grails-cli.factories': "${ToolDescriptor.FACTORIES_KEY_TOOL}=${classes.join(',')}\n".toString()]))
        }

        when:
        builder.add('org.example:more:1.0', files('more', [(location): registration]))
        Map<String, Object> catalog = builder.build()

        then: 'the one more is neither listed nor named'
        catalog.diagnostics == ['More than 2048 classes are registered as commands; the rest are not looked at.',
                                'There are 2048 commands, more than a catalog lists (512): the last 1536 by name are not listed.']
        ((List<Map>) catalog.tools).size() == ToolCatalogBuilder.MAX_COMMANDS
        ((List<Map>) catalog.tools).every { it.name ==~ /part[0-7]-number[0-9]+/ }
        catalog.complete == false

        where:
        title                     | location                          || registration
        'as a tool'               | 'META-INF/grails-cli.factories'   || "${ToolDescriptor.FACTORIES_KEY_TOOL}=demo.MoreTool\n".toString()
        'as a command of Grails 7' | 'META-INF/grails.factories'      || 'grails.dev.commands.ApplicationCommand=old.MoreCommand\n'
    }

    def "a catalog says no more than 64 things, and how many more there are"() {
        given: 'seventy classes whose descriptors are not JSON'
        List<String> classes = (0..<70).collect { int number -> "demo.Broken${number}Command".toString() }
        Map<String, String> content = ['META-INF/grails-cli.factories': "${ToolDescriptor.FACTORIES_KEY_TOOL}=${classes.join(',')}\n".toString()]
        classes.each { String className -> content.put(ToolDescriptor.location(className), 'not JSON') }

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:broken:1.0', files('broken', content))
        Map<String, Object> catalog = builder.build()
        List<String> said = classes.collect { String className ->
            "The command class ${className} of org.example:broken:1.0 is not listed: its descriptor is not JSON in UTF-8 as the descriptor format has it " +
                    '(strict JSON, nested at most 4 deep).'
        }.sort()

        then:
        catalog.tools == []
        catalog.diagnostics == said.take(ToolCatalogBuilder.MAX_DIAGNOSTICS) + ['And 6 more.']
        catalog.complete == false
    }

    @Unroll
    def "a registration that #title is said, and nothing it registers is listed"() {
        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:broken:1.0', files('broken', [(location): content]))
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.diagnostics == ["The commands of org.example:broken:1.0 are not listed: its ${location} ${why}.".toString()]
        catalog.complete == false

        where:
        title                                            | location                        | content                                                                   || why
        'cannot be read as properties'                   | 'META-INF/grails-cli.factories' | "${ToolDescriptor.FACTORIES_KEY_TOOL}=demo.\\u00zzTool\n".toString()     || 'cannot be read as properties'
        'of Grails 7 cannot be read as properties'       | 'META-INF/grails.factories'     | 'grails.dev.commands.ApplicationCommand=old.\\u00zzCommand\n'             || 'cannot be read as properties'
        'has more bytes than are read'                   | 'META-INF/grails-cli.factories' | '#' * (ToolCatalogBuilder.MAX_FACTORIES_BYTES + 1)                        || 'has more than 262144 bytes or cannot be read'
    }

    @Unroll
    def "where a command comes from is shown as one line a terminal takes: #title"() {
        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add(origin, element('jar', ToolDescriptor.describe(CLASS, 'report', null)))

        then:
        ((List<Map>) builder.build().tools)*.origin == [shown]

        where:
        title                                              | origin                                       || shown
        'coordinates'                                      | 'org.example:tools:1.0'                      || 'org.example:tools:1.0'
        'more than 120 characters'                         | 'org.example:' + 'x' * 200                   || 'org.example:' + 'x' * 108
        'with what a terminal or a template takes for its own' | 'org.example:a b@c$d\u00e9\u007f\u001b:1.0' || 'org.example:a?b?c?d???:1.0'
    }

    @Unroll
    def "the commands, the descriptors and the options of an archive are read from it, whatever its file is named: #name, #declaring"() {
        given:
        Map<String, String> entries = ['META-INF/'                     : null,
                                       'META-INF/grails-cli.factories' : "${ToolDescriptor.FACTORIES_KEY_TOOL}=${CLASS}\n".toString(),
                                       (ToolDescriptor.location(CLASS)): ToolDescriptor.describe(CLASS, 'report', 'Writes it')]
        if (options) {
            entries.put('META-INF/grails-command-options.json', StrictJson.write([format: 1, options: [OPTION]]))
        }
        File archive = archive(name, entries)

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:report:1.0', archive)
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == [[name: 'report', aliases: [], description: 'Writes it', origin: 'org.example:report:1.0', target: 'application', startsApplication: true,
                           registration: 'descriptor']]
        catalog.commandOptions == (options ? [OPTION + [type: 'boolean', value: 'true', origin: 'org.example:report:1.0']] : null)
        catalog.diagnostics == []

        where:
        name                 | options
        'report-1.0.jar'     | true
        'report-1.0.jar'     | false
        'report-1.0.zip'     | true
        'report-1.0.classes' | true

        declaring = options ? 'with options for a command' : 'without options for a command'
    }

    def "an entry of an archive that is a directory is no file: neither a descriptor nor the options"() {
        given:
        File archive = archive('report-1.0.jar', ['META-INF/grails-cli.factories'                 : "${ToolDescriptor.FACTORIES_KEY_TOOL}=${CLASS}\n".toString(),
                                                  (ToolDescriptor.location(CLASS) + '/')          : null,
                                                  'META-INF/grails-command-options.json/'         : null])

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:report:1.0', archive)
        Map<String, Object> catalog = builder.build()

        then: 'the class is listed by the name its class name gives, and no option is declared'
        ((List<Map>) catalog.tools).collect { [it.name, it.registration] } == [['report', 'factories']]
        !catalog.containsKey('commandOptions')
        catalog.diagnostics == []
    }

    @Unroll
    def "a file of the class path that is not an archive has no commands, and one named as an archive is said: #name"() {
        given:
        File file = new File(dir, name)
        file.text = 'not an archive'

        when:
        ToolCatalogBuilder builder = new ToolCatalogBuilder()
        builder.add('org.example:broken:1.0', file)
        Map<String, Object> catalog = builder.build()

        then:
        catalog.tools == []
        catalog.diagnostics == (said ? ['The archive of org.example:broken:1.0 cannot be read, so its commands are not listed.'] : [])

        where:
        name         || said
        'broken.jar' || true
        'BROKEN.ZIP' || true
        'notes.txt'  || false
    }

    private static final Map OPTION = [command: 'run-app', name: 'trace', description: 'Log every request.', property: 'logging.level.web']

    // a directory with files, each with its text
    private File files(String name, Map<String, String> content) {
        File element = new File(dir, name)
        content.each { String path, String text ->
            File file = new File(element, path)
            file.parentFile.mkdirs()
            file.text = text
        }
        element
    }

    // an archive with entries, each with its text; one whose name ends with a slash is a directory
    private File archive(String name, Map<String, String> entries) {
        File archive = new File(dir, name)
        archive.withOutputStream { OutputStream output ->
            ZipOutputStream zip = new ZipOutputStream(output)
            entries.each { String path, String text ->
                zip.putNextEntry(new ZipEntry(path))
                if (text != null) {
                    zip.write(text.getBytes('UTF-8'))
                }
                zip.closeEntry()
            }
            zip.finish()
        }
        archive
    }

    // the values of a document as the reader of a catalog counts them: every value, and not the names of the members of objects
    private static int values(Object value) {
        int count = 1
        if (value instanceof Map) {
            ((Map) value).values().each { count += values(it) }
        } else if (value instanceof List) {
            ((List) value).each { count += values(it) }
        }
        count
    }

    // a directory that registers the class, with the descriptor when there is one
    private File element(String name, String descriptor) {
        File element = new File(dir, name)
        new File(element, 'META-INF').mkdirs()
        new File(element, 'META-INF/grails-cli.factories').text = "org.apache.grails.core.cli.ApplicationCommand=${CLASS}\n"
        if (descriptor != null) {
            File file = new File(element, ToolDescriptor.location(CLASS))
            file.parentFile.mkdirs()
            file.text = descriptor
        }
        return element
    }
}

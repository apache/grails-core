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
package org.apache.grails.core.cli

import java.nio.file.Files

import javax.tools.ToolProvider

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

import org.codehaus.groovy.control.Phases
import org.codehaus.groovy.control.messages.WarningMessage
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.util.Environment
import org.apache.grails.core.cli.compiler.ToolCompilation
import org.grails.build.parsing.DefaultCommandLine

/**
 * A tool that declares its options and parameters is given its arguments on its fields before it runs,
 * and arguments that are not what it declares are refused with one line and the exit code 2; a tool that
 * declares none is given them as it always was. The cases are those of {@code tool-arguments-cases.json},
 * which the command line checks the same rules with against the catalog: each is run here through the
 * runner of standalone tools, in a JVM of its own, with the tools compiled as a project compiles them.
 *
 * <p>What the cases do not have, as the arguments only the runners see and the declarations of a tool the
 * compiler did not see, which only the runners hold to the rules, is read here as the runners read it, in
 * the JVM of the specification.</p>
 */
class ToolArgumentsSpec extends Specification {

    private static final String TOOLS = '''
import groovy.transform.AnnotationCollector
import org.apache.grails.core.cli.ExecutionContext
import org.apache.grails.core.cli.StandaloneTool
import org.apache.grails.core.cli.ToolArgumentsReport
import org.apache.grails.core.cli.ToolHints
import org.apache.grails.core.cli.ToolOption
import org.apache.grails.core.cli.ToolParameter

enum ReportFormat { TEXT, JSON }

@ToolHints(readOnlyHint = true)
class AuditReportTool implements StandaloneTool {
    String description = 'Writes the audit report'
    @ToolOption(names = ['--since', '-s'], label = 'DATE', description = 'The first day of the report') String since
    @ToolOption(names = ['--format'], description = 'The format of the report') ReportFormat format = ReportFormat.TEXT
    @ToolOption(names = ['--include-deleted'], description = 'Lists deleted records as well') boolean includeDeleted
    @ToolOption(names = ['--limit', '-l'], description = 'How many records at most') Integer limit
    @ToolOption(names = ['--tag'], description = 'A tag the records have') List<String> tags
    @ToolParameter(index = 0, label = 'OUTPUT', description = 'The file to write') String output
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolHints(destructiveHint = false)
class CopyFilesTool implements StandaloneTool {
    String description = 'Copies files'
    @ToolOption(names = ['--mode'], required = true, description = 'How to copy') String mode
    @ToolOption(names = ['--force', '-f'], description = 'Replaces the files that are there') boolean force
    @ToolParameter(index = 0, label = 'SOURCE', description = 'What to copy') String source
    @ToolParameter(index = 1, label = 'TARGETS', description = 'Where to copy it') List<String> targets
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolHints(readOnlyHint = true)
class GreetPeopleTool implements StandaloneTool {
    String description = 'Greets people'
    @ToolOption(names = ['--loud'], description = 'Greets loudly') Boolean loud
    @ToolOption(names = ['--times'], defaultValue = '1', description = 'How often') long times
    @ToolParameter(index = 0, label = 'GREETING', required = false, description = 'The greeting') String greeting
    @ToolParameter(index = 1, label = 'NAMES', required = false, description = 'Who is greeted') List<String> names
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolOption(names = ['--contexts'], arity = '1', description = 'The contexts of the change sets to run')
@ToolOption(names = ['--dataSource'], arity = '1', label = 'DATASOURCE', description = 'The data source to update')
@AnnotationCollector
@interface MigrationOptions {
}

@MigrationOptions
@ToolOption(names = ['--force'], arity = '0', description = 'Runs without asking')
@ToolParameter(index = 0, label = 'CHANGELOG', arity = '1', required = false, description = 'The change log')
@ToolHints
class UpdateDatabaseTool implements StandaloneTool {
    String description = 'Updates the database'
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolHints
class CleanCacheTool implements StandaloneTool {
    String description = 'Cleans the cache'
    @ToolOption(names = ['--level'], description = 'How much to clean') int level
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolOption(names = ['--skip'], arity = '1', type = 'integer', label = 'NUMBER', defaultValue = '0', description = 'How many of the last change sets to leave out')
@ToolOption(names = ['--verbose'], arity = '1', choices = ['true', 'false'], caseInsensitive = true, defaultValue = 'true',
        description = 'Lists the change sets when true')
@ToolParameter(index = 0, label = 'NUMBER', arity = '1', type = 'integer', description = 'How many change sets')
@ToolParameter(index = 1, label = 'MORE', arity = '1..*', type = 'integer', required = false, description = 'More numbers')
@ToolHints(readOnlyHint = true)
class CountChangesTool implements StandaloneTool {
    String description = 'Counts change sets'
    @ToolOption(names = ['--views'], choices = ['gsp', 'json'], description = 'The kind of views') String views
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolHints
class FreeFormTool implements StandaloneTool {
    String description = 'Takes anything'
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}
'''

    // tools beside those of the cases, for what only the runners see
    private static final String MORE_TOOLS = '''
import org.apache.grails.core.cli.ExecutionContext
import org.apache.grails.core.cli.StandaloneTool
import org.apache.grails.core.cli.ToolArgumentsReport
import org.apache.grails.core.cli.ToolHints
import org.apache.grails.core.cli.ToolOption
import org.apache.grails.core.cli.ToolParameter

enum ImageFormat { PNG, JPEG }

@ToolHints
class MoveFilesTool implements StandaloneTool {
    String description = 'Moves a file'
    @ToolOption(names = ['--size'], description = 'How large the file is at most') Long size
    @ToolParameter(index = 0, label = 'SOURCE', description = 'What to move') String source
    @ToolParameter(index = 1, label = 'TARGET', description = 'Where to move it') String target
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolHints
class ResizeImageTool implements StandaloneTool {
    String description = 'Resizes an image'
    @ToolOption(names = ['--fit'], choices = ['contain', 'cover'], caseInsensitive = true, description = 'How it fits the width') String fit
    @ToolParameter(index = 0, label = 'WIDTH', description = 'The width it gets') int width
    @ToolParameter(index = 1, label = 'FORMAT', required = false, description = 'The format it is written in') ImageFormat format
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

@ToolOption(names = ['--message', '-m'], arity = '1', description = 'The message of the tag')
@ToolParameter(index = 0, label = 'TAG', arity = '0..1', required = false, description = 'The tag')
@ToolHints
class TagReleaseTool implements StandaloneTool {
    String description = 'Tags a release'
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}

abstract class DatedReport {
    @ToolOption(names = ['--since'], description = 'The first day of the report') String since
}

@ToolHints
class SalesReportTool extends DatedReport implements StandaloneTool {
    String description = 'Writes the sales report'
    @ToolParameter(index = 0, label = 'OUTPUT', description = 'The file to write') String output
    boolean handle(ExecutionContext executionContext) { ToolArgumentsReport.report(this, executionContext) }
}
'''

    // what a tool the compiler did not see is compiled with, as a tool of a jar built without the rules is
    private static final String UNSEEN_IMPORTS = '''
import org.apache.grails.core.cli.ExecutionContext
import org.apache.grails.core.cli.StandaloneTool
import org.apache.grails.core.cli.ToolOption
import org.apache.grails.core.cli.ToolParameter
'''

    private static final String CLASS_OPTION_ARITY = "gives no arity, which an option on the class has to: '0' for a switch, '1' for an option that takes a value"

    private static final String LABEL_RULE = 'has no label that is an upper-case letter followed by at most 31 upper-case letters, digits and hyphens, as OUTPUT'

    private static final String OPTION_TYPES = 'which no option takes: String, boolean, Boolean, int, Integer, long, Long, an enum or List<String>'

    @Shared
    Map<String, Object> cases = (Map<String, Object>) new JsonSlurper().parse(ToolArgumentsSpec.getResource('/tool-arguments-cases.json'), 'UTF-8')

    @Shared
    File dir = Files.createTempDirectory('tool-arguments').toFile()

    @Shared
    ToolCompilation compiled

    @Shared
    ToolCompilation compiledMore

    // the tools of both compilations, as the runners load them
    @Shared
    URLClassLoader tools

    List<Closeable> loaders = []

    def setupSpec() {
        compiled = ToolCompilation.compile(dir, 'src/standalone/groovy/example/ArgumentsTools.groovy', TOOLS, [],
                WarningMessage.LIKELY_ERRORS, Phases.ALL)
        compiledMore = ToolCompilation.compile(dir, 'src/standalone/groovy/example/MoreArgumentsTools.groovy', MORE_TOOLS, [],
                WarningMessage.LIKELY_ERRORS, Phases.ALL)
        tools = new URLClassLoader([compiled.classes.toURI().toURL(), compiledMore.classes.toURI().toURL()] as URL[], ToolArgumentsSpec.classLoader)
    }

    def cleanup() {
        loaders*.close()
    }

    def cleanupSpec() {
        tools?.close()
        dir.deleteDir()
    }

    def "the tools of the cases, and those beside them, compile without an error or a warning"() {
        expect:
        compiled.errors.isEmpty()
        compiled.warnings.isEmpty()
        compiledMore.errors.isEmpty()
        compiledMore.warnings.isEmpty()
    }

    @Unroll
    def "the declarations of the tool #name are those of the cases, as its descriptor and the catalog have them"() {
        when:
        Map descriptor = compiled.descriptor("example.${className}")
        Map declared = (Map) cases.tools[name]

        then:
        descriptor.name == name
        (descriptor.options ?: []) == (declared.options ?: [])
        (descriptor.parameters ?: []) == (declared.parameters ?: [])

        where:
        name              | className
        'audit-report'    | 'AuditReportTool'
        'copy-files'      | 'CopyFilesTool'
        'greet-people'    | 'GreetPeopleTool'
        'update-database' | 'UpdateDatabaseTool'
        'clean-cache'     | 'CleanCacheTool'
        'count-changes'   | 'CountChangesTool'
        'free-form'       | 'FreeFormTool'
    }

    def "every tool of the cases has a case, and every case a tool"() {
        expect:
        cases.cases*.tool.toSet() == ((Map) cases.tools).keySet()
        cases.cases.every { Map each -> each.containsKey('refused') != each.containsKey('bound') }
    }

    @Unroll
    def "#title (#tool #arguments)"() {
        given: 'the arguments in a file, as the command line gives them'
        File run = new File(dir, '.grails/run')
        run.mkdirs()
        File file = new File(run, 'command-args-0.json')
        file.setText(JsonOutput.toJson([tool] + arguments), 'UTF-8')

        when:
        Map<String, Object> result = ToolArgumentsReport.run(dir, compiled.classes, ["--grails-args-file=${file.path}".toString()])

        then:
        result.ended
        if (refused != null) {
            assert result.exit == ToolArguments.REFUSED
            assert result.out == ''
            assert result.err.readLines() == ["| Error ${tool}: ${refused}. grails help ${tool} shows its options".toString()]
        } else {
            assert result.exit == 0
            assert result.err == ''
            Map reported = (Map) new JsonSlurper().parseText(((String) result.out).readLines().find { it.startsWith('BOUND=') }.substring(6))
            assert reported.bound == bound
            assert reported.remaining == remaining
            assert options == null || reported.options == options
        }

        where:
        each << cases.cases
        title = each.title
        tool = each.tool
        arguments = each.arguments
        refused = each.refused
        bound = each.bound
        remaining = each.remaining
        options = each.options
    }

    def "a value beyond the range of an int field is refused by the runner, which knows the type of the field"() {
        when:
        Map<String, Object> result = ToolArgumentsReport.run(dir, compiled.classes, ['audit-report', '-l', '3000000000', 'out.txt'])

        then:
        result.exit == ToolArguments.REFUSED
        result.err.readLines() == ['| Error audit-report: -l takes a whole number from -2147483648 to 2147483647. grails help audit-report shows its options']
    }

    def "a tool given its arguments themselves, and not in a file, is held to them as well"() {
        when:
        Map<String, Object> accepted = ToolArgumentsReport.run(dir, compiled.classes, ['copy-files', '--force', 'a', 'b', '--mode=x'])
        Map<String, Object> refused = ToolArgumentsReport.run(dir, compiled.classes, ['copy-files', 'a', 'b'])

        then:
        accepted.exit == 0
        accepted.out.contains('"remaining":["a","b"]')
        refused.exit == ToolArguments.REFUSED
        refused.err.readLines() == ['| Error copy-files: --mode is required. grails help copy-files shows its options']
    }

    @Unroll
    def "#title (#tool #arguments), as the runners read it"() {
        expect:
        read(tool, arguments) == expected

        where:
        title                                                            | tool           | arguments                                 || expected
        'after --, a second -- is a parameter'                           | 'audit-report' | ['--', '--']                              || [bound: ['--format': 'TEXT', '--include-deleted': false, OUTPUT: '--'], remaining: ['--'], options: [:]]
        'after --, a system property is a parameter'                     | 'audit-report' | ['--', '-Dgrails.env=production']         || [bound: ['--format': 'TEXT', '--include-deleted': false, OUTPUT: '-Dgrails.env=production'],
                                                                                                                                            remaining: ['-Dgrails.env=production'], options: [:]]
        '-D with a value and without a name is an option'                | 'audit-report' | ['-D=production', 'out.txt']             || [refused: '-D is not one of its options']
        '-D with a name and without a value is an option'                | 'audit-report' | ['-Dgrails.env', 'out.txt']              || [refused: '-Dgrails.env is not one of its options']
        '-D alone is an option'                                          | 'audit-report' | ['-D', 'out.txt']                        || [refused: '-D is not one of its options']
        'a whole number below the range of an int field'                 | 'clean-cache'  | ['--level', '-2147483649']               || [refused: '--level takes a whole number from -2147483648 to 2147483647']
        'the least whole number of an int field'                         | 'clean-cache'  | ['--level=-2147483648']                  || [bound: ['--level': Integer.MIN_VALUE], remaining: [], options: [level: '-2147483648']]
        'a whole number beyond the range of an int for a Long field'     | 'move-files'   | ['--size', '9000000000', 'a', 'b']       || [bound: ['--size': 9000000000L, SOURCE: 'a', TARGET: 'b'], remaining: ['a', 'b'], options: [size: '9000000000']]
        'one argument more than two parameters take'                     | 'move-files'   | ['a', 'b', 'c']                          || [refused: 'it takes at most 2 parameters, and was given 3']
        'a whole number and a constant for parameters of fields'         | 'resize-image' | ['640', 'PNG']                           || [bound: [WIDTH: 640, FORMAT: 'PNG'], remaining: ['640', 'PNG'], options: [:]]
        'a parameter of an int field that is not a whole number'         | 'resize-image' | ['wide']                                 || [refused: 'WIDTH takes a whole number']
        'a parameter of an enum field that is not one of its constants'  | 'resize-image' | ['640', 'png']                           || [refused: 'FORMAT takes one of PNG, JPEG']
        'a choice of a field, case-insensitive, given as it was given'   | 'resize-image' | ['--fit', 'COVER', '640']                || [bound: ['--fit': 'COVER', WIDTH: 640], remaining: ['640'], options: [fit: 'COVER']]
        'an option on the class, and its parameter left out'             | 'tag-release'  | ['-m', 'first']                          || [bound: [:], remaining: [], options: [message: 'first', m: 'first']]
        'a parameter on the class that can be left out, given'           | 'tag-release'  | ['v1']                                   || [bound: [:], remaining: ['v1'], options: [:]]
        'an option declared on a class the tool extends'                 | 'sales-report' | ['--since', 'monday', 'out.txt']         || [bound: ['--since': 'monday', OUTPUT: 'out.txt'], remaining: ['out.txt'], options: [since: 'monday']]
    }

    @Unroll
    def "-Dgrails.env=production given to a tool is in its command line, and the environment of the JVM stays what it was: #before"() {
        given:
        String original = System.getProperty(Environment.KEY)
        environment(before)

        when:
        ToolArguments.Bound bound = ToolArguments.of(tool('audit-report')).bind(['audit-report', '-Dgrails.env=production', 'out.txt'] as String[])

        then:
        bound.commandLine.systemProperties.getProperty(Environment.KEY) == 'production'
        bound.commandLine.remainingArgs == ['out.txt']
        System.getProperty(Environment.KEY) == before

        cleanup:
        environment(original)

        where:
        before << [null, 'test']
    }

    @Unroll
    def "a tool the compiler did not see is not run when its declarations break a rule, which it is told: #rule"() {
        when:
        ToolArguments declared = ToolArguments.of(unseen(annotations, fields))

        then:
        declared.broken == broken

        where:
        rule                                                                     | annotations                                                                                       | fields                                                                                                     || broken
        'declarations that keep every rule'                                      | "@ToolOption(names = ['--verbose'], arity = '0')"                                                 | "@ToolOption(names = ['--since']) String since"                                                            || null
        'an option on the class without an arity'                                | "@ToolOption(names = ['--verbose'])"                                                              | ''                                                                                                         || '@ToolOption --verbose on the class ReportTool ' + CLASS_OPTION_ARITY
        'an option on the class without an arity and a long name'                | "@ToolOption(names = ['-v'])"                                                                     | ''                                                                                                         || 'The 1st @ToolOption on the class ReportTool ' + CLASS_OPTION_ARITY
        'an option on the class whose arity is neither of an option'             | "@ToolOption(names = ['--verbose'], arity = '2')"                                                 | ''                                                                                                         || '@ToolOption --verbose on the class ReportTool has an arity that is neither 0, for a switch, nor 1, for an option that takes a value'
        'an option on the class without a long name'                             | "@ToolOption(names = ['-v'], arity = '1')"                                                        | ''                                                                                                         || 'The 1st @ToolOption on the class ReportTool has no long name, as --since'
        'a switch on the class with the type of a value'                         | "@ToolOption(names = ['--verbose'], arity = '0', type = 'string')"                                | ''                                                                                                         || '@ToolOption --verbose on the class ReportTool has a type its arity does not take: a switch is boolean, and an option that takes a value is string or integer'
        'a switch on the class with a label'                                     | "@ToolOption(names = ['--force'], arity = '0', label = 'FORCE')"                                  | ''                                                                                                         || '@ToolOption --force on the class ReportTool is a switch and has a label: a switch takes no value'
        'an option on the class whose default is not one of its choices'         | "@ToolOption(names = ['--views'], arity = '1', choices = ['gsp', 'json'], defaultValue = 'xml')"  | ''                                                                                                         || '@ToolOption --views on the class ReportTool has a default that is not one of its choices'
        'an option on the class, case-insensitive, with choices apart by case'   | "@ToolOption(names = ['--views'], arity = '1', choices = ['gsp', 'GSP'], caseInsensitive = true)" | ''                                                                                                         || '@ToolOption --views on the class ReportTool is case-insensitive and has choices that differ only in case, which it cannot tell apart'
        'an option on the class whose default is not a whole number'             | "@ToolOption(names = ['--top'], arity = '1', type = 'integer', defaultValue = 'ten')"             | ''                                                                                                         || '@ToolOption --top on the class ReportTool has a default that is not a whole number'
        'a parameter on the class without an arity'                              | "@ToolParameter(index = 0, label = 'OUTPUT')"                                                     | ''                                                                                                         || "The 1st @ToolParameter on the class ReportTool gives no arity, which a parameter on the class has to: '1' for one value, '1..*' for the rest"
        'a parameter on the class that can be left out and is required'          | "@ToolParameter(index = 0, label = 'REST', arity = '0..*')"                                       | ''                                                                                                         || 'The 1st @ToolParameter on the class ReportTool has the arity 0..*, which can be left out, and is required: set required = false'
        'a parameter on the class whose arity is none of a parameter'            | "@ToolParameter(index = 0, label = 'PAIR', arity = '2', required = false)"                        | ''                                                                                                         || 'The 1st @ToolParameter on the class ReportTool has an arity that is none of 1, 0..1, 1..*, 0..*'
        'the second parameter on the class with a label in lower case'           | "@ToolParameter(index = 0, label = 'OUTPUT', arity = '1') @ToolParameter(index = 1, label = 'rest', arity = '1..*')" | ''                                                                                      || 'The 2nd @ToolParameter on the class ReportTool ' + LABEL_RULE
        'a parameter on the class of a type that is neither text nor a number'   | "@ToolParameter(index = 0, label = 'FLAG', arity = '1', type = 'boolean')"                        | ''                                                                                                         || 'The 1st @ToolParameter on the class ReportTool has a type that is neither string nor integer'
        'a parameter on the class, a whole number, with choices'                 | "@ToolParameter(index = 0, label = 'COUNT', arity = '1', type = 'integer', choices = ['one'], caseInsensitive = true)" | ''                                                                                    || 'The 1st @ToolParameter on the class ReportTool has choices and takes no text'
        'two parameters on the class with one index'                             | "@ToolParameter(index = 0, label = 'OUTPUT', arity = '1') @ToolParameter(index = 0, label = 'TARGET', arity = '1')" | ''                                                                                       || 'The 2nd @ToolParameter on the class ReportTool has the index 0, which another parameter has too: each parameter has an index of its own'
        'a parameter on the class with an index below 0'                         | "@ToolParameter(index = -1, label = 'OUTPUT', arity = '1')"                                       | ''                                                                                                         || 'The 1st @ToolParameter on the class ReportTool has an index that is not a whole number from 0'
        'an option and a parameter on one field'                                 | ''                                                                                                | "@ToolOption(names = ['--output']) @ToolParameter(index = 0, label = 'OUTPUT') String output"              || 'ReportTool.output is declared more than once: a field is one option or one parameter'
        'an option on a static field'                                            | ''                                                                                                | "@ToolOption(names = ['--since']) static String since"                                                     || 'ReportTool.since is static, and a value is given to the tool: declare the option or the parameter on a field of the tool'
        'a parameter on a final field'                                           | ''                                                                                                | "@ToolParameter(index = 0, label = 'OUTPUT') final String output = 'report.txt'"                           || 'ReportTool.output is final, so it cannot be given its value'
        'an option on a field with an arity'                                     | ''                                                                                                | "@ToolOption(names = ['--since'], arity = '1') String since"                                               || '@ToolOption on ReportTool.since gives an arity, which on a field the type of the field says: leave it out'
        'an option on a field with a type'                                       | ''                                                                                                | "@ToolOption(names = ['--limit'], type = 'integer') String limit"                                          || '@ToolOption on ReportTool.limit gives a type, which on a field the type of the field says: leave it out'
        'an option on an int field with choices'                                 | ''                                                                                                | "@ToolOption(names = ['--count'], choices = ['one']) int count"                                            || '@ToolOption on ReportTool.count gives choices, which only a field of the type String takes: the type of any other field says what it takes, and an enum has its constants for choices'
        'an option on a field, case-insensitive without choices'                 | ''                                                                                                | "@ToolOption(names = ['--since'], caseInsensitive = true) String since"                                    || '@ToolOption on ReportTool.since is case-insensitive without choices of its own: only the choices it gives are taken in any case'
        'an option on a field of a type that no option takes'                    | ''                                                                                                | "@ToolOption(names = ['--day']) Date day"                                                                  || '@ToolOption on ReportTool.day is on a field of the type java.util.Date, ' + OPTION_TYPES
        'an option on a list of numbers'                                         | ''                                                                                                | "@ToolOption(names = ['--number']) List<Integer> numbers"                                                  || '@ToolOption on ReportTool.numbers is on a field of the type java.util.List<java.lang.Integer>, ' + OPTION_TYPES
        'an option on a list that does not say what it holds'                    | ''                                                                                                | "@ToolOption(names = ['--tag']) List tags"                                                                 || '@ToolOption on ReportTool.tags is on a field of the type java.util.List, ' + OPTION_TYPES
        'an option on a list of texts with a default'                            | ''                                                                                                | "@ToolOption(names = ['--tag'], defaultValue = 'a') List<String> tags"                                     || '@ToolOption on ReportTool.tags is repeatable and has a default: an option given more than once has the values it is given'
        'a switch with a default'                                                | ''                                                                                                | "@ToolOption(names = ['--force'], defaultValue = 'true') boolean force"                                    || '@ToolOption on ReportTool.force is a switch and has a default: a switch is false unless it is given'
        'a switch of a Boolean field that is required'                           | ''                                                                                                | "@ToolOption(names = ['--force'], required = true) Boolean force"                                          || '@ToolOption on ReportTool.force is a switch and is required: a switch is given or not'
        'a required option with a default'                                       | ''                                                                                                | "@ToolOption(names = ['--since'], required = true, defaultValue = 'today') String since"                   || '@ToolOption on ReportTool.since is required and has a default, which it never takes'
        'an option on an int field whose default is not a whole number'          | ''                                                                                                | "@ToolOption(names = ['--limit'], defaultValue = 'ten') int limit"                                         || '@ToolOption on ReportTool.limit has a default that is not a whole number'
        'an option on an enum field whose default is not one of its constants'   | ''                                                                                                | "enum Format { TEXT, JSON }\n@ToolOption(names = ['--format'], defaultValue = 'XML') Format format"        || '@ToolOption on ReportTool.format has a default that is not one of its choices'
        'an option with a name the command line keeps for itself'                | ''                                                                                                | "@ToolOption(names = ['--help']) boolean help"                                                             || '@ToolOption on ReportTool.help takes the name --help, which the command line keeps for itself'
        'a parameter on a field with an arity'                                   | ''                                                                                                | "@ToolParameter(index = 0, label = 'OUTPUT', arity = '1') String output"                                   || '@ToolParameter on ReportTool.output gives an arity, which on a field the type of the field says: leave it out'
        'a parameter on a field with a type'                                     | ''                                                                                                | "@ToolParameter(index = 0, label = 'OUTPUT', type = 'string') String output"                               || '@ToolParameter on ReportTool.output gives a type, which on a field the type of the field says: leave it out'
        'a parameter on a field of a type that no parameter takes'               | ''                                                                                                | "@ToolParameter(index = 0, label = 'FORCE') boolean force"                                                 || '@ToolParameter on ReportTool.force is on a field of the type boolean, which no parameter takes: String, int, Integer, long, Long, an enum or List<String>'
        'a parameter on a field with a label in lower case'                      | ''                                                                                                | "@ToolParameter(index = 0, label = 'output') String output"                                                || '@ToolParameter on ReportTool.output ' + LABEL_RULE
        'a parameter on a field with an index below 0'                           | ''                                                                                                | "@ToolParameter(index = -1, label = 'OUTPUT') String output"                                               || '@ToolParameter on ReportTool.output has an index that is not a whole number from 0'
        'two parameters on fields with one index'                                | ''                                                                                                | "@ToolParameter(index = 0, label = 'SOURCE') String source\n@ToolParameter(index = 0, label = 'TARGET') String target" || '@ToolParameter on ReportTool.target has the index 0, which another parameter has too: each parameter has an index of its own'
        'parameters with a gap between their indexes'                            | ''                                                                                                | "@ToolParameter(index = 0, label = 'SOURCE') String source\n@ToolParameter(index = 2, label = 'TARGET') String target" || 'The parameters of ReportTool have the indexes 0, 2: they are counted from 0, without gaps'
        'a parameter that takes any number of values before the last'            | ''                                                                                                | "@ToolParameter(index = 0, label = 'SOURCES') List<String> sources\n@ToolParameter(index = 1, label = 'TARGET') String target" || 'ReportTool has a parameter that takes any number of values, SOURCES, before its last'
        'two options with one name'                                              | ''                                                                                                | "@ToolOption(names = ['--since']) String since\n@ToolOption(names = ['--since', '-s']) String from"        || 'ReportTool gives two options the name --since'
    }

    @Unroll
    def "the #place @ToolOption on a class is named by its place when it breaks a rule and has no long name"() {
        given: 'options on the class before it that keep the rules'
        String annotations = ((1..<number).collect { int each -> "@ToolOption(names = ['--switch${each}'], arity = '0')" } + ["@ToolOption(names = ['-x'])"]).join(' ')

        expect:
        ToolArguments.of(unseen(annotations, '')).broken == "The ${place} @ToolOption on the class ReportTool ${CLASS_OPTION_ARITY}".toString()

        where:
        number || place
        1      || '1st'
        2      || '2nd'
        3      || '3rd'
        4      || '4th'
        11     || '11th'
        12     || '12th'
        13     || '13th'
        21     || '21st'
        22     || '22nd'
        23     || '23rd'
    }

    def "a rule broken on a class the tool extends is said of that class"() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(ToolArgumentsSpec.classLoader)
        loaders << loader
        loader.parseClass("""${UNSEEN_IMPORTS}
abstract class DatedReport implements StandaloneTool {
    @ToolOption(names = ['--since']) static String since
}

class ReportTool extends DatedReport {
    @ToolParameter(index = 0, label = 'OUTPUT') String output
    boolean handle(ExecutionContext executionContext) { true }
}
""")

        when:
        ToolArguments declared = ToolArguments.of(loader.loadClass('ReportTool'))

        then:
        declared.broken == 'DatedReport.since is static, and a value is given to the tool: declare the option or the parameter on a field of the tool'
    }

    @Unroll
    def "a Java tool with #what of a type that is not on the class path it is run with is run as one that declares nothing"() {
        given: 'the tool compiled with the type, which is not there when it is run'
        File sources = new File(dir, "java/${className}/example")
        File classes = new File(dir, "java/${className}/classes")
        sources.mkdirs()
        new File(sources, 'Helper.java').text = 'package example;\n\npublic class Helper {\n}\n'
        new File(sources, "${className}.java").text = """package example;

import java.util.List;

import org.apache.grails.core.cli.ToolOption;

@ToolOption(names = {"--verbose"}, arity = "0")
public class ${className} {

    @ToolOption(names = {"--since"})
    public String since;

    ${field}
}
"""
        ByteArrayOutputStream javac = new ByteArrayOutputStream()
        int compiledJava = ToolProvider.systemJavaCompiler.run(null, javac, javac, '-d', classes.path, '-cp', System.getProperty('java.class.path'),
                new File(sources, 'Helper.java').path, new File(sources, "${className}.java").path)
        new File(classes, 'example/Helper.class').delete()
        URLClassLoader loader = new URLClassLoader([classes.toURI().toURL()] as URL[], ToolArgumentsSpec.classLoader)
        loaders << loader

        when:
        ToolArguments declared = ToolArguments.of(loader.loadClass("example.${className}"))

        then:
        compiledJava == 0
        !declared.declaring
        declared.broken == null

        where:
        what                  | className        | field
        'a field'             | 'HelperTool'     | 'public Helper helper;'
        'an option on a list' | 'HelperListTool' | '@ToolOption(names = {"--helper"})\n    public List<Helper> helpers;'
    }

    // reads the arguments of a tool of the compilations as the runners read them, and says what it read as the cases have it
    private Map<String, Object> read(String name, List<String> arguments) {
        Class<?> type = tool(name)
        ToolArguments declared = ToolArguments.of(type)
        assert declared.broken == null
        assert declared.declaring
        try {
            ToolArguments.Bound bound = declared.bind(([name] + arguments) as String[])
            Object instance = type.getDeclaredConstructor().newInstance()
            bound.applyTo(instance)
            return [bound: ToolArgumentsReport.bound(instance), remaining: bound.commandLine.remainingArgs,
                    options: ((DefaultCommandLine) bound.commandLine).undeclaredOptions]
        } catch (ToolArguments.Refused refused) {
            return [refused: refused.message]
        }
    }

    private Class<?> tool(String name) {
        tools.loadClass("example.${name.split('-').collect { String word -> word.capitalize() }.join('')}Tool")
    }

    // a tool the compiler did not see, as one of a jar built without the rules: only the runners hold it to them
    private Class<?> unseen(String annotations, String fields) {
        GroovyClassLoader loader = new GroovyClassLoader(ToolArgumentsSpec.classLoader)
        loaders << loader
        loader.parseClass("""${UNSEEN_IMPORTS}
${annotations}
class ReportTool implements StandaloneTool {
    ${fields}
    boolean handle(ExecutionContext executionContext) { true }
}
""")
    }

    private static void environment(String value) {
        if (value == null) {
            System.clearProperty(Environment.KEY)
        } else {
            System.setProperty(Environment.KEY, value)
        }
    }
}

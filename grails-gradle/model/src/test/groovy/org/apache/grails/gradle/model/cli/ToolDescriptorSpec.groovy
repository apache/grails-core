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

import spock.lang.Specification
import spock.lang.Unroll

/**
 * What writes a descriptor and what reads one agree: nothing is written that is then refused.
 */
class ToolDescriptorSpec extends Specification {

    private static final String CLASS = 'example.GreetCommand'

    private static final String OPTION = 'has declarations that have an option, the 1st, that '
    private static final String PARAMETER = 'has declarations that have a parameter, the 1st, that '
    private static final String TOOL = 'has declarations that say that the tool '
    private static final String LABEL = 'has a label that is not an upper-case letter followed by at most 31 upper-case letters, digits and hyphens, as DATE'
    private static final String PARAMETER_LABEL = 'has no label that is an upper-case letter followed by at most 31 upper-case letters, digits and hyphens, as OUTPUT'
    private static final String DEFAULT = 'has a default that is not one line of at most 128 characters that can be shown'
    private static final String DESCRIPTION = 'has a description that is not one line of at most 512 characters that can be shown'
    private static final String CHOICES = 'has choices that are not 1 to 64 different names of at most 64 characters, each an ASCII letter, _ or $ followed by ASCII letters, digits, _ and $'
    private static final String NOT_WHOLE = 'has a default that is not a whole number'

    @Unroll
    def "what is written for #title is read back as it was"() {
        when:
        String json = ToolDescriptor.describe(CLASS, name, description)
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, json.getBytes('US-ASCII'))

        then:
        read.name == name
        read.description == description

        where:
        title                         | name           | description
        'a name and a description'    | 'greet'        | 'Greets someone'
        'no description'              | 'greet'        | null
        'an empty description'        | 'greet'        | ''
        'the longest name'            | 'a' * 64       | 'x' * 512
        'digits and hyphens'          | 's2-quick-2fa' | 'Says "hi" \\ to é 日本 😀'
        'markup of a command line'    | 'greet'        | '@|red not for a terminal|@ ${also.not}'
    }

    @Unroll
    def "whether a tool starts the application, and what is deprecated about it, are read back as written: #title"() {
        when:
        String json = ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', target, startsApplication, deprecated)
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, json.getBytes('US-ASCII'))

        then:
        json == '{"format":1,"class":"example.GreetCommand","name":"greet","description":"Greets someone",' + members + '}\n'
        read.target == target
        read.startsApplication == starts
        read.deprecated == listed

        where:
        title                                            | target        | startsApplication | deprecated         || starts | listed             | members
        'a tool that runs in the application'            | 'application' | true              | []                 || true   | []                 | '"target":"application","startsApplication":true'
        'a tool the build runs without the application'  | 'application' | false             | null               || false  | []                 | '"target":"application","startsApplication":false'
        'a tool of a deprecated type'                    | 'application' | true              | ['type']           || true   | ['type']           | '"target":"application","startsApplication":true,"deprecated":["type"]'
        'a tool in a deprecated folder'                  | 'application' | false             | ['folder']         || false  | ['folder']         | '"target":"application","startsApplication":false,"deprecated":["folder"]'
        'both, in the order of the format, each once'    | 'application' | true              | ['folder', 'type', 'folder'] || true | ['type', 'folder'] | '"target":"application","startsApplication":true,"deprecated":["type","folder"]'
        'a standalone tool, which starts nothing'        | 'standalone'  | true              | ['type']           || false  | ['type']           | '"target":"standalone","deprecated":["type"]'
    }

    def "a descriptor without the members is of a tool that starts the application and has nothing deprecated, and what is read of it cannot be changed"() {
        when:
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, '{"format":1,"class":"example.GreetCommand","name":"greet"}'.getBytes('US-ASCII'))

        then:
        read.target == 'application'
        read.startsApplication
        read.deprecated == []

        when:
        read.deprecated << 'type'

        then:
        thrown(UnsupportedOperationException)
    }

    def "a standalone descriptor that says it starts the application is read as one that does not"() {
        expect:
        !ToolDescriptor.read(CLASS, '{"format":1,"class":"example.GreetCommand","name":"greet","target":"standalone","startsApplication":true}'.getBytes('US-ASCII')).startsApplication
    }

    def "no descriptor is written for something deprecated the format does not know"() {
        expect:
        ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, ['type', 'name']) == null

        and: 'which the reader would refuse'
        refusal(ToolDescriptor.toJson(CLASS, 'greet', 'Greets someone', 'application', true, ['type', 'name'])) == 'has a deprecated that is not a list of type and folder'
    }

    def "the keys a tool is registered under are the one of the tool contract and the one Grails 8 and 9 wrote"() {
        expect:
        ToolDescriptor.FACTORIES_KEY_TOOL == 'org.apache.grails.core.cli.GrailsTool'
        ToolDescriptor.FACTORIES_KEY_COMMAND == 'org.apache.grails.core.cli.ApplicationCommand'
        ToolDescriptor.FACTORIES_KEYS == [ToolDescriptor.FACTORIES_KEY_TOOL, ToolDescriptor.FACTORIES_KEY_COMMAND]
        ToolDescriptor.DIRECTORY == 'META-INF/grails-tools'
        ToolDescriptor.location('example.GreetCommand') == 'META-INF/grails-tools/example.GreetCommand.json'

        and: 'what is registered that is not the name of a class has no descriptor'
        ToolDescriptor.location('../example.GreetCommand') == null
        ToolDescriptor.location(null) == null
    }

    @Unroll
    def "the name the class #className gives is #name"() {
        expect:
        ToolDescriptor.conventionName(className) == name

        where:
        className                          || name
        'example.CreateReportTool'         || 'create-report'
        'example.CreateReportCommand'      || 'create-report'
        'example.ToolTool'                 || 'tool'
        'example.ReportToolCommand'        || 'report-tool'
        'example.ReportCommandTool'        || 'report-command'
        'CreateReportTool'                 || 'create-report'
    }

    @Unroll
    def "the name the class #className gives as a command of Grails 8 and 9 is #name, and as a class registered without a descriptor under #keys is #registered"() {
        expect: 'a command keeps the ending Tool, as ApplicationCommand.getName() of Grails 8 and 9 did'
        ToolDescriptor.commandConventionName(className) == name

        and: 'a class registered under the key of the command contract alone is such a command, and any other is a tool'
        ToolDescriptor.registeredName(className, keys.contains(ToolDescriptor.FACTORIES_KEY_TOOL)) == registered

        where:
        className                     | keys                                                                 || name                  | registered
        'example.ExportTool'          | [ToolDescriptor.FACTORIES_KEY_COMMAND]                               || 'export-tool'         | 'export-tool'
        'example.ExportTool'          | [ToolDescriptor.FACTORIES_KEY_TOOL]                                  || 'export-tool'         | 'export'
        'example.ExportTool'          | [ToolDescriptor.FACTORIES_KEY_TOOL, ToolDescriptor.FACTORIES_KEY_COMMAND] || 'export-tool'    | 'export'
        'example.UrlMappingsReportCommand' | [ToolDescriptor.FACTORIES_KEY_COMMAND]                          || 'url-mappings-report' | 'url-mappings-report'
        'example.ReportToolCommand'   | [ToolDescriptor.FACTORIES_KEY_COMMAND]                               || 'report-tool'         | 'report-tool'
        // as in Grails 8 and 9, a class name with Command in it loses its last seven letters
        'example.ReportCommandTool'   | [ToolDescriptor.FACTORIES_KEY_COMMAND]                               || 'report-comm'         | 'report-comm'
        'example.ToolTool'            | [ToolDescriptor.FACTORIES_KEY_COMMAND]                               || 'tool-tool'           | 'tool-tool'
        'example.Exporter'            | [ToolDescriptor.FACTORIES_KEY_TOOL]                                  || 'exporter'            | 'exporter'
    }

    @Unroll
    def "a description that is #title is left out, so that the reader takes the rest"() {
        when:
        String json = ToolDescriptor.describe(CLASS, 'greet', description)
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, json.getBytes('US-ASCII'))

        then:
        !json.contains('description')
        read.name == 'greet'
        read.description == null

        and: 'which is what the reader does with it, were it written'
        refusal(ToolDescriptor.toJson(CLASS, 'greet', description)) != 'was read'

        where:
        title                        | description
        'two lines'                  | 'line one\nline two'
        'two lines of Windows'       | 'line one\r\nline two'
        'with a tab'                 | 'one\ttwo'
        'with an escape sequence'    | 'red \u001b[31m'
        '600 characters'             | 'x' * 600
        'with a line separator'      | 'one two'
        'with a direction override'  | 'one ‮ two'
        'half a surrogate pair'      | 'one \ud83d'
    }

    @Unroll
    def "no descriptor is written for #title"() {
        expect:
        ToolDescriptor.describe(className, name, 'Greets someone') == null

        and: 'which the reader would refuse'
        className != CLASS || refusal(ToolDescriptor.toJson(className, name, 'Greets someone')).startsWith('has a name that cannot be')

        where:
        title                                   | className           | name
        'an empty name'                         | CLASS               | ''
        'the name the class Command gives'      | CLASS               | ToolDescriptor.conventionName('example.Command')
        'a name with upper case'                | CLASS               | 'Say Hello'
        'a name of 65 characters'               | CLASS               | 'a' * 65
        'a name that starts with a digit'       | CLASS               | '1st'
        'a name with two hyphens together'      | CLASS               | 'a--b'
        'a class name that is none'             | 'example.Greet Cmd' | 'greet'
        'a class name outside ASCII'            | 'example.Grüße'     | 'greet'
    }

    @Unroll
    def "a descriptor that #title is refused with a reason and nothing else is thrown"() {
        expect:
        refusal(content).startsWith(reason)

        where:
        title                             | content                                                              | reason
        'ends inside an escape'           | '{"format":1,"class":"example.GreetCommand","name":"greet\\'         | 'is not JSON in UTF-8'
        'ends inside a unicode escape'    | '{"format":1,"class":"example.GreetCommand","name":"\\u00'           | 'is not JSON in UTF-8'
        'has something after the object'  | '{"format":1,"class":"example.GreetCommand","name":"greet"}{}'       | 'is not JSON in UTF-8'
        'has a name twice'                | '{"format":1,"class":"example.GreetCommand","name":"a","name":"b"}'  | 'is not JSON in UTF-8'
        'has a short unicode escape'      | '{"format":1,"class":"example.GreetCommand","name":"\\u61"}'         | 'is not JSON in UTF-8'
        'is nested too deep'              | '{"format":1,"class":"example.GreetCommand","name":"a","x":[[[[1]]]]}' | 'is not JSON in UTF-8'
        'is nested without end'           | '[' * 16000                                                          | 'is not JSON in UTF-8'
        'is an array'                     | '[1]'                                                                | 'is not a JSON object'
        'is too large'                    | '{"format":1,"class":"example.GreetCommand","name":"a","x":"' + 'x' * 17000 + '"}' | 'has more than 16384 bytes'
        'is of format 2'                  | '{"format":2,"class":"example.GreetCommand","name":"greet"}'         | 'is not of format 1'
        'has the format as 1.0'           | '{"format":1.0,"class":"example.GreetCommand","name":"greet"}'       | 'is not of format 1'
        'has the format as text'          | '{"format":"1","class":"example.GreetCommand","name":"greet"}'       | 'is not of format 1'
        'is of another class'             | '{"format":1,"class":"example.Other","name":"greet"}'                | 'is the descriptor of another class'
        'has no name'                     | '{"format":1,"class":"example.GreetCommand"}'                        | 'has a name that cannot be'
        'has a number for a name'         | '{"format":1,"class":"example.GreetCommand","name":42}'              | 'has a name that cannot be'
        'has a list for a description'    | '{"format":1,"class":"example.GreetCommand","name":"a","description":["x"]}' | 'has a description that is not one line'
        'is for the console'              | '{"format":1,"class":"example.GreetCommand","name":"a","target":"console"}' | 'is for the execution target console'
        'is for nowhere'                  | '{"format":1,"class":"example.GreetCommand","name":"a","target":"no\\u001bwhere"}' | 'has an execution target that does not exist'
        'is for the target gradle'        | '{"format":1,"class":"example.GreetCommand","name":"a","target":"gradle"}' | 'has an execution target that does not exist'
        'starts the application as text'  | '{"format":1,"class":"example.GreetCommand","name":"a","startsApplication":"false"}' | 'has a startsApplication that is neither true nor false'
        'starts the application as 0'     | '{"format":1,"class":"example.GreetCommand","name":"a","startsApplication":0}' | 'has a startsApplication that is neither true nor false'
        'has one thing deprecated as text' | '{"format":1,"class":"example.GreetCommand","name":"a","deprecated":"type"}' | 'has a deprecated that is not a list of type and folder'
        'has something else deprecated'   | '{"format":1,"class":"example.GreetCommand","name":"a","deprecated":["type","name"]}' | 'has a deprecated that is not a list of type and folder'
        'has a number deprecated'         | '{"format":1,"class":"example.GreetCommand","name":"a","deprecated":[1]}' | 'has a deprecated that is not a list of type and folder'
    }

    def "members a later format adds are ignored"() {
        when:
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, ('{"format":1,"class":"example.GreetCommand","name":"greet",' +
                '"options":[{"names":["-f","--force"],"arity":"0"}],"later":{"a":[1,2.5e3,true,null]}}').getBytes('UTF-8'))

        then:
        read.name == 'greet'
        read.description == null
    }

    def "what a tool declares is written after the other members, each only where it says something, and read back as it was"() {
        given:
        ToolDescriptor.Declarations declarations = new ToolDescriptor.Declarations(
                [[names: ['--since', '-s'], arity: '1', type: 'string', label: 'DATE', required: false, description: 'The first day', repeatable: false],
                 [names: ['--format'], arity: '1', type: 'string', label: 'FORMAT', choices: ['TEXT', 'JSON'], default: 'TEXT'],
                 [names: ['--force'], arity: '0', type: 'boolean', description: '']],
                [[label: 'OUTPUT', arity: '1', type: 'string', description: 'The file'], [label: 'MORE', arity: '0..*', type: 'string']],
                [readOnlyHint: true], true, ['hints', 'description'])

        when:
        String json = ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, [], declarations)
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, json.getBytes('US-ASCII'))

        then:
        json == '{"format":1,"class":"example.GreetCommand","name":"greet","description":"Greets someone","target":"application","startsApplication":true,' +
                '"options":[{"names":["--since","-s"],"arity":"1","type":"string","label":"DATE","description":"The first day"},' +
                '{"names":["--format"],"arity":"1","type":"string","label":"FORMAT","choices":["TEXT","JSON"],"default":"TEXT"},' +
                '{"names":["--force"],"arity":"0","type":"boolean"}],' +
                '"parameters":[{"label":"OUTPUT","arity":"1","type":"string","description":"The file"},{"label":"MORE","arity":"0..*","type":"string","repeatable":true}],' +
                '"hints":{"readOnlyHint":true,"destructiveHint":true,"idempotentHint":false,"openWorldHint":true},"readsInput":true,"incomplete":["description","hints"]}\n'
        read.declarations.options == declarations.options
        read.declarations.parameters == declarations.parameters
        read.declarations.hints == declarations.hints
        read.declarations.readsInput
        read.declarations.incomplete == ['description', 'hints']
        read.declarations.declaring
    }

    def "a tool that declares nothing and lacks nothing has the descriptor it had before declarations"() {
        expect:
        ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, [], ToolDescriptor.Declarations.NONE) ==
                ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, [])
        !ToolDescriptor.read(CLASS, ToolDescriptor.describe(CLASS, 'greet', 'Greets someone').getBytes('US-ASCII')).declarations.declaring
    }

    def "a descriptor written by hand, as a Java tool has, is read in the form a compiled one has"() {
        when:
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, ('{"format":1,"class":"example.GreetCommand","name":"greet",' +
                '"options":[{"description":"Replaces","arity":"0","names":["-f","--force"],"required":false}],' +
                '"parameters":[{"arity":"1..*","label":"FILES"}],"readsInput":false,"incomplete":[]}').getBytes('UTF-8'))

        then: 'the type its arity gives, in the order of the members, without what says nothing'
        read.declarations.options == [[names: ['-f', '--force'], arity: '0', type: 'boolean', description: 'Replaces']]
        read.declarations.parameters == [[label: 'FILES', arity: '1..*', type: 'string', repeatable: true]]
        read.declarations.hints == null
        !read.declarations.readsInput
        read.declarations.incomplete == []
    }

    @Unroll
    def "a descriptor whose declarations #title is refused with the rule, and nothing else is thrown"() {
        expect:
        refusal('{"format":1,"class":"example.GreetCommand","name":"greet",' + members + '}') == reason

        where:
        title                                   | members                                                                             || reason
        'are no list'                           | '"options":{"names":["--a"]}'                                                        || 'has options that are not a list'
        'have something that is no option'      | '"options":[1]'                                                                      || 'has declarations that have an option, the 1st, that is not a JSON object'
        'have an option without names'          | '"options":[{"arity":"0"}]'                                                          || 'has declarations that have an option, the 1st, that has no names'
        'have an option of arity 2'             | '"options":[{"names":["--a"],"arity":"0"},{"names":["--b"],"arity":"2"}]'            || 'has declarations that have an option, the 2nd, that has an arity that is neither 0, for a switch, nor 1, for an option that takes a value'
        'have a name with a control character'  | '"options":[{"names":["--a\\u001b"],"arity":"0"}]'                                   || 'has declarations that have an option, the 1st, that has a name that is neither a long name (two hyphens, a lower-case letter, then letters, digits and single hyphens, at most 32 characters, as --since) nor a short name (a hyphen and one letter, as -s)'
        'have a switch of the type string'      | '"options":[{"names":["--a"],"arity":"0","type":"string"}]'                          || 'has declarations that have an option, the 1st, that has a type its arity does not take: a switch is boolean, and an option that takes a value is string or integer'
        'have a parameter of arity 2'           | '"parameters":[{"label":"A","arity":"2"}]'                                           || 'has declarations that have a parameter, the 1st, that has an arity that is none of 1, 0..1, 1..*, 0..*'
        'give two options one name'             | '"options":[{"names":["--a"],"arity":"0"},{"names":["--a"],"arity":"1"}]'            || 'has declarations that say that the tool gives two options the name --a'
        'have the rest before the last'         | '"parameters":[{"label":"A","arity":"0..*"},{"label":"B","arity":"0..1"}]'           || 'has declarations that say that the tool has a parameter that takes any number of values, A, before its last'
        'have hints that are text'              | '"hints":"read-only"'                                                                || 'has hints that are not an object with readOnlyHint, destructiveHint, idempotentHint, openWorldHint, each true or false'
        'have three hints'                      | '"hints":{"readOnlyHint":true,"destructiveHint":true,"idempotentHint":true}'         || 'has hints that are not an object with readOnlyHint, destructiveHint, idempotentHint, openWorldHint, each true or false'
        'read input as text'                    | '"readsInput":"yes"'                                                                 || 'has a readsInput that is neither true nor false'
        'lack something else'                   | '"incomplete":["everything"]'                                                        || 'has an incomplete that is not a list of description, arguments, hints'
        'take no choices in any case'           | '"options":[{"names":["--a"],"arity":"1","caseInsensitive":true}]'                   || 'has declarations that have an option, the 1st, that is case-insensitive and has no choices, which are what it would take in any case'
        'take choices of one case in any case'  | '"options":[{"names":["--a"],"arity":"1","choices":["x","X"],"caseInsensitive":true}]' || 'has declarations that have an option, the 1st, that is case-insensitive and has choices that differ only in case, which it cannot tell apart'
        'say in any case with text'             | '"parameters":[{"label":"A","arity":"1","choices":["x"],"caseInsensitive":"yes"}]'    || 'has declarations that have a parameter, the 1st, that has a caseInsensitive that is neither true nor false'
        'have choices of a whole number'        | '"parameters":[{"label":"A","arity":"1","type":"integer","choices":["x"]}]'          || 'has declarations that have a parameter, the 1st, that has choices and takes no text'
        'have an option with an empty list of names' | '"options":[{"names":[],"arity":"0"}]'                                          || OPTION + 'has no names'
        'have an option with a number for a name' | '"options":[{"names":["--a",1],"arity":"0"}]'                                       || OPTION + 'has no names'
        'have an option with five names'        | '"options":[{"names":["--a","--b","--c","--d","-e"],"arity":"0"}]'                  || OPTION + 'has more than 4 names'
        'take the name --help'                  | '"options":[{"names":["--help"],"arity":"0"}]'                                       || OPTION + 'takes the name --help, which the command line keeps for itself'
        'take the name -D'                      | '"options":[{"names":["--define","-D"],"arity":"1"}]'                                || OPTION + 'takes the name -D, which the command line keeps for itself'
        'give an option one name twice'         | '"options":[{"names":["--a","--a"],"arity":"0"}]'                                    || OPTION + 'has a name twice'
        'have an option with a short name only' | '"options":[{"names":["-a"],"arity":"0"}]'                                           || OPTION + 'has no long name, as --since'
        'have an option with two short names'   | '"options":[{"names":["--a","-a","-b"],"arity":"0"}]'                                || OPTION + 'has more than one short name'
        'have an option that takes a boolean'   | '"options":[{"names":["--a"],"arity":"1","type":"boolean"}]'                         || OPTION + 'has a type its arity does not take: a switch is boolean, and an option that takes a value is string or integer'
        'have a label in lower case'            | '"options":[{"names":["--a"],"arity":"1","label":"date"}]'                           || OPTION + LABEL
        'have a number for a label'             | '"options":[{"names":["--a"],"arity":"1","label":7}]'                                || OPTION + LABEL
        'say required with text'                | '"options":[{"names":["--a"],"arity":"1","required":"yes"}]'                         || OPTION + 'has a required that is neither true nor false'
        'say repeatable with a number'          | '"options":[{"names":["--a"],"arity":"1","repeatable":1}]'                           || OPTION + 'has a repeatable that is neither true nor false'
        'have a switch with a label'            | '"options":[{"names":["--a"],"arity":"0","label":"A"}]'                              || OPTION + 'is a switch and has a label: a switch takes no value'
        'have a switch that is required'        | '"options":[{"names":["--a"],"arity":"0","required":true}]'                          || OPTION + 'is a switch and is required: a switch is given or not'
        'have a switch that is repeatable'      | '"options":[{"names":["--a"],"arity":"0","repeatable":true}]'                        || OPTION + 'is a switch and is repeatable: a switch is given once or not'
        'have a switch with a default'          | '"options":[{"names":["--a"],"arity":"0","default":"false"}]'                        || OPTION + 'is a switch and has a default: a switch is false unless it is given'
        'have a number for a default'           | '"options":[{"names":["--a"],"arity":"1","default":7}]'                              || OPTION + DEFAULT
        'have a default of 129 characters'      | '"options":[{"names":["--a"],"arity":"1","default":"' + 'x' * 129 + '"}]'            || OPTION + DEFAULT
        'have a default of two lines'           | '"options":[{"names":["--a"],"arity":"1","default":"a\\nb"}]'                        || OPTION + DEFAULT
        'have a default and be required'        | '"options":[{"names":["--a"],"arity":"1","required":true,"default":"x"}]'            || OPTION + 'is required and has a default, which it never takes'
        'have a default and be repeatable'      | '"options":[{"names":["--a"],"arity":"1","repeatable":true,"default":"x"}]'          || OPTION + 'is repeatable and has a default: an option given more than once has the values it is given'
        'have a word for a whole number'        | '"options":[{"names":["--a"],"arity":"1","type":"integer","default":"ten"}]'         || OPTION + NOT_WHOLE
        'have 20 digits for a whole number'     | '"options":[{"names":["--a"],"arity":"1","type":"integer","default":"' + '1' * 20 + '"}]' || OPTION + NOT_WHOLE
        'have a whole number beyond a long'     | '"options":[{"names":["--a"],"arity":"1","type":"integer","default":"9223372036854775808"}]' || OPTION + NOT_WHOLE
        'have a default none of the choices'    | '"options":[{"names":["--a"],"arity":"1","choices":["x","y"],"default":"z"}]'        || OPTION + 'has a default that is not one of its choices'
        'have a number for a description'       | '"options":[{"names":["--a"],"arity":"1","description":7}]'                          || OPTION + DESCRIPTION
        'have a description of 513 characters'  | '"options":[{"names":["--a"],"arity":"1","description":"' + 'x' * 513 + '"}]'        || OPTION + DESCRIPTION
        'have a description of two lines'       | '"options":[{"names":["--a"],"arity":"1","description":"a\\u2029b"}]'                || OPTION + DESCRIPTION
        'have a text for the choices'           | '"options":[{"names":["--a"],"arity":"1","choices":"x"}]'                            || OPTION + CHOICES
        'have no choices'                       | '"options":[{"names":["--a"],"arity":"1","choices":[]}]'                             || OPTION + CHOICES
        'have 65 choices'                       | '"options":[{"names":["--a"],"arity":"1","choices":[' + (0..64).collect { "\"c${it}\"" }.join(',') + ']}]' || OPTION + CHOICES
        'have a choice twice'                   | '"options":[{"names":["--a"],"arity":"1","choices":["x","x"]}]'                      || OPTION + CHOICES
        'have a number for a choice'            | '"options":[{"names":["--a"],"arity":"1","choices":[1]}]'                            || OPTION + CHOICES
        'have a choice of 65 characters'        | '"options":[{"names":["--a"],"arity":"1","choices":["' + 'c' * 65 + '"]}]'           || OPTION + CHOICES
        'have a choice that is no name'         | '"options":[{"names":["--a"],"arity":"1","choices":["a-b"]}]'                        || OPTION + CHOICES
        'have a parameter without a label'      | '"parameters":[{"arity":"1"}]'                                                       || PARAMETER + PARAMETER_LABEL
        'have a parameter with a label in lower case' | '"parameters":[{"label":"out","arity":"1"}]'                                   || PARAMETER + PARAMETER_LABEL
        'have a parameter that takes a boolean' | '"parameters":[{"label":"A","arity":"1","type":"boolean"}]'                          || PARAMETER + 'has a type that is neither string nor integer'
        'have a parameter with a number for a description' | '"parameters":[{"label":"A","arity":"1","description":7}]'                  || PARAMETER + DESCRIPTION
        'have a repeatable parameter of one value' | '"parameters":[{"label":"A","arity":"1","repeatable":true}]'                       || PARAMETER + 'has a repeatable that its arity does not say'
        'have a parameter of any number of values that is not repeatable' | '"parameters":[{"label":"A","arity":"0..*","repeatable":false}]' || PARAMETER + 'has a repeatable that its arity does not say'
        'have something that is no parameter'   | '"parameters":[1]'                                                                   || PARAMETER + 'is not a JSON object'
        'are no list of parameters'             | '"parameters":{"label":"A","arity":"1"}'                                             || 'has parameters that are not a list'
        'declare 33 options'                    | '"options":[' + (0..32).collect { "{\"names\":[\"--o${it}\"],\"arity\":\"0\"}" }.join(',') + ']' || TOOL + 'declares more than 32 options'
        'declare 17 parameters'                 | '"parameters":[' + (0..16).collect { "{\"label\":\"P${it}\",\"arity\":\"0..1\"}" }.join(',') + ']' || TOOL + 'declares more than 16 parameters'
        'give two parameters one label'         | '"parameters":[{"label":"A","arity":"1"},{"label":"A","arity":"0..1"}]'              || TOOL + 'gives two parameters the label A'
        'have a parameter to be given after one that can be left out' | '"parameters":[{"label":"A","arity":"0..1"},{"label":"B","arity":"1"}]' || TOOL + 'has a parameter that has to be given, B, after one that can be left out'
        'lack something given as text'          | '"incomplete":"hints"'                                                               || 'has an incomplete that is not a list of description, arguments, hints'
    }

    @Unroll
    def "declarations at the bounds of the rules are read in the form a compiled tool has them: #title"() {
        when:
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, ('{"format":1,"class":"example.GreetCommand","name":"greet",' + members + '}').getBytes('UTF-8'))

        then:
        read.declarations.options == options
        read.declarations.parameters == parameters
        read.declarations.declaring

        where:
        title                                                 | members                                                                                               || options | parameters
        'an option with four names, one of them short'        | '"options":[{"names":["--a","--b","--c","-d"],"arity":"0"}]'                                         || [[names: ['--a', '--b', '--c', '-d'], arity: '0', type: 'boolean']] | []
        'the least whole number for a default'                | '"options":[{"names":["--top"],"arity":"1","type":"integer","default":"-9223372036854775808"}]'     || [[names: ['--top'], arity: '1', type: 'integer', default: '-9223372036854775808']] | []
        'a required option, and one that is repeatable'       | '"options":[{"names":["--a"],"arity":"1","required":true},{"names":["--b"],"arity":"1","repeatable":true}]' || [[names: ['--a'], arity: '1', type: 'string', required: true], [names: ['--b'], arity: '1', type: 'string', repeatable: true]] | []
        'parameters that can be left out, then the rest'      | '"parameters":[{"label":"A","arity":"0..1"},{"label":"B","arity":"0..1"},{"label":"C","arity":"0..*","repeatable":true}]' || [] | [[label: 'A', arity: '0..1', type: 'string'], [label: 'B', arity: '0..1', type: 'string'], [label: 'C', arity: '0..*', type: 'string', repeatable: true]]
        'parameters only'                                     | '"parameters":[{"label":"FILES","arity":"1..*","type":"integer"}]'                                   || [] | [[label: 'FILES', arity: '1..*', type: 'integer', repeatable: true]]
    }

    def "a tool declares as many options and parameters as the rules let it, each as long as they let it"() {
        given:
        List<String> choices = (0..<ToolDescriptor.MAX_CHOICES).collect { int index -> 'c' * 60 + String.format('%04d', index) }
        List<Map> options = (0..<ToolDescriptor.MAX_OPTIONS).collect { int index ->
            [names: ["--o${index}".toString()], arity: '1', default: 'd' * ToolDescriptor.MAX_DEFAULT_LENGTH] as Map
        }
        options[0] = [names: ['--choice'], arity: '1', choices: choices, default: choices.last()]
        List<Map> parameters = (0..<ToolDescriptor.MAX_PARAMETERS).collect { int index -> [label: "P${index}".toString(), arity: '0..1'] as Map }

        when:
        ToolDescriptor.Declarations declarations = new ToolDescriptor.Declarations(options, parameters, null, false, null)

        then:
        declarations.options.size() == 32
        declarations.options[0].get('choices') == choices
        declarations.options[1].get('default') == 'd' * 128
        declarations.parameters*.label == (0..15).collect { "P${it}".toString() }
    }

    @Unroll
    def "the option that breaks a rule is named by its place: the #place#suffix"() {
        given: 'options that keep the rules before the one that does not'
        List<Map> options = (1..<place).collect { int index -> [names: ["--o${index}".toString()], arity: '0'] as Map } + [[names: [], arity: '0']]

        when:
        new ToolDescriptor.Declarations(options, null, null, false, null)

        then:
        IllegalArgumentException refused = thrown()
        refused.message == "The declarations have an option, the ${place}${suffix}, that has no names".toString()

        where:
        place || suffix
        1     || 'st'
        2     || 'nd'
        3     || 'rd'
        4     || 'th'
        11    || 'th'
        12    || 'th'
        13    || 'th'
        21    || 'st'
        22    || 'nd'
        23    || 'rd'
    }

    def "a tool declares something when it has an option or a parameter, and hints and input alone are no declarations"() {
        expect:
        new ToolDescriptor.Declarations(null, [[label: 'OUTPUT', arity: '1']], null, false, null).declaring
        new ToolDescriptor.Declarations([[names: ['--force'], arity: '0']], null, null, false, null).declaring
        !new ToolDescriptor.Declarations(null, null, [readOnlyHint: true], true, ['description']).declaring
        !ToolDescriptor.Declarations.NONE.declaring
    }

    def "a descriptor written with no declarations at all is the one written with none declared"() {
        expect:
        ToolDescriptor.toJson(CLASS, 'greet', 'Greets someone', 'application', true, [], null) ==
                ToolDescriptor.toJson(CLASS, 'greet', 'Greets someone', 'application', true, [])
        ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, [], null) == ToolDescriptor.describe(CLASS, 'greet', 'Greets someone')
    }

    def "what is said of a tool that is not read from a descriptor is what a descriptor without the members says"() {
        when:
        ToolDescriptor.Described plain = new ToolDescriptor.Described('greet', 'Greets someone')
        ToolDescriptor.Described standalone = new ToolDescriptor.Described('tail', null, 'standalone', true, ['folder', 'type', 'folder'])
        ToolDescriptor.Described undeclared = new ToolDescriptor.Described('report', null, 'application', false, null, null)

        then: 'a tool that starts the application, with nothing deprecated and nothing declared'
        plain.name == 'greet'
        plain.description == 'Greets someone'
        plain.target == 'application'
        plain.startsApplication
        plain.deprecated == []
        plain.declarations.is(ToolDescriptor.Declarations.NONE)

        and: 'a standalone tool never starts the application, and what is deprecated is in the order of the format, each once'
        !standalone.startsApplication
        standalone.deprecated == ['type', 'folder']
        standalone.declarations.is(ToolDescriptor.Declarations.NONE)

        and: 'no list of what is deprecated is nothing deprecated, and no declarations are none'
        !undeclared.startsApplication
        undeclared.deprecated == []
        undeclared.declarations.is(ToolDescriptor.Declarations.NONE)
    }

    @Unroll
    def "#rule takes #shown: #taken"() {
        expect:
        ToolDescriptor."${rule}"(value) == taken

        where:
        rule                | value                                   || taken
        'isCommandName'     | null                                    || false
        'isClassName'       | null                                    || false
        'isClassName'       | 'a.' * 127 + 'b'                        || true
        'isClassName'       | 'a.' * 127 + 'bc'                       || false
        'isDescription'     | null                                    || false
        'isDescription'     | 'x' * 512                               || true
        'isDescription'     | 'x' * 513                               || false
        'isDescription'     | 'one \u2029 paragraph'                  || false
        'isDescription'     | 'one \ue000 of private use'             || false
        'isDescription'     | 'one \udb80\udc00 of private use'       || false
        'isDescription'     | 'one \u0378 unassigned'                 || false
        'isDescription'     | 'one \ud83d\ude00 face'                 || true
        'isLongOptionName'  | null                                    || false
        'isLongOptionName'  | '--' + 'a' * 30                         || true
        'isLongOptionName'  | '--' + 'a' * 31                         || false
        'isLongOptionName'  | '--dataSource'                          || true
        'isLongOptionName'  | '--Since'                               || false
        'isShortOptionName' | null                                    || false
        'isShortOptionName' | '-s'                                    || true
        'isShortOptionName' | '-1'                                    || false
        'isShortOptionName' | '--s'                                   || false
        'isLabel'           | null                                    || false
        'isLabel'           | 'D' * 32                                || true
        'isLabel'           | 'D' * 33                                || false
        'isLabel'           | 'DOMAIN-CLASS'                          || true
        'isLabel'           | '1DATE'                                 || false
        'isWholeNumber'     | null                                    || false
        'isWholeNumber'     | ''                                      || false
        'isWholeNumber'     | '+7'                                    || true
        'isWholeNumber'     | '-9223372036854775808'                  || true
        'isWholeNumber'     | '9223372036854775807'                   || true
        'isWholeNumber'     | '9223372036854775808'                   || false
        'isWholeNumber'     | '-9223372036854775809'                  || false
        'isWholeNumber'     | '1' * 20                                || false
        'isWholeNumber'     | '1.0'                                   || false
        'isWholeNumber'     | '\u0661'                                || false

        shown = value == null ? 'nothing' : value.length() > 40 ? "${value.length()} characters".toString() : value
    }

    @Unroll
    def "an option whose declaration gives no label has the label of its first long name: #names"() {
        expect:
        ToolDescriptor.defaultLabel(names) == label

        where:
        names                       || label
        ['--dataSource', '-d']      || 'DATASOURCE'
        ['-d', '--since', '--from'] || 'SINCE'
        ['--dry-run']               || 'DRY-RUN'
        ['-d']                      || null
        []                          || null
        null                        || null
    }

    def "an option or a parameter that takes its choices in any case says so after its choices, and only then"() {
        given:
        ToolDescriptor.Declarations declarations = new ToolDescriptor.Declarations(
                [[names: ['--views'], arity: '1', choices: ['gsp', 'json'], caseInsensitive: true, default: 'gsp'],
                 [names: ['--format'], arity: '1', choices: ['yaml', 'json'], caseInsensitive: false],
                 [names: ['--top'], arity: '1', type: 'integer', default: '30']],
                [[label: 'ACTION', arity: '0..1', choices: ['generate', 'export'], caseInsensitive: true]], null, false, null)

        when:
        String json = ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, [], declarations)
        ToolDescriptor.Described read = ToolDescriptor.read(CLASS, json.getBytes('US-ASCII'))

        then:
        json.contains('"options":[{"names":["--views"],"arity":"1","type":"string","choices":["gsp","json"],"caseInsensitive":true,"default":"gsp"},' +
                '{"names":["--format"],"arity":"1","type":"string","choices":["yaml","json"]},{"names":["--top"],"arity":"1","type":"integer","default":"30"}]')
        json.contains('"parameters":[{"label":"ACTION","arity":"0..1","type":"string","choices":["generate","export"],"caseInsensitive":true}]')
        read.declarations.options == declarations.options
        read.declarations.parameters == declarations.parameters

        and: 'a value is one of them as it is written, or in any case where they are taken so'
        ToolDescriptor.isChoice('json', ['gsp', 'json'], false)
        !ToolDescriptor.isChoice('JSON', ['gsp', 'json'], false)
        ToolDescriptor.isChoice('JSON', ['gsp', 'json'], true)
        !ToolDescriptor.isChoice('xml', ['gsp', 'json'], true)
    }

    def "no descriptor is written whose declarations do not fit in one, nor for declarations that break a rule"() {
        given:
        List<Map> options = (0..<32).collect { int index -> [names: ["--o${index}".toString()], arity: '1', description: 'é' * 512] as Map }

        expect:
        ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, [],
                new ToolDescriptor.Declarations(options, null, null, false, null)) == null
        ToolDescriptor.describe(CLASS, 'greet', 'Greets someone', 'application', true, [],
                new ToolDescriptor.Declarations(options.collect { it + [description: 'd' * 200] }, null, null, false, null)).length() <= ToolDescriptor.MAX_BYTES

        when:
        new ToolDescriptor.Declarations([[names: ['since'], arity: '1']], null, null, false, null)

        then:
        IllegalArgumentException refused = thrown()
        refused.message.startsWith('The declarations have an option, the 1st, that has a name that is neither a long name')
    }

    private static String refusal(String content) {
        try {
            ToolDescriptor.read(CLASS, content.getBytes('UTF-8'))
        } catch (ToolDescriptor.Refused refused) {
            assert refused.message ==~ /[\x20-\x7e]+/
            return refused.message
        }
        'was read'
    }
}

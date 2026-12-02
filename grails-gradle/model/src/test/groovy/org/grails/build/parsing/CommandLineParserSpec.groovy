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

package org.grails.build.parsing

import grails.util.Environment
import spock.lang.Shared
import spock.lang.Specification

/**
 * Tests for {@link CommandLineParser}
 */
class CommandLineParserSpec extends Specification {
    @Shared
    String originalGrailsEnv
    @Shared
    String originalGrailsEnvDefault

    def setup() {
        // set grails.env=development before each test
        System.setProperty(Environment.KEY, "development")
    }

    def setupSpec() {
        // save grails.env and grails.env.default keys before running this spec
        originalGrailsEnv = System.getProperty(Environment.KEY)
        originalGrailsEnvDefault = System.getProperty(Environment.DEFAULT)
    }

    def cleanupSpec() {
        // reset grails.env and grails.env.default keys after running this spec
        if (originalGrailsEnv != null) {
            System.setProperty(Environment.KEY, originalGrailsEnv)
        } else {
            System.clearProperty(Environment.KEY)
        }
        if (originalGrailsEnvDefault != null) {
            System.setProperty(Environment.DEFAULT, originalGrailsEnvDefault)
        } else {
            System.clearProperty(Environment.DEFAULT)
        }
    }

    void "Test parse string with command and args"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("run-app", "foo")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'development'
            cl.systemProperties.size() == 0
            cl.remainingArgs == ['foo']
    }

    void "Test parse basic command"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parse("run-app")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'development'
            cl.systemProperties.size() == 0
            cl.remainingArgs.size() == 0
    }

    void "Test parse command with environment"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parse("prod", "run-app")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 0
            cl.remainingArgs.size() == 0
    }

    void "Test parse command with environment and sys props"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parse("prod", "run-app", "-DmyProp=value")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 0
    }

    void "Test parse command with environment and sys props and arguments"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parse("prod", "run-app", "-DmyProp=value", "foo", "bar")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.remainingArgsString == "foo bar"
    }

    void "Test that options with spaces throw an exception"() {
        when:
               def parser = new CommandLineParser()
               def cl = parser.parse("prod", "run-app", "-DmyProp=value", "foo", "bar", "--dev mode")

        then:
            thrown ParseException
    }

    void "Test parse command with environment, sys props, arguments and undeclared options"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parse("prod", "run-app", "-DmyProp=value", "foo", "bar", "--dev-mode")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.hasOption('dev-mode')
            cl.optionValue('dev-mode') == true
    }

    void "Test parse command with environment, sys props, arguments and undeclared options with values"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parse("prod", "run-app", "-DmyProp=value", "foo", "bar", "--host=localhost")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.hasOption('host')
            cl.optionValue('host') == "localhost"
    }

    void "Test parse command with environment, sys props, arguments and undeclared options with values no equals"() {
        when:
        def parser = new CommandLineParser()
        def cl = parser.parse("prod", "run-app", "-DmyProp=value", "foo", "bar", "--host", "localhost")

        then:
        cl.commandName == 'run-app'
        cl.environment == 'production'
        cl.systemProperties.size() == 1
        cl.systemProperties['myProp'] == 'value'
        cl.remainingArgs.size() == 2
        cl.remainingArgs == ['foo', 'bar']
        cl.hasOption('host')
        cl.optionValue('host') == "localhost"
    }

    void "Test parse multiple flag values"() {
        when:
        def parser = new CommandLineParser()
        def cl = parser.parse("prod", "run-app", "--host", "localhost", "--port", "8081", "foo")

        then:
        cl.commandName == 'run-app'
        cl.environment == 'production'
        cl.remainingArgs.size() == 1
        cl.remainingArgs[0] == 'foo'
        cl.hasOption('host')
        cl.optionValue('host') == "localhost"
        cl.hasOption('port')
        cl.optionValue('port') == "8081"
        cl.lastOption().key == 'port'
        cl.lastOption().value == '8081'

    }

    void "Test parse command with environment, sys props with whitespaces, arguments and undeclared options with values"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parse("prod", "run-app", "\"-DmyProp=value with whitespace\"", "foo", "bar", "--host=localhost")

       then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value with whitespace'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.hasOption('host')
            cl.optionValue('host') == "localhost"
    }

    void "Test parse command with sys props with whitespaces in different order"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parse("\"-DmyProp=value with whitespace\"", "clean")

        then:
            cl.commandName == 'clean'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value with whitespace'
    }

    void "Test help message with declared options"() {
        when:
            def parser = new CommandLineParser()
            parser.addOption("interactive-mode", "Enabled interactive mode")
            parser.addOption("version", "Shows the vesrion")

        then:
            String ls = System.getProperty("line.separator")
            parser.optionsHelpMessage == "Available options:${ls} -interactive-mode        Enabled interactive mode${ls} -version                 Shows the vesrion${ls}"
    }

    // STRING tests

    void "Test parse string basic command"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("run-app")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'development'
            cl.systemProperties.size() == 0
            cl.remainingArgs.size() == 0
    }

    void "Test parse string command with environment"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("prod run-app")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 0
            cl.remainingArgs.size() == 0
    }

    void "Test parse string command with environment and sys props"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("prod run-app -DmyProp=value")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 0
    }

    void "Test parse string command with environment and sys props and arguments"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("prod run-app -DmyProp=value foo bar")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.remainingArgsString == "foo bar"
    }

    void "Test parse string command with environment, sys props, arguments and undeclared options"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("prod run-app -DmyProp=value foo bar --dev-mode")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.hasOption('dev-mode')
            cl.optionValue('dev-mode') == true
    }

    void "Test parse string command with environment, sys props, arguments and undeclared options with values"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("prod run-app -DmyProp=value foo bar --host=localhost")

        then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.hasOption('host')
            cl.optionValue('host') == "localhost"

    }
    
    void "Test parse string command with environment, sys props with whitespaces, arguments and undeclared options with values"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("prod run-app \"-DmyProp=value with whitespace\" foo bar --host=localhost")

       then:
            cl.commandName == 'run-app'
            cl.environment == 'production'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value with whitespace'
            cl.remainingArgs.size() == 2
            cl.remainingArgs == ['foo', 'bar']
            cl.hasOption('host')
            cl.optionValue('host') == "localhost"
    }

    void "Test parse string command with sys props with whitespaces in different order"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("\"-DmyProp=value with whitespace\" clean")

        then:
            cl.commandName == 'clean'
            cl.systemProperties.size() == 1
            cl.systemProperties['myProp'] == 'value with whitespace'
    }

    void "Test that parseString handles quoted arguments with double quotes"() {
       when:
            def parser = new CommandLineParser()
            def cl = parser.parseString('refresh-dependencies "file with spaces.xml" --include-sources')

        then:
            cl.commandName == 'refresh-dependencies'
            cl.systemProperties.size() == 0
            cl.remainingArgs.size() == 1
            cl.remainingArgs == ['file with spaces.xml']
    }

    void "Test that parseString handles quoted arguments with single quotes"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("refresh-dependencies 'file with spaces.xml' --include-sources")

        then:
            cl.commandName == 'refresh-dependencies'
            cl.systemProperties.size() == 0
            cl.remainingArgs.size() == 1
            cl.remainingArgs == ['file with spaces.xml']
            cl.hasOption('include-sources')
            cl.optionValue('include-sources') == true
    }

    void "Test that parseString handles quoted flags with single quotes"() {
        when:
        def parser = new CommandLineParser()
        def cl = parser.parseString("refresh-dependencies --include-sources 'file with spaces.xml'")

        then:
        cl.commandName == 'refresh-dependencies'
        cl.systemProperties.size() == 0
        cl.remainingArgs.size() == 0
        cl.hasOption('include-sources')
        cl.optionValue('include-sources') == 'file with spaces.xml'
    }


    void "Test that parseString with unbalanced double quotes throws ParseException"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parseString("refresh-dependencies 'file with spaces.xml --include-sources")

        then:
            thrown ParseException
    }

    void "Test that parseString with unbalanced single quotes throws ParseException"() {
        when:
            def parser = new CommandLineParser()
            def cl = parser.parseString('refresh-dependencies --include-sources "file with spaces.xml')

        then:
            thrown ParseException
    }

    void "An option value keeps every equals sign after the first, for #arguments"() {
        when:
        def parser = new CommandLineParser()
        parser.addOption('filter', 'A declared option')
        def cl = parser.parse(arguments as String[])

        then:
        cl.commandName == 'report'
        cl.optionValue(name) == value
        cl.remainingArgs == ['first']

        where:
        arguments                                    || name     | value
        ['report', '--filter=a=b', 'first']          || 'filter' | 'a=b'
        ['report', '--other=x=y=z', 'first']         || 'other'  | 'x=y=z'
        ['report', '--filter==b', 'first']           || 'filter' | '=b'
        ['report', '--filter=', 'first']             || 'filter' | ''
        ['report', 'first', '--filter=url=/a?b=c']   || 'filter' | 'url=/a?b=c'
    }

    void "parseString keeps every equals sign of a quoted option value"() {
        when:
        def cl = new CommandLineParser().parseString("report '--filter=a=b c' first")

        then:
        cl.optionValue('filter') == 'a=b c'
        cl.remainingArgs == ['first']
    }

    void "An argument of quotes or spaces alone is read without failing, for #arguments"() {
        when:
        def cl = new CommandLineParser().parse(arguments as String[])

        then:
        cl.commandName == 'report'
        cl.remainingArgs == remaining

        where:
        arguments                                      || remaining
        ['report', '"', 'first']                       || ['"', 'first']
        ['report', '""', 'first']                      || ['first']
        ['report', '"  "', 'first']                    || ['first']
        ['report', '   ', 'first']                     || ['first']
        ['report', '"two words"', 'first']             || ['two words', 'first']
    }

    void "An empty word after an option is its empty value, and the next word stays an argument, for #arguments"() {
        when:
        def cl = new CommandLineParser().parse(arguments as String[])

        then:
        cl.optionValue('other') == ''
        cl.remainingArgs == ['first']

        where:
        arguments << [['report', '--other', '', 'first'], ['report', '--other', '""', 'first'], ['report', '--other', '  ', 'first']]
    }

    void 'translateCommandline returns no tokens for a null or empty string'() {
        expect:
        CommandLineParser.translateCommandline(null).length == 0
        CommandLineParser.translateCommandline('').length == 0
    }

    void 'translateCommandline keeps empty quoted tokens and collapses repeated spaces'() {
        expect:
        CommandLineParser.translateCommandline('a   b') == ['a', 'b'] as String[]
        CommandLineParser.translateCommandline("a '' b") == ['a', '', 'b'] as String[]
        CommandLineParser.translateCommandline('a "x y" b') == ['a', 'x y', 'b'] as String[]
        CommandLineParser.translateCommandline("""a "it's" b""") == ['a', "it's", 'b'] as String[]
    }

    void 'the most recently created command line is the current one'() {
        when:
        CommandLine parsed = new CommandLineParser().parse('run-app')

        then:
        CommandLineParser.currentCommandLine.is(parsed)
    }

    void 'parseString with a command name treats every token as an argument'() {
        when:
        CommandLine commandLine = new CommandLineParser().parseString('run-app', 'dev --flag value')

        then:
        commandLine.commandName == 'run-app'
        commandLine.remainingArgs == ['dev']
        commandLine.optionValue('flag') == 'value'
    }

    void 'declared options are recognised with and without a value'() {
        given:
        CommandLineParser parser = new CommandLineParser()
        parser.addOption('verbose', 'Verbose output')
        parser.addOption('level', 'The level')

        when:
        CommandLine commandLine = parser.parse('run-app', '--verbose', '-level=3')

        then:
        commandLine.hasOption('verbose')
        commandLine.optionValue('verbose') == true
        commandLine.optionValue('level') == '3'
        commandLine.undeclaredOptions.isEmpty()
    }

    void 'a bare dash and null or blank arguments are ignored'() {
        when:
        CommandLine commandLine = new CommandLineParser().parse([null, '  ', '-', 'run-app', '', 'arg'] as String[])

        then:
        commandLine.commandName == 'run-app'
        commandLine.remainingArgs == ['arg']
        commandLine.undeclaredOptions.isEmpty()
    }

    void 'surrounding double quotes are removed from an argument'() {
        when:
        CommandLine commandLine = new CommandLineParser().parse('run-app', '"quoted"')

        then:
        commandLine.remainingArgs == ['quoted']
    }

    void 'environment shortcuts only apply to the first argument position'() {
        when:
        CommandLine commandLine = new CommandLineParser().parse('prod', 'run-app', 'dev')

        then:
        commandLine.environment == 'production'
        commandLine.commandName == 'run-app'
        commandLine.remainingArgs == ['dev']
    }

    void 'an option name containing a space is rejected whether or not it has a value'() {
        when:
        new CommandLineParser().parse('run-app', '-bad name=value')

        then:
        thrown(ParseException)
    }

    void 'ParseException keeps its message or cause'() {
        given:
        Throwable cause = new IllegalStateException('boom')

        expect:
        new ParseException('msg').message == 'msg'
        new ParseException(cause).cause.is(cause)
    }
}

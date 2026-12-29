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
package org.apache.grails.core.cli.compiler

import org.codehaus.groovy.control.Phases
import org.codehaus.groovy.control.messages.WarningMessage

import org.apache.grails.core.cli.ApplicationTool
import org.apache.grails.core.cli.GrailsTool
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * What a property of a tool is once an instance of the tool is made, as the compiler reads it from the code
 * that runs then: the field initializers, the initializer blocks and the constructors, with the methods they
 * call. A value is recorded only when that code leaves it a constant on every way it can go, and nothing that
 * is not read and can reach the tool runs after it; otherwise the name is not recorded, and a
 * {@code startsApplication} or {@code readsInput} that cannot be read is an error.
 */
class ConstructionReaderSpec extends Specification {

    private static final String APPLICATION = 'org.apache.grails.core.cli.ApplicationTool'
    private static final String HANDLE = 'boolean handle(org.apache.grails.core.cli.ExecutionContext executionContext) { true }'

    private static final String STARTS_NOT_READ = 'startsApplication of TailCommand has to be the constant true or false, ' +
            'where it is declared or in every constructor: the build reads it without running the tool.'

    @TempDir
    File dir

    private int compilations

    @Unroll
    def "startsApplication of ApplicationTool, which the tool does not declare, is read from what its code does with it: #how"() {
        when:
        ToolCompilation compiled = compile('TailCommand', """
class TailCommand ${declaration} {
    ${members}
    ${HANDLE}
}
${others}
""")

        then:
        compiled.errors == errors
        compiled.descriptor('example.TailCommand')?.startsApplication == starts
        starts == null || madeStartsApplication(compiled, 'example.TailCommand') == starts

        where:
        how                                                                  | declaration                              | others                                                                         | members                                                                                 || errors            | starts
        'a trait of it sets it by a name worked out, in a method that runs later' | "implements Configuring, ${APPLICATION}" | "trait Configuring { void configure() { setProperty('startsApplication', false) } }" | ''                                                                         || []                | true
        'a trait of it sets it in a method that runs later'                  | "implements Configuring, ${APPLICATION}" | 'trait Configuring { void configure() { startsApplication = false } }'         | ''                                                                                      || []                | true
        'a trait of it sets it when it gives its fields their values'        | "implements Quiet, ${APPLICATION}"       | 'trait Quiet {\nboolean quiet = quieten()\nboolean quieten() { startsApplication = false; true }\n}' | ''                                               || [STARTS_NOT_READ] | null
        'its constructor sets it by a name worked out'                       | "implements ${APPLICATION}"              | ''                                                                             | "TailCommand() { this.\"\${'starts' + 'Application'}\" = false }"                       || [STARTS_NOT_READ] | null
        'it has a field of that name, which its constructor sets'            | "implements ${APPLICATION}"              | ''                                                                             | 'private boolean startsApplication\nTailCommand() { startsApplication = false }'        || []                | true
        'it has a field of that name, which its constructor sets without the setter' | "implements ${APPLICATION}"      | ''                                                                             | 'private boolean startsApplication\nTailCommand() { this.@startsApplication = false }'  || []                | true
        'it has a field of that name with a value, which its constructor sets again' | "implements ${APPLICATION}"      | ''                                                                             | 'private boolean startsApplication = false\nTailCommand() { startsApplication = false }' || []               | true
        'it extends a class that has it, has a trait with fields, and sets it in its constructor' | 'extends FileCommand implements Skipping' | "trait Skipping { boolean skipBootstrap = true }\nabstract class FileCommand implements ${APPLICATION}, Skipping { }" | 'TailCommand() { startsApplication = false }' || [] | false
    }

    @Unroll
    def "readsInput of GrailsTool is not a field of the same name that the tool declares and sets: #how"() {
        when:
        ToolCompilation compiled = compile('ImportTool', """
class ImportTool implements ${APPLICATION} {
    String description = 'Imports'
    private boolean readsInput
    ImportTool() { ${statement} }
    ${HANDLE}
}
""")

        then: 'the tool does not read what is typed, as it says when it is made'
        compiled.errors.isEmpty()
        !compiled.descriptor('example.ImportTool').containsKey('readsInput')
        !madeReadsInput(compiled, 'example.ImportTool')

        where:
        how                       | statement
        'with its name'           | 'readsInput = true'
        'without the setter'      | 'this.@readsInput = true'
    }

    // compiles the source to classes, in a directory of its own
    private ToolCompilation compile(String className, String source, List<File> classpath = []) {
        compilations++
        ToolCompilation.compile(new File(dir, "${compilations}"), "src/cli/groovy/example/${className}.groovy", source, classpath,
                WarningMessage.LIKELY_ERRORS, Phases.ALL)
    }

    private static boolean madeStartsApplication(ToolCompilation compiled, String className) {
        withMade(compiled, className) { GrailsTool tool -> ((ApplicationTool) tool).startsApplication }
    }

    private static boolean madeReadsInput(ToolCompilation compiled, String className) {
        withMade(compiled, className) { GrailsTool tool -> tool.readsInput }
    }

    private static <T> T withMade(ToolCompilation compiled, String className, Closure<T> reading) {
        new URLClassLoader([compiled.classes.toURI().toURL()] as URL[], GrailsTool.classLoader).withCloseable { URLClassLoader loader ->
            reading.call((GrailsTool) loader.loadClass(className).getDeclaredConstructor().newInstance())
        }
    }
}

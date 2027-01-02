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
package scaffolding

import spock.lang.Specification
import spock.lang.TempDir

import grails.dev.commands.ExecutionContext
import org.grails.build.parsing.CommandLineParser

class GenerateControllerCommandSpec extends Specification {

    @TempDir File projectDir

    def "delegated generate-controller preserves customized sources with force=false"() {
        given:
        def domain = new File(projectDir, 'grails-app/domain/example/Book.groovy')
        domain.parentFile.mkdirs()
        domain.text = 'package example\nclass Book {}'
        def destinations = [
            'grails-app/controllers/example/BookController.groovy',
            'grails-app/services/example/BookService.groovy',
            'src/test/groovy/example/BookControllerSpec.groovy',
            'src/test/groovy/example/BookServiceSpec.groovy'
        ].collect { new File(projectDir, it) }
        destinations.each { file ->
            file.parentFile.mkdirs()
            file.text = "// customized ${file.name}"
        }
        def parser = new CommandLineParser()
        def binding = new Binding([
            commandLine: parser.parseString('run-command generate-controller example.Book --force=false'),
            description: { String name, Closure details -> },
            console: [error: { String message, Throwable cause -> throw cause }],
            gradle: [runCommand: { String property ->
                def cli = parser.parseString(property.substring('-Pargs='.length()))
                assert cli.commandName == 'generate-controller'
                new GenerateControllerCommand().handle(new ExecutionContext(cli, projectDir))
            }]
        ])

        expect:
        new GroovyShell(binding).evaluate(getClass().getResource('/run-command.groovy').toURI())
        destinations.every { it.text == "// customized ${it.name}" }
    }
}

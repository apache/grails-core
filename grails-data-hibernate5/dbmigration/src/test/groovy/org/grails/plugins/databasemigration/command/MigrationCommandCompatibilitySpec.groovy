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
package org.grails.plugins.databasemigration.command

import spock.lang.Specification

import grails.dev.commands.ExecutionContext
import org.grails.build.parsing.CommandLineParser
import org.grails.cli.GrailsCli
import org.grails.config.CodeGenConfig
import org.grails.plugins.databasemigration.DatabaseMigrationException

class MigrationCommandCompatibilitySpec extends Specification {

    void "7.0.18 command #type dispatches to its handle method with the selected datasource"() {
        given:
        def loader = new GroovyClassLoader(getClass().classLoader)
        String name = "${getClass().packageName}.$type"
        def bytes = getClass().getResource("/legacy/${name.replace('.', '/')}.class").bytes
        def command = loader.defineClass(name, bytes).getDeclaredConstructor().newInstance()
        def line = new CommandLineParser().parseString('command --dataSource=reports')
        def context = script ? new GrailsCli.ExecutionContextImpl(new CodeGenConfig()) : new ExecutionContext()
        context.commandLine = line

        when:
        command.handle(context)

        then: 'the old command body rejects the missing positional argument after option initialization'
        def e = thrown(DatabaseMigrationException)
        e.message.endsWith(expected)
        command.dataSource == 'reports'

        cleanup:
        loader.close()

        where:
        type                             | script | expected
        'DbmCreateChangelog'             | true   | 'requires a filename'
        'DbmPreviousChangesetSqlCommand' | false  | 'requires a change set number argument'
    }
}

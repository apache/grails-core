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

import org.grails.plugins.databasemigration.DatabaseMigrationException

class DbmCreateChangelogSpec extends ScriptDatabaseMigrationCommandSpec {

    @Override
    protected Class<ScriptDatabaseMigrationCommand> getCommandClass() {
        DbmCreateChangelog
    }

    def "an empty dataSource is rejected before creating the changelog"() {
        when:
            command.handle(getExecutionContext('changes.xml', '--dataSource='))

        then:
            def error = thrown(DatabaseMigrationException)
            error.message.contains('--dataSource')
            !new File(changeLogLocation, 'changes.xml').exists()
    }

    def "only bare add includes the child changelog"() {
        given:
            def main = new File(changeLogLocation, 'changelog.groovy')
            def original = 'databaseChangeLog = {\n}\n'
            main.text = original
            def child = new File(changeLogLocation, 'changes.xml')

        when:
            command.handle(getExecutionContext(child.name, '--add='))

        then:
            def error = thrown(DatabaseMigrationException)
            error.message.contains('--add')
            !child.exists()
            main.text == original

        when:
            command.handle(getExecutionContext(child.name))

        then:
            child.isFile()
            main.text == original

        when:
            command.handle(getExecutionContext('included.xml', '--add'))

        then:
            new File(changeLogLocation, 'included.xml').isFile()
            main.text.contains("include file: 'included.xml'")
    }

    def "a named dataSource uses its own changelog location"() {
        given:
            def namedLocation = new File(changeLogLocation, 'reporting')
            config.mergeMap(['grails.plugin.databasemigration.reporting.changelogLocation': namedLocation.canonicalPath], true)

        when:
            command.handle(getExecutionContext('changes.xml', '--dataSource=reporting'))

        then:
            new File(namedLocation, 'changes.xml').exists()
            !new File(changeLogLocation, 'changes.xml').exists()
    }

    def "bare force replaces an existing changelog but empty force preserves its bytes"() {
        given:
            def file = new File(changeLogLocation, 'changes.xml')
            def original = '<databaseChangeLog><!-- existing migrations --></databaseChangeLog>'.bytes
            file.bytes = original

        when:
            command.handle(getExecutionContext(file.name, '--force='))

        then:
            def error = thrown(DatabaseMigrationException)
            error.message.contains('--force')
            file.bytes == original

        when:
            command.handle(getExecutionContext(file.name, '--force'))

        then:
            file.text.contains('databaseChangeLog')
            file.bytes != original
    }
}

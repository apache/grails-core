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
package grails.plugin.hibernate.commands

import spock.lang.Specification
import spock.lang.TempDir

import grails.dev.commands.ExecutionContext
import grails.orm.bootstrap.Book
import grails.orm.bootstrap.HibernateDatastoreSpringInitializer
import grails.orm.bootstrap.Person
import org.grails.build.parsing.CommandLineParser

class SchemaExportCommandSpec extends Specification {

    @TempDir File directory

    void 'empty datasource leaves existing DDL untouched'() {
        given:
        def file = new File(directory, 'schema.sql')
        byte[] original = [0, 13, 10, -1]
        file.bytes = original
        def line = new CommandLineParser().parse('schema-export', file.path, '--datasource=')

        when:
        new SchemaExportCommand().handle(new ExecutionContext(line))

        then:
        def e = thrown(IllegalArgumentException)
        e.message == 'The --datasource option must not be empty'
        file.bytes == original
    }

    void 'omitted and named datasources generate DDL for their own entities'() {
        given:
        def context = new HibernateDatastoreSpringInitializer([
                'dataSource.url': 'jdbc:h2:mem:schemaExportDefault',
                'dataSources.books.url': 'jdbc:h2:mem:schemaExportBooks',
                'dataSources.moreBooks.url': 'jdbc:h2:mem:schemaExportMoreBooks'
        ], Person, Book).configure()
        def command = new SchemaExportCommand(applicationContext: context)
        def parser = new CommandLineParser()
        def defaultFile = new File(directory, 'default.sql')
        def booksFile = new File(directory, 'books.sql')

        expect:
        command.handle(new ExecutionContext(parser.parse('schema-export', defaultFile.path)))
        defaultFile.text.contains('create table person ')
        !defaultFile.text.contains('create table book ')
        command.handle(new ExecutionContext(parser.parse('schema-export', booksFile.path, '--datasource=books')))
        booksFile.text.contains('create table book ')
        !booksFile.text.contains('create table person ')

        cleanup:
        context?.close()
    }
}

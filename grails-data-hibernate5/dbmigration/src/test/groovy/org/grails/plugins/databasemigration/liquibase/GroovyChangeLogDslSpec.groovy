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
package org.grails.plugins.databasemigration.liquibase

import liquibase.changelog.ChangeLogParameters
import liquibase.exception.ChangeLogParseException
import liquibase.parser.core.ParsedNode
import liquibase.resource.InputStreamList
import liquibase.resource.ResourceAccessor
import spock.lang.Specification

import org.springframework.context.ApplicationContext
import org.springframework.context.support.GenericApplicationContext

import grails.config.ConfigMap
import org.apache.grails.core.testing.support.ConstructedThrowables
import org.grails.config.PropertySourcesConfig
import org.grails.plugins.databasemigration.DatabaseMigrationException

import static org.grails.plugins.databasemigration.PluginConstants.DATA_SOURCE_NAME_KEY

/**
 * What the Groovy change log DSL builds from each construct a change log can use, and that building it
 * does not go through a missing method or missing property exception for each element.
 */
class GroovyChangeLogDslSpec extends Specification {

    GroovyChangeLogParser parser = new GroovyChangeLogParser()

    ApplicationContext applicationContext = new GenericApplicationContext()

    void setup() {
        applicationContext.refresh()
        parser.applicationContext = applicationContext
        parser.config = config([:])
    }

    void cleanup() {
        applicationContext.close()
    }

    void 'nested elements with attributes, values and closures become nested nodes'() {
        expect:
        render(parse('''
databaseChangeLog = {
    changeSet(author: 'a', id: '1') {
        comment 'creates a table'
        createTable(tableName: 'book', remarks: 'books') {
            column(name: 'id', type: 'BIGINT', autoIncrement: true) {
                constraints(nullable: false, primaryKey: true)
            }
            column(name: 'title', type: 'VARCHAR(255)')
        }
        sql 'update book set title = null where 1 = 0'
        update(tableName: 'book') {
            column(name: 'title', value: 'x')
            where 'id = 1'
        }
        rollback {
            dropTable(tableName: 'book')
        }
    }
    changeSet(author: 'a', id: '2', context: 'test', 'a value')
    property(name: 'p', value: 'v')
    include file: 'other.groovy', relativeToChangelogFile: true
    includeAll path: 'more/'
}
''')) == '''databaseChangeLog
  changeSet
    author = a
    id = 1
    comment = creates a table
    createTable
      tableName = book
      remarks = books
      column
        name = id
        type = BIGINT
        autoIncrement = true
        constraints
          nullable = false
          primaryKey = true
      column
        name = title
        type = VARCHAR(255)
    sql = update book set title = null where 1 = 0
    update
      tableName = book
      column
        name = title
        value = x
      where = id = 1
    rollback
      dropTable
        tableName = book
  changeSet = a value
    author = a
    id = 2
    context = test
  property
    name = p
    value = v
  include
    file = other.groovy
    relativeToChangelogFile = true
  includeAll
    path = more/'''
    }

    void 'variables of the change log properties are read at any depth'() {
        given:
        parser.config = config([authorName: 'Ann', tableName: 'book'])

        expect:
        render(parse('''
databaseChangeLog = {
    changeSet(author: authorName, id: '1') {
        createTable(tableName: tableName) {
            column(name: 'id', type: 'BIGINT') {
                constraints(primaryKeyName: "pk_${tableName}")
            }
        }
    }
}
''', new ChangeLogParameters())) == '''databaseChangeLog
  changeSet
    author = Ann
    id = 1
    createTable
      tableName = book
      column
        name = id
        type = BIGINT
        constraints
          primaryKeyName = pk_book'''
    }

    void 'methods and variables of the change log script are used before elements of the change log'() {
        expect:
        render(parse('''
String prefixed(String name) {
    'app_' + name
}
columnNames = ['a', 'b']

databaseChangeLog = {
    changeSet(author: 'a', id: '1') {
        createTable(tableName: prefixed('book')) {
            def idColumn = {
                column(name: prefixed('id'), type: 'BIGINT')
            }
            idColumn()
            columnNames.each { String name ->
                column(name: name, type: sprintf('VARCHAR(%d)', 10))
            }
        }
    }
}
''')) == '''databaseChangeLog
  changeSet
    author = a
    id = 1
    createTable
      tableName = app_book
      column
        name = app_id
        type = BIGINT
      column
        name = a
        type = VARCHAR(10)
      column
        name = b
        type = VARCHAR(10)'''
    }

    void 'methods and closures of the change log script can build elements of the change log'() {
        expect:
        render(parse('''
void auditColumns() {
    column(name: 'created', type: 'TIMESTAMP')
}
versionColumn = { column(name: 'version', type: 'BIGINT') }

databaseChangeLog = {
    changeSet(author: 'a', id: '1') {
        createTable(tableName: 'book') {
            auditColumns()
            versionColumn()
        }
    }
}
''')) == '''databaseChangeLog
  changeSet
    author = a
    id = 1
    createTable
      tableName = book
      column
        name = created
        type = TIMESTAMP
      column
        name = version
        type = BIGINT'''
    }

    void 'a change log is built as a plain script when the class loader it is compiled with cannot see the plugin'() {
        given:
        ClassLoader previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = new ClassLoader(previous) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name == DatabaseChangeLogScript.name) {
                    throw new ClassNotFoundException(name)
                }
                super.loadClass(name, resolve)
            }
        }

        when:
        String built = null
        ConstructedThrowables constructed = ConstructedThrowables.during {
            built = render(parse('''
databaseChangeLog = {
    changeSet(author: 'a', id: '1') {
        createTable(tableName: 'book') {
            column(name: 'id', type: 'BIGINT')
        }
    }
}
'''))
        }

        then: 'the elements reach the builder through the missing method handling of a plain script'
        constructed.count(MissingPropertyException) > 0

        and:
        built == '''databaseChangeLog
  changeSet
    author = a
    id = 1
    createTable
      tableName = book
      column
        name = id
        type = BIGINT'''

        cleanup:
        Thread.currentThread().contextClassLoader = previous
    }

    void 'the data source name and application context are given to Groovy changes and preconditions'() {
        given:
        ChangeLogParameters parameters = new ChangeLogParameters()
        parameters.set(DATA_SOURCE_NAME_KEY, 'dataSource_other')

        when:
        ParsedNode root = parse('''
databaseChangeLog = {
    preConditions(onFail: 'MARK_RAN') {
        grailsPrecondition {
            check { true }
        }
    }
    changeSet(author: 'a', id: '1') {
        grailsChange {
            init { }
            validate { }
            change { }
            rollback { }
            confirm 'done'
            checkSum 'sum'
        }
    }
}
''', parameters)

        then:
        render(root) == '''databaseChangeLog
  preConditions
    onFail = MARK_RAN
    grailsPrecondition
      applicationContext = <ApplicationContext>
      dataSourceName = dataSource_other
      check = <Closure>
  changeSet
    author = a
    id = 1
    grailsChange
      applicationContext = <ApplicationContext>
      dataSourceName = dataSource_other
      init = <Closure>
      validate = <Closure>
      change = <Closure>
      rollback = <Closure>
      confirm = done
      checksum = sum'''
        root.getChild(null, 'preConditions').getChild(null, 'grailsPrecondition').getChildValue(null, 'applicationContext').is(applicationContext)
    }

    void 'an unknown method in a Groovy change is reported'() {
        when:
        parse('''
databaseChangeLog = {
    changeSet(author: 'a', id: '1') {
        grailsChange {
            unknown { }
        }
    }
}
''')

        then:
        ChangeLogParseException e = thrown()
        e.cause instanceof DatabaseMigrationException
        e.cause.message == 'Unknown method name: unknown'
    }

    void 'an unknown method called outside the change log is reported as missing'() {
        when:
        parse('''
notAnElement()
databaseChangeLog = { }
''')

        then:
        ChangeLogParseException e = thrown()
        e.cause instanceof MissingMethodException
        ((MissingMethodException) e.cause).method == 'notAnElement'
    }

    void 'an unknown variable in the change log is reported as missing'() {
        when:
        parse('''
databaseChangeLog = {
    changeSet(author: notAVariable, id: '1')
}
''')

        then:
        ChangeLogParseException e = thrown()
        e.cause instanceof MissingPropertyException
        ((MissingPropertyException) e.cause).property == 'notAVariable'
    }

    void 'building the change log throws no exception for each element'() {
        given: 'a change log of a hundred change sets'
        String changeLog = 'databaseChangeLog = {\n' + (1..100).collect { int i ->
            """
    changeSet(author: 'a', id: '${i}') {
        createTable(tableName: 't${i}') {
            column(name: 'id', type: 'BIGINT') {
                constraints(nullable: false, primaryKey: true)
            }
            column(name: 'name', type: 'VARCHAR(255)')
        }
    }
"""
        }.join('') + '}\n'

        when:
        ParsedNode root = null
        ConstructedThrowables constructed = ConstructedThrowables.during {
            root = parse(changeLog)
        }

        then:
        root.children.size() == 100
        constructed.count(MissingMethodException) == 0
        constructed.count(MissingPropertyException) == 0

        and: 'the script is created with its binding'
        constructed.count(NoSuchMethodException) == 0

        and: 'the script is read without linking a dynamic call to its class'
        constructed.count(IncompatibleClassChangeError) == 0
    }

    private ParsedNode parse(String changeLogText, ChangeLogParameters parameters = new ChangeLogParameters()) {
        ResourceAccessor resourceAccessor = Stub() {
            openStreams(null, 'changelog.groovy') >> new InputStreamList(new URI('file:changelog.groovy'), new ByteArrayInputStream(changeLogText.getBytes('UTF-8')))
        }
        parser.parseToNode('changelog.groovy', parameters, resourceAccessor)
    }

    private static ConfigMap config(Map<String, Object> changelogProperties) {
        new PropertySourcesConfig([changelogProperties: changelogProperties])
    }

    private static String render(ParsedNode node, String indent = '') {
        String value = ''
        if (node.value != null) {
            value = ' = ' + describe(node.value)
        }
        ([indent + node.name + value] + node.children.collect { ParsedNode child -> render(child, indent + '  ') }).join('\n')
    }

    private static String describe(Object value) {
        if (value instanceof Closure) {
            return '<Closure>'
        }
        if (value instanceof ApplicationContext) {
            return '<ApplicationContext>'
        }
        value.toString()
    }
}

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
package org.grails.plugins.databasemigration

import javax.sql.DataSource

import groovy.sql.Sql
import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.ActiveProfiles

import grails.testing.mixin.integration.Integration
import org.grails.plugins.databasemigration.liquibase.BackgroundChangeLog

/**
 * An application that updates its databases on start with {@code parseChangeLogsInBackground} parses the change logs
 * of each data source on a thread of its own, from when GORM has created the datastore, and updates each database with
 * them as it does without the setting.
 */
@Integration
@ActiveProfiles('background-parsing')
class AutoRunWithBackgroundParsingSpec extends Specification {

    @Autowired
    DataSource dataSource

    @Autowired
    DataSource dataSource_second

    @AutoCleanup
    Sql sql

    @AutoCleanup
    Sql secondSql

    def setup() {
        sql = new Sql(dataSource)
        secondSql = new Sql(dataSource_second)
    }

    def 'runs the change sets of change logs parsed in the background'() {
        expect: 'the change logs of each data source were parsed once, on a thread of their own'
        ChangeLogReads.threads.sort() == ['dataSource', 'dataSource_second'].collect { BackgroundChangeLog.THREAD_NAME_PREFIX + it }

        and: 'the change sets of the context ran on the default data source'
        sql.rows('SELECT id FROM databasechangelog').collect { it.id } as Set == ['1', '2', '3', '5'] as Set
        sql.rows('SELECT name FROM author').collect { it.name } == ['Amelia']

        and: 'every change set ran on the other one'
        secondSql.rows('SELECT id FROM databasechangelog').collect { it.id } as Set == ['second-1', 'second-2', 'second-3'] as Set
    }
}

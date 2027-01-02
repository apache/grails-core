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
package org.grails.datastore.gorm.neo4j.boot.jdbc

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Uses JDBC, and has GORM for Neo4j on its classpath without using it: there is no entity in its package.
 */
@SpringBootApplication
class JdbcApplication {
}

@Service
class JdbcRowWriter {

    final JdbcTemplate jdbc

    JdbcRowWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc
    }

    void createTable() {
        jdbc.execute('create table written_row (name varchar(20))')
    }

    @Transactional
    void insertThenFail() {
        jdbc.update("insert into written_row (name) values ('written')")
        throw new IllegalStateException('the insert is rolled back only by a JDBC transaction')
    }

    int countRows() {
        jdbc.queryForObject('select count(*) from written_row', Integer)
    }
}

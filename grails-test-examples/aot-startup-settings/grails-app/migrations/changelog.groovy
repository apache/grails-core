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

databaseChangeLog = {
    changeSet(author: 'aot-startup-settings', id: 'create-book') {
        createTable(tableName: 'book') {
            column(name: 'id', type: 'BIGINT', autoIncrement: true) {
                constraints(primaryKey: true, nullable: false)
            }
            column(name: 'version', type: 'BIGINT') {
                constraints(nullable: false)
            }
            column(name: 'title', type: 'VARCHAR(255)') {
                constraints(nullable: false)
            }
        }
    }
    changeSet(author: 'aot-startup-settings', id: 'seed-book') {
        insert(tableName: 'book') {
            column(name: 'version', valueNumeric: 0)
            column(name: 'title', value: 'Seeded by the change log')
        }
    }
}

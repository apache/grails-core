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
package org.grails.orm.hibernate

import grails.gorm.annotation.Entity
import grails.gorm.tests.EnumSizedKind
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.spock.Testcontainers
import spock.lang.Issue
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification

/**
 * What the length of an enum column does in a schema that Hibernate manages, on PostgreSQL, where the column is a
 * {@code VARCHAR}: an enum that has only an {@code inList} gets no length from the names of its constants, and the schema
 * update of an application that gives its enum a {@code maxSize} afterwards is applied to the column it created before.
 */
@Issue('https://github.com/apache/grails-core/issues/14505')
@Testcontainers
@Requires({ HibernateGormDatastoreSpec.isDockerAvailable() })
class EnumMaxSizeSchemaSpec extends Specification {

    @Shared PostgreSQLContainer postgres = new PostgreSQLContainer('postgres:16')

    private HibernateDatastore datastoreFor(String hbm2ddl, Class... classes) {
        new HibernateDatastore([
                'dataSource.url'            : postgres.jdbcUrl,
                'dataSource.driverClassName': postgres.driverClassName,
                'dataSource.username'       : postgres.username,
                'dataSource.password'       : postgres.password,
                'dataSource.dbCreate'       : hbm2ddl,
                'hibernate.hbm2ddl.auto'    : hbm2ddl
        ], classes)
    }

    private static Integer lengthOf(HibernateDatastore datastore, String table) {
        Integer length = null
        datastore.sessionFactory.openSession().withCloseable { session ->
            session.doWork { conn ->
                def rs = conn.createStatement().executeQuery(
                        "select character_maximum_length from information_schema.columns " +
                        "where lower(table_name) = '${table}' and lower(column_name) = 'kind'")
                if (rs.next()) {
                    length = (Integer) rs.getObject(1)
                }
            }
        }
        length
    }

    void "an enum that has only an inList is as long as the default column, and its constant names do not set the length"() {
        when:
        HibernateDatastore created = datastoreFor('create', EnumOnlyInList)
        Integer length = lengthOf(created, 'enum_only_in_list')
        created.close()

        then:
        length == 255
    }

    void "the schema update gives the existing enum column the length of the maxSize the enum has now"() {
        given: 'the column was created before the enum had a maxSize'
        HibernateDatastore created = datastoreFor('create', EnumUpdateWithoutMaxSize)
        Integer before = lengthOf(created, 'enum_update_thing')
        created.close()

        when: 'the application starts with the maxSize and hbm2ddl.auto: update'
        HibernateDatastore updated = datastoreFor('update', EnumUpdateWithMaxSize)
        Integer after = lengthOf(updated, 'enum_update_thing')
        updated.close()

        then:
        before == 255
        after == 20
    }
}

@Entity
class EnumOnlyInList {
    EnumSizedKind kind

    static constraints = {
        kind inList: [EnumSizedKind.ONE]
    }
}

@Entity
class EnumUpdateWithoutMaxSize {
    EnumSizedKind kind

    static mapping = {
        table 'enum_update_thing'
    }
}

@Entity
class EnumUpdateWithMaxSize {
    EnumSizedKind kind

    static constraints = {
        kind maxSize: 20
    }

    static mapping = {
        table 'enum_update_thing'
    }
}

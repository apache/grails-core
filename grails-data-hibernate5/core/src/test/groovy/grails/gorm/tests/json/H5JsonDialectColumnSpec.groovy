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
package grails.gorm.tests.json

import java.sql.Connection
import java.sql.ResultSet

import groovy.json.JsonSlurper
import org.hibernate.Session
import org.hibernate.dialect.DB2Dialect
import org.hibernate.dialect.H2Dialect
import org.hibernate.dialect.HSQLDialect
import org.hibernate.dialect.Oracle12cDialect
import org.hibernate.dialect.SQLServer2012Dialect
import org.hibernate.jdbc.Work
import spock.lang.Issue
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore

/**
 * On a database with no JSON type of its own a JSON value is stored as text in the character large object type
 * of the dialect, sized to 1 GiB where the dialect sizes it. Each row creates the schema with the dialect of such
 * a database, on H2 in the compatibility mode of that database, and reads a value back; the type H2 reports is the
 * one it gives the type the dialect wrote.
 */
@Issue('https://github.com/apache/grails-core/issues/14594')
class H5JsonDialectColumnSpec extends Specification {

    void "with #dialect.simpleName a JSON value is stored in a #ddl column and reads back"() {
        given:
        HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url'        : "jdbc:h2:mem:h5JsonDialect${dialect.simpleName}${mode};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dialect'    : dialect.name,
                'dataSource.dbCreate'   : 'create-drop',
                'hibernate.hbm2ddl.auto': 'create',
        ]), H5JsonDialectThing)

        when:
        Long id = H5JsonDialectThing.withNewTransaction {
            new H5JsonDialectThing(attributes: [color: 'red', list: [1, 2]], raw: '{"a":1}').save(flush: true, failOnError: true).id
        }
        H5JsonDialectThing loaded = H5JsonDialectThing.withNewSession { H5JsonDialectThing.get(id) }
        H5JsonDialectThing.withNewTransaction {
            H5JsonDialectThing.get(id).attributes.list << 3
        }

        then:
        columnTypeOf('ATTRIBUTES') == columnType
        columnTypeOf('RAW') == columnType
        loaded.attributes == [color: 'red', list: [1, 2]]
        new JsonSlurper().parseText(loaded.raw) == [a: 1]
        H5JsonDialectThing.withNewSession { H5JsonDialectThing.get(id) }.attributes.list == [1, 2, 3]

        cleanup:
        datastore?.close()

        where:
        dialect              | mode                || ddl                | columnType
        H2Dialect            | ''                  || 'json'             | 'JSON 1000000000'
        Oracle12cDialect     | ';MODE=Oracle'      || 'clob'             | 'CHARACTER LARGE OBJECT 9223372036854775807'
        DB2Dialect           | ';MODE=DB2'         || 'clob(1073741824)' | 'CHARACTER LARGE OBJECT 1073741824'
        HSQLDialect          | ';MODE=HSQLDB'      || 'longvarchar'      | 'CHARACTER VARYING 1000000000'
        SQLServer2012Dialect | ';MODE=MSSQLServer' || 'varchar(MAX)'     | 'CHARACTER VARYING 1000000000'
    }

    void "with #dialect.simpleName a criterion on a path into a JSON value fails and names the databases that support one"() {
        given:
        HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url'        : "jdbc:h2:mem:h5JsonDialectPath${dialect.simpleName}${mode};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dialect'    : dialect.name,
                'dataSource.dbCreate'   : 'create-drop',
                'hibernate.hbm2ddl.auto': 'create',
        ]), H5JsonDialectThing)

        when:
        H5JsonDialectThing.withNewSession {
            H5JsonDialectThing.createCriteria().list { eq('attributes.color', 'red') }
        }

        then:
        Exception e = thrown()
        H5JsonPathCriteriaSpec.messages(e).any {
            it.contains("A criterion on the path [attributes.color] into a property stored as JSON is not supported with the dialect [${dialect.name}]") &&
                    it.contains('PostgreSQL, MySQL, MariaDB, H2, Oracle and SQL Server')
        }

        and: 'a criterion on the whole property is not one on a path'
        H5JsonDialectThing.withNewSession {
            H5JsonDialectThing.createCriteria().list { isNotNull('attributes') }
        } == []

        cleanup:
        datastore?.close()

        where:
        dialect     | mode
        DB2Dialect  | ';MODE=DB2'
        HSQLDialect | ';MODE=HSQLDB'
    }

    private String columnTypeOf(String column) {
        String type = null
        H5JsonDialectThing.withNewSession { Session session ->
            session.doWork({ Connection connection ->
                connection.createStatement().withCloseable {
                    ResultSet rs = it.executeQuery("select data_type || ' ' || character_maximum_length from information_schema.columns " +
                            "where table_name = 'H5JSON_DIALECT_THING' and column_name = '${column}'")
                    assert rs.next()
                    type = rs.getString(1)
                }
            } as Work)
        }
        type
    }
}

@Entity
class H5JsonDialectThing {

    Map<String, Object> attributes
    String raw

    static mapping = {
        attributes type: 'json'
        raw type: 'json'
    }
}

/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.grails.orm.hibernate

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

import org.springframework.core.env.PropertyResolver

import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.cfg.Settings

/**
 * {@code grails.gorm.criteria.notEqualMatchesNull} decides whether {@code ne} also returns the rows whose value is
 * null. Hibernate 7 has always returned them, so an unset setting and {@code true} keep that answer, and
 * {@code false} leaves them out as SQL and Hibernate 5 do. Each entry point is asked the same.
 */
class NotEqualMatchesNullSpec extends Specification {

    HibernateDatastore datastore

    void cleanup() {
        datastore?.close()
    }

    @Unroll
    void 'ne with notEqualMatchesNull #setting answers #expected through the criteria builder, a detached criteria and a where query'() {
        given:
        datastore = datastoreWith(setting)
        NeNullMember.withTransaction {
            new NeNullMember(name: 'a', age: 30).save(failOnError: true)
            new NeNullMember(name: 'b', age: 40).save(failOnError: true)
            new NeNullMember(name: 'c', age: null).save(failOnError: true)
        }

        expect:
        NeNullMember.withNewSession { NeNullMember.createCriteria().list { ne('age', 30); order('name') }*.name } == expected
        NeNullMember.withNewSession { new DetachedCriteria(NeNullMember).build { ne('age', 30) }.list(sort: 'name')*.name } == expected
        NeNullMember.withNewSession { NeNullMember.where { age != 30 }.list(sort: 'name')*.name } == expected

        where:
        setting | expected
        null    | ['b', 'c']
        true    | ['b', 'c']
        false   | ['b']
    }

    @Unroll
    void 'a criteria that does not ask for ne answers the same with notEqualMatchesNull #setting'() {
        given:
        datastore = datastoreWith(setting)
        NeNullMember.withTransaction {
            new NeNullMember(name: 'a', age: 30).save(failOnError: true)
            new NeNullMember(name: 'b', age: 40).save(failOnError: true)
            new NeNullMember(name: 'c', age: null).save(failOnError: true)
        }

        expect:
        NeNullMember.withNewSession { NeNullMember.createCriteria().list { eq('age', 30) }*.name } == ['a']
        NeNullMember.withNewSession { NeNullMember.createCriteria().list { not { eq('age', 30) }; order('name') }*.name } == ['b']
        NeNullMember.withNewSession { NeNullMember.createCriteria().list { isNull('age') }*.name } == ['c']
        NeNullMember.withNewSession { NeNullMember.createCriteria().list { ne('age', null) ; order('name') }*.name } == ['a', 'b']

        where:
        setting << [null, true, false]
    }

    @Unroll
    void 'ne with notEqualMatchesNull #setting in a group follows the setting'() {
        given:
        datastore = datastoreWith(setting)
        NeNullMember.withTransaction {
            new NeNullMember(name: 'a', age: 30).save(failOnError: true)
            new NeNullMember(name: 'b', age: 40).save(failOnError: true)
            new NeNullMember(name: 'c', age: null).save(failOnError: true)
        }

        expect:
        NeNullMember.withNewSession { NeNullMember.createCriteria().list { or { ne('age', 30); eq('name', 'a') }; order('name') }*.name } == orRows
        NeNullMember.withNewSession { NeNullMember.createCriteria().list { and { ne('age', 30); isNotNull('name') }; order('name') }*.name } == andRows

        where:
        setting | orRows           | andRows
        null    | ['a', 'b', 'c']  | ['b', 'c']
        true    | ['a', 'b', 'c']  | ['b', 'c']
        false   | ['a', 'b']       | ['b']
    }

    @Unroll
    void 'ne inside a subquery with notEqualMatchesNull #setting answers #expected'() {
        given:
        datastore = datastoreWith(setting)
        NeNullMember.withTransaction {
            new NeNullMember(name: 'a', age: 30).save(failOnError: true)
            new NeNullMember(name: 'b', age: 40).save(failOnError: true)
            new NeNullMember(name: 'c', age: null).save(failOnError: true)
        }

        expect:
        NeNullMember.withNewSession {
            DetachedCriteria<NeNullMember> notThirty = new DetachedCriteria<NeNullMember>(NeNullMember).build { ne('age', 30) }
            NeNullMember.createCriteria().list { 'in'('name', notThirty.property('name')); order('name') }*.name
        } == expected

        where:
        setting | expected
        null    | ['b', 'c']
        true    | ['b', 'c']
        false   | ['b']
    }

    void 'the setting is read from the configuration of the datastore'() {
        when:
        datastore = datastoreWith(setting)

        then:
        datastore.notEqualMatchesNull == expected

        where:
        setting | expected
        null    | true
        true    | true
        false   | false
    }

    void 'a connection source takes the setting of the root, or its own'() {
        given:
        Map<String, Object> config = [
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'grails.gorm.criteria.notEqualMatchesNull': false,
                'dataSources.books': [url: 'jdbc:h2:mem:neNullBooks;LOCK_TIMEOUT=10000'],
                'dataSources.other': [url: 'jdbc:h2:mem:neNullOther;LOCK_TIMEOUT=10000', criteria: [notEqualMatchesNull: true]]
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), NeNullMember, NeNullBookMember, NeNullOtherMember)

        expect: 'the default connection and the one without a setting of its own take the root setting, the other its own'
        datastore.notEqualMatchesNull == false
        datastore.getDatastoreForConnection('books').notEqualMatchesNull == false
        datastore.getDatastoreForConnection('other').notEqualMatchesNull == true

        when:
        NeNullBookMember.withTransaction {
            new NeNullBookMember(name: 'a', age: 30).save(failOnError: true)
            new NeNullBookMember(name: 'c', age: null).save(failOnError: true)
        }
        NeNullOtherMember.withTransaction {
            new NeNullOtherMember(name: 'a', age: 30).save(failOnError: true)
            new NeNullOtherMember(name: 'c', age: null).save(failOnError: true)
        }

        then:
        NeNullBookMember.withNewSession { NeNullBookMember.createCriteria().list { ne('age', 30) }*.name } == []
        NeNullOtherMember.withNewSession { NeNullOtherMember.createCriteria().list { ne('age', 30) }*.name } == ['c']
    }

    private HibernateDatastore datastoreWith(Boolean setting) {
        Map<String, Object> config = [(Settings.SETTING_DB_CREATE): 'create-drop']
        if (setting != null) {
            config['grails.gorm.criteria.notEqualMatchesNull'] = setting
        }
        PropertyResolver resolver = DatastoreUtils.createPropertyResolver(config)
        new HibernateDatastore(resolver, NeNullMember)
    }
}

@Entity
class NeNullMember {

    String name
    Integer age

    static constraints = {
        age nullable: true
    }
}

@Entity
class NeNullBookMember {

    String name
    Integer age

    static constraints = {
        age nullable: true
    }

    static mapping = {
        datasource 'books'
    }
}

@Entity
class NeNullOtherMember {

    String name
    Integer age

    static constraints = {
        age nullable: true
    }

    static mapping = {
        datasource 'other'
    }
}

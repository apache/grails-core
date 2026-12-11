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
package grails.gorm.tests

import jakarta.persistence.criteria.JoinType

import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A criteria page of owners that declares an alias of the basic collection {@code tags} that nothing refers to,
 * restricts the code of the detail inside a block of the detail, fetches the members and sorts by their names. The
 * {@code code} inside the block is the property of the detail, so an alias named {@code code} is as unused as one
 * named {@code unusedTags}.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is the {@code HibernateGormDatastoreSpec} of the Hibernate 5 module, which has the
 *     configuration of the Hibernate 7 one without the {@code ByteBuddyGroovyProxyFactory} proxy factory, which does
 *     not exist for Hibernate 5, and the manager is given the default mapping {@code id generator: 'identity'} that
 *     the Hibernate 7 TCK manager configures.</li>
 * </ul>
 */
class RequestedJoinAliasScopeSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinAliasScopeOwner, RequestedJoinAliasScopeDetail, RequestedJoinAliasScopeMember)
    }

    void setup() {
        RequestedJoinAliasScopeDetail detail = new RequestedJoinAliasScopeDetail(code: 'keep').save(failOnError: true)
        new RequestedJoinAliasScopeOwner(name: 'A', detail: detail, tags: ['alpha', 'beta'] as Set)
                .addToMembers(name: 'a1')
                .addToMembers(name: 'a2')
                .save(failOnError: true)
        new RequestedJoinAliasScopeOwner(name: 'B', detail: detail, tags: [] as Set)
                .addToMembers(name: 'b1')
                .save(failOnError: true, flush: true)
        RequestedJoinAliasScopeOwner.withSession { it.clear() }
    }

    /**
     * The pages of one owner list A, B and nothing, with a total of 2, whatever the unused alias is named, as on
     * 8.0.x. GORM for Hibernate 5 on 7.0.x joins the unused alias of the tags in the page and in its total, so it
     * lists A at each of the three offsets, with a total of 5, for both names; that is the same on 8.0.x with Hibernate
     * 7 for both names, and is not something that the name of the alias changes.
     */
    @Unroll
    void 'the page at offset #offset with an unused alias of the tags named #alias lists #names of #total'() {
        when:
        def page = RequestedJoinAliasScopeOwner.createCriteria().list(max: 1, offset: offset) {
            createAlias('tags', alias, 1)
            detail {
                eq('code', 'keep')
            }
            join('members', JoinType.LEFT)
            order('members.name', 'asc')
        }
        List<String> listed = page.collect { it?.name }

        then:
        [names: listed, total: page.totalCount] == [names: names, total: total]

        where:
        alias        | offset || names | total
        'unusedTags' | 0      || ['A'] | 5 // Hibernate 7: ['A'] | 2
        'unusedTags' | 1      || ['A'] | 5 // Hibernate 7: ['B'] | 2
        'unusedTags' | 2      || ['A'] | 5 // Hibernate 7: [] | 2
        'code'       | 0      || ['A'] | 5 // Hibernate 7: ['A'] | 2
        'code'       | 1      || ['A'] | 5 // Hibernate 7: ['B'] | 2
        'code'       | 2      || ['A'] | 5 // Hibernate 7: [] | 2
    }
}

@Entity
class RequestedJoinAliasScopeOwner {
    String name
    RequestedJoinAliasScopeDetail detail
    Set<String> tags
    Collection<RequestedJoinAliasScopeMember> members

    static hasMany = [tags: String, members: RequestedJoinAliasScopeMember]
}

@Entity
class RequestedJoinAliasScopeDetail {
    String code
}

@Entity
class RequestedJoinAliasScopeMember {
    String name

    static belongsTo = [owner: RequestedJoinAliasScopeOwner]
}

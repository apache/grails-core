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
 * A criteria query of novels with a right join of the writer, as {@code createAlias('writer', 'w', 2)} or as
 * {@code join('writer', JoinType.RIGHT)}, and an inner join of the publisher of the writer, requested before or after
 * the writer, next to the same query in HQL. One writer has the novel, the other has none, and both writers have a
 * publisher, so the inner join of the publisher leaves out neither row of the right join.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows, each of which Hibernate 5 passes with the value of Hibernate 7.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is the {@code HibernateGormDatastoreSpec} of the Hibernate 5 module, which has the
 *     configuration of the Hibernate 7 one without the {@code ByteBuddyGroovyProxyFactory} proxy factory, which does
 *     not exist for Hibernate 5, and the manager is given the default mapping {@code id generator: 'identity'} that
 *     the Hibernate 7 TCK manager configures.</li>
 * </ul>
 */
class RequestedJoinRightAliasDescendantSpec extends HibernateGormDatastoreSpec {

    private static final String HQL_FROM = 'from RequestedJoinRightAliasDescendantNovel n right join n.writer w inner join w.publisher p'

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinRightAliasDescendantNovel, RequestedJoinRightAliasDescendantWriter,
                RequestedJoinRightAliasDescendantPublisher)
    }

    void setup() {
        RequestedJoinRightAliasDescendantPublisher linkedPublisher = new RequestedJoinRightAliasDescendantPublisher(name: 'Linked publisher')
                .save(failOnError: true)
        RequestedJoinRightAliasDescendantPublisher otherPublisher = new RequestedJoinRightAliasDescendantPublisher(name: 'Other publisher')
                .save(failOnError: true)
        RequestedJoinRightAliasDescendantWriter linkedWriter = new RequestedJoinRightAliasDescendantWriter(name: 'Linked writer', publisher: linkedPublisher)
                .save(failOnError: true)
        new RequestedJoinRightAliasDescendantWriter(name: 'Writer without a novel', publisher: otherPublisher)
                .save(failOnError: true)
        new RequestedJoinRightAliasDescendantNovel(title: 'Linked novel', writer: linkedWriter)
                .save(failOnError: true, flush: true)
        clearSession()
    }

    /**
     * Each list has the novel and a {@code null} for the writer without a novel, as on 8.0.x, which leaves the inner
     * join of the publisher out, and as GORM for Hibernate 5 on 7.0.x, which joins the publisher from the right join
     * of the alias, does for each form.
     */
    @Unroll
    void 'the list of #form with the publisher requested first=#publisherFirst has the novel and a null'() {
        when:
        Map rows = summarize(list(form, publisherFirst))

        then:
        rows == [size: 2, titles: ['Linked novel'], nulls: 1]

        where:
        [form, publisherFirst] << [
                ['the alias', 'the alias and the publisher', 'the right join and the publisher', 'HQL'],
                [false, true]
        ].combinations()
    }

    /**
     * The count of each form counts both rows of the list. GORM for Hibernate 5 on 7.0.x counts 2 for each form; 8.0.x
     * counts 1 for the alias and for the right join.
     */
    @Unroll
    void 'the count of #form with the publisher requested first=#publisherFirst is #expected'() {
        when:
        clearSession()
        Object counted = form == 'HQL' ?
                RequestedJoinRightAliasDescendantNovel.executeQuery('select count(*) ' + HQL_FROM).first() :
                RequestedJoinRightAliasDescendantNovel.createCriteria().count(criteria(form, publisherFirst))

        then:
        counted == expected

        where:
        form                               | publisherFirst || expected
        'the alias and the publisher'      | false          || 2L
        'the alias and the publisher'      | true           || 2L
        'the right join and the publisher' | false          || 2L
        'the right join and the publisher' | true           || 2L
        'HQL'                              | false          || 2L
        'HQL'                              | true           || 2L
    }

    /**
     * A page of ten rows has the novel and a {@code null}, read before its total, and its total counts both rows.
     * GORM for Hibernate 5 on 7.0.x gives this page and this total for each form; 8.0.x gives the rows, and a total
     * of 1 for the alias and for the right join.
     */
    @Unroll
    void 'the page of #form with the publisher requested first=#publisherFirst has the novel and a null of #total'() {
        when:
        clearSession()
        Map page
        if (form == 'HQL') {
            Map rows = summarize(RequestedJoinRightAliasDescendantNovel.executeQuery('select n ' + HQL_FROM, [:], [max: 10, offset: 0]))
            page = [rows: rows, total: RequestedJoinRightAliasDescendantNovel.executeQuery('select count(*) ' + HQL_FROM).first()]
        }
        else {
            def listed = RequestedJoinRightAliasDescendantNovel.createCriteria().list([max: 10, offset: 0], criteria(form, publisherFirst))
            Map rows = summarize(listed)
            page = [rows: rows, total: listed.totalCount]
        }

        then:
        page == [rows: [size: 2, titles: ['Linked novel'], nulls: 1], total: total]

        where:
        form                               | publisherFirst || total
        'the alias and the publisher'      | false          || 2L
        'the alias and the publisher'      | true           || 2L
        'the right join and the publisher' | false          || 2L
        'the right join and the publisher' | true           || 2L
        'HQL'                              | false          || 2L
        'HQL'                              | true           || 2L
    }

    private static List list(String form, boolean publisherFirst) {
        clearSession()
        if (form == 'HQL') {
            return RequestedJoinRightAliasDescendantNovel.executeQuery('select n ' + HQL_FROM)
        }
        return RequestedJoinRightAliasDescendantNovel.createCriteria().list(criteria(form, publisherFirst))
    }

    private static Closure criteria(String form, boolean publisherFirst) {
        boolean withPublisher = form != 'the alias'
        boolean alias = form != 'the right join and the publisher'
        return {
            if (withPublisher && publisherFirst) {
                join('writer.publisher', JoinType.INNER)
            }
            if (alias) {
                createAlias('writer', 'w', 2)
            }
            else {
                join('writer', JoinType.RIGHT)
            }
            if (withPublisher && !publisherFirst) {
                join('writer.publisher', JoinType.INNER)
            }
        }
    }

    private static Map summarize(List rows) {
        [size: rows.size(), titles: rows.findAll { it != null }.collect { it.title }.sort(), nulls: rows.count { it == null }]
    }

    private static void clearSession() {
        RequestedJoinRightAliasDescendantNovel.withSession { session -> session.clear() }
    }
}

@Entity
class RequestedJoinRightAliasDescendantNovel {
    String title
    RequestedJoinRightAliasDescendantWriter writer
}

@Entity
class RequestedJoinRightAliasDescendantWriter {
    String name
    RequestedJoinRightAliasDescendantPublisher publisher
}

@Entity
class RequestedJoinRightAliasDescendantPublisher {
    String name
}

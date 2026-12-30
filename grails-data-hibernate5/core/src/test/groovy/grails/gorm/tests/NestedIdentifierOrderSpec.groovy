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

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.datastore.mapping.query.Query
import org.hibernate.QueryException
import org.hibernate.exception.SQLGrammarException

import jakarta.persistence.criteria.JoinType

/**
 * A criteria query that sorts by the identifier of an association after another association, as
 * {@code offer.release.id}, through each way of joining the first association. An order through an alias reads the
 * identifier from the foreign key that the aliased class has, whether the builder or the Hibernate criteria made the
 * alias, so it keeps the quotes whose offer has no release.
 */
class NestedIdentifierOrderSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    /**
     * Whether the specification runs with the {@code grails.gorm.leftJoinAssociationSort} setting
     */
    protected boolean isLeftJoinSort() {
        false
    }

    void setupSpec() {
        manager.configuration['grails.gorm.leftJoinAssociationSort'] = leftJoinSort
        manager.domainClasses.addAll([NestedIdQuote, NestedIdOffer, NestedIdRelease, NestedIdKeyedRelease, NestedIdCompositeRelease])
    }

    void setup() {
        final first = new NestedIdRelease(name: 'R1').save(failOnError: true)
        final second = new NestedIdRelease(name: 'R2').save(failOnError: true)
        final firstKeyed = new NestedIdKeyedRelease(name: 'K1').save(failOnError: true)
        final secondKeyed = new NestedIdKeyedRelease(name: 'K2').save(failOnError: true)
        final firstComposite = new NestedIdCompositeRelease(code: 'C1', revision: 1, name: 'P1').save(failOnError: true)
        final secondComposite = new NestedIdCompositeRelease(code: 'C2', revision: 1, name: 'P2').save(failOnError: true)
        final offerA = new NestedIdOffer(code: 'OA', state: 'OK', release: second, keyedRelease: secondKeyed, renamedRelease: secondKeyed, composite: secondComposite).save(failOnError: true)
        final offerB = new NestedIdOffer(code: 'OB', state: 'OK', release: first, keyedRelease: firstKeyed, renamedRelease: firstKeyed, composite: firstComposite).save(failOnError: true)
        final offerC = new NestedIdOffer(code: 'OC', state: 'OK').save(failOnError: true)
        new NestedIdQuote(name: 'A', status: 'OK', offer: offerA, backupOffer: offerB, renamed: secondKeyed, composite: secondComposite).save(failOnError: true)
        new NestedIdQuote(name: 'B', status: 'OK', offer: offerB, renamed: firstKeyed, composite: firstComposite).save(failOnError: true)
        new NestedIdQuote(name: 'C', status: 'OK', offer: offerC, backupOffer: offerA).save(failOnError: true)
        new NestedIdQuote(name: 'D', status: 'OK', backupOffer: offerC).save(failOnError: true, flush: true)
        manager.session.clear()
    }

    void 'a criteria query #form returns the quotes in the order of their release'() {
        when:
        final result = inReleaseOrder(query)

        then:
        result == (leftJoinSort ? withSetting : withoutSetting)

        where:
        form                                                                    | query                                                                                                                                                                     || withoutSetting       | withSetting
        'with order(offer.release.id)'                                          | { NestedIdQuote.createCriteria().list { order('offer.release.id') } }                                                                                                    || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with order(offer.release.id) and max'                                  | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { order('offer.release.id') } }                                                                               || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'sorted by offer.release.id'                                            | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { } }                                                                                         || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with an alias offer and order(offer.release.id)'                       | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer'); order('offer.release.id') } }                                                                   || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with an alias offer, max and order(offer.release.id)'                  | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer'); order('offer.release.id') } }                                              || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with an alias offer sorted by offer.release.id'                        | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { createAlias('offer', 'offer') } }                                                          || ['B', 'A']           | ['C', 'B', 'A']
        'with a left join alias offer and order(offer.release.id)'              | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); order('offer.release.id') } }                                                                || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias offer, max and order(offer.release.id)'         | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', 1); order('offer.release.id') } }                                           || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias offer sorted by offer.release.id'               | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { createAlias('offer', 'offer', 1) } }                                                       || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer and order(offer.release.id)'    | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.release.id') } }                      || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer, max and order(offer.release.id)' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.release.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer and a Query.Order by offer.release.id' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order(Query.Order.asc('offer.release.id')) } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate inner join alias offer and order(offer.release.id)'   | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.INNER_JOIN); order('offer.release.id') } }                           || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with a Hibernate left join alias offer sorted by offer.release.id'     | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN) } }              || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias o and order(o.release.id)'            | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('o.release.id') } }                              || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias o, max and order(o.release.id)'       | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'o', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('o.release.id') } }         || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias o sorted by o.release.id'             | { NestedIdQuote.createCriteria().list(sort: 'o.release.id', max: 10) { createAlias('offer', 'o', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN) } }                     || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer and order(offer.keyedRelease.releaseKey)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.keyedRelease.releaseKey') } } || ['B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer, max and order(offer.keyedRelease.releaseKey)' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.keyedRelease.releaseKey') } } || ['B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer and order(offer.renamedRelease.id)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.renamedRelease.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer, max and order(offer.renamedRelease.id)' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.renamedRelease.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer and order(offer.renamedRelease.releaseKey)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.renamedRelease.releaseKey') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer, max and order(offer.renamedRelease.releaseKey)' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.renamedRelease.releaseKey') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with order(renamed.id)' | { NestedIdQuote.createCriteria().list { order('renamed.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with order(renamed.id) and max' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { order('renamed.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with order(renamed.releaseKey)' | { NestedIdQuote.createCriteria().list { order('renamed.releaseKey') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias o and order(o.renamedRelease.id)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', 1); order('o.renamedRelease.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with order(composite.id)' | { NestedIdQuote.createCriteria().list { order('composite.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with order(composite.id) and max' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { order('composite.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with order(composite.code)' | { NestedIdQuote.createCriteria().list { order('composite.code') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias o and order(o.composite.id)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', 1); order('o.composite.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer and order(offer.composite.id)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.composite.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer, max and order(offer.composite.id)' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.composite.id') } } || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with an offer block and order(offer.release.id)'                       | { NestedIdQuote.createCriteria().list { offer { }; order('offer.release.id') } }                                                                                       || ['B', 'A']           | ['C', 'B', 'A']
        'with an offer block, max and order(offer.release.id)'                  | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { offer { }; order('offer.release.id') } }                                                                  || ['B', 'A']           | ['C', 'B', 'A']
        'with an offer block sorted by offer.release.id'                        | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { offer { } } }                                                                              || ['B', 'A']           | ['C', 'B', 'A']
        'with a left join of offer and order(offer.release.id)'                 | { NestedIdQuote.createCriteria().list { join('offer', JoinType.LEFT); order('offer.release.id') } }                                                                    || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with a left join of offer, max and order(offer.release.id)'            | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { join('offer', JoinType.LEFT); order('offer.release.id') } }                                               || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with a left join of offer sorted by offer.release.id'                  | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { join('offer', JoinType.LEFT) } }                                                           || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with order(offer.release.name)'                                        | { NestedIdQuote.createCriteria().list { order('offer.release.name') } }                                                                                                 || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with an alias offer and order(offer.release.name)'                     | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer'); order('offer.release.name') } }                                                                 || ['B', 'A']           | ['C', 'B', 'A']
        'with a left join alias offer and order(offer.release.name)'            | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); order('offer.release.name') } }                                                              || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias offer and order(offer.release.name)'  | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.release.name') } }                    || ['B', 'A']           | ['C', 'D', 'B', 'A']
        'with a Hibernate left join alias o and order(o.release.name)'          | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('o.release.name') } }                            || QueryException       | QueryException
        'with an offer block and order(offer.release.name)'                     | { NestedIdQuote.createCriteria().list { offer { }; order('offer.release.name') } }                                                                                     || ['B', 'A']           | ['C', 'B', 'A']
        'with a left join of offer and order(offer.release.name)'               | { NestedIdQuote.createCriteria().list { join('offer', JoinType.LEFT); order('offer.release.name') } }                                                                  || ['B', 'A']           | ['C', 'D', 'B', 'A']
    }

    void 'a paged criteria query with a Hibernate left join alias of offer, other criteria and order(offer.release.id) keeps the quote whose offer has no release'() {
        given: 'a quote that only the status excludes, one that only the state of its offer excludes, and one on the release of quote B'
        final first = NestedIdRelease.findByName('R1')
        new NestedIdQuote(name: 'E', status: 'DRAFT', offer: new NestedIdOffer(state: 'OK', release: first).save(failOnError: true)).save(failOnError: true)
        new NestedIdQuote(name: 'F', status: 'OK', offer: new NestedIdOffer(state: 'REJECTED', release: first).save(failOnError: true)).save(failOnError: true)
        new NestedIdQuote(name: 'G', status: 'OK', offer: new NestedIdOffer(state: 'OK', release: first).save(failOnError: true)).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final page = NestedIdQuote.createCriteria().list(max: 3, offset: 0) {
            createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
            eq('status', 'OK')
            'in'('offer.state', ['OK'])
            order('offer.release.id', 'asc')
            order('id', 'desc')
        }

        then: 'the page has the quote without a release first, and the two quotes of one release in the order of the second order'
        page*.name == ['C', 'G', 'B']

        and: 'the count has the quote that the page leaves out'
        page.totalCount == 4
    }

    void 'a criteria query with a distinct projection of the identifier of a release that it joins, a Hibernate left join alias offer of the offer and order(offer.release.id) orders by the identifier that it selects'() {
        when:
        final ids = NestedIdQuote.createCriteria().list {
            createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
            createAlias('offer.release', 'r', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
            projections {
                distinct('r.id')
            }
            order('offer.release.id')
        }

        then:
        ids == [null] + NestedIdRelease.list()*.id.sort()
    }

    void 'a criteria query with a Hibernate left join alias offer of another association and #form returns the quotes in the order of the aliased association'() {
        when:
        final quotes = query.call()

        then:
        quotes*.name == names

        and:
        !quotes.respondsTo('getTotalCount') || quotes.totalCount == names.size()

        where:
        form                                             | query                                                                                                                                                                                    || names
        'order(offer.code)'                              | { NestedIdQuote.createCriteria().list { createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.code') } }                                   || ['B', 'C', 'A', 'D']
        'max and order(offer.code)'                      | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.code') } }              || ['B', 'C', 'A', 'D']
        'eq(offer.code) and order(offer.code)'           | { NestedIdQuote.createCriteria().list { createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); eq('offer.code', 'OB'); order('offer.code') } }          || ['A']
        'order(offer.release.id) and order(name)'        | { NestedIdQuote.createCriteria().list { createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.release.id'); order('name') } }             || ['B', 'D', 'A', 'C']
        'max, order(offer.release.id) and order(name)'   | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.release.id'); order('name') } } || ['B', 'D', 'A', 'C']
        'a join of offer.release, order(offer.release.id) and order(name)' | { NestedIdQuote.createCriteria().list { createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); createAlias('offer.release', 'r', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.release.id'); order('name') } } || ['B', 'D', 'A', 'C']
        'a join of offer.release, max, order(offer.release.id) and order(name)' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); createAlias('offer.release', 'r', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.release.id'); order('name') } } || ['B', 'D', 'A', 'C']
    }

    void 'a criteria query with a distinct projection of the identifier of a release, a Hibernate left join alias offer of another association and order(offer.release.id) orders by the foreign key of the aliased association, which the projection does not select'() {
        when:
        NestedIdQuote.createCriteria().list {
            createAlias('offer', 'actualOffer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
            createAlias('actualOffer.release', 'r', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
            createAlias('backupOffer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
            projections {
                distinct('r.id')
            }
            order('offer.release.id')
        }

        then: 'the database refuses the order by the foreign key of the backup offer, the join with the alias offer'
        final refused = thrown(SQLGrammarException)
        refused.SQLException.errorCode == 90068
        refused.SQLException.message =~ /(?i)Order by expression "OFFER\d+_\.RELEASE_ID" must be in the result list/
    }

    void 'a paged criteria query sorted by offer.#property, with an alias offer of another association and a left join of that association, joins the sorted association of the alias'() {
        when:
        final quotes = NestedIdQuote.createCriteria().list(max: 10, sort: "offer.${property}".toString()) {
            createAlias('backupOffer', 'offer')
            join('backupOffer', JoinType.LEFT)
        }
        final List<String> names = quotes*.name

        then: 'the quotes whose backup offer has the association come in its order, after those that have none when the setting keeps them'
        names.takeRight(2) == ['A', 'C']
        names.dropRight(2).sort(false) == (leftJoinSort ? ['B', 'D'] : [])
        quotes.totalCount == names.size()

        where:
        property << ['renamedRelease.id', 'composite.id']
    }

    void 'a criteria query #form returns the quotes in the order of their offer'() {
        expect:
        query.call()*.name == names

        where:
        form                                                   | query                                                                                                                                       || names
        'with order(offer.id)'                                 | { NestedIdQuote.createCriteria().list { order('offer.id') } }                                                                               || ['D', 'A', 'B', 'C']
        'with an alias offer and order(offer.id)'              | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer'); order('offer.id') } }                                               || ['A', 'B', 'C']
        'with a left join alias offer and order(offer.id)'     | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); order('offer.id') } }                                            || ['D', 'A', 'B', 'C']
        'with a Hibernate left join alias offer and order(offer.id)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('offer.id') } } || ['D', 'A', 'B', 'C']
        'with a Hibernate left join alias o and order(o.id)'   | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); order('o.id') } }          || ['D', 'A', 'B', 'C']
        'with an offer block and order(offer.id)'              | { NestedIdQuote.createCriteria().list { offer { }; order('offer.id') } }                                                                    || ['A', 'B', 'C']
        'with a left join of offer and order(offer.id)'        | { NestedIdQuote.createCriteria().list { join('offer', JoinType.LEFT); order('offer.id') } }                                                 || ['D', 'A', 'B', 'C']
    }

    /**
     * Runs the query and returns the names of the quotes it finds, after checking that it returns them in the order
     * of the release of their offer, a quote without a release first, and that a page counts them all. The quotes
     * without a release come out in the order of their names, since the query leaves their order to the database.
     */
    protected static Object inReleaseOrder(Closure<List<NestedIdQuote>> query) {
        final List<NestedIdQuote> quotes
        try {
            quotes = query.call()
        }
        catch (QueryException ignored) {
            return QueryException
        }
        final releases = quotes.collect { it.offer?.release?.name ?: '' }
        assert releases == releases.sort(false)
        if (quotes.respondsTo('getTotalCount')) {
            assert quotes.totalCount == quotes.size()
        }
        quotes.sort(false) { NestedIdQuote quote -> "${quote.offer?.release?.name ?: ''} ${quote.name}".toString() }*.name
    }
}

@Entity
class NestedIdQuote {
    String name
    String status
    NestedIdOffer offer
    NestedIdOffer backupOffer
    NestedIdKeyedRelease renamed
    NestedIdCompositeRelease composite

    static constraints = {
        offer nullable: true
        backupOffer nullable: true
        renamed nullable: true
        composite nullable: true
    }
}

@Entity
class NestedIdOffer {
    String code
    String state
    NestedIdRelease release
    NestedIdKeyedRelease keyedRelease
    NestedIdKeyedRelease renamedRelease
    NestedIdCompositeRelease composite

    static constraints = {
        release nullable: true
        keyedRelease nullable: true
        code nullable: true
        renamedRelease nullable: true
        composite nullable: true
    }

    static mapping = {
        keyedRelease ignoreNotFound: true
    }
}

@Entity
class NestedIdRelease {
    String name
}

@Entity
class NestedIdKeyedRelease {
    Long releaseKey
    String name

    static mapping = {
        id name: 'releaseKey'
    }
}

@Entity
class NestedIdCompositeRelease implements Serializable {
    String code
    Integer revision
    String name

    static mapping = {
        id composite: ['code', 'revision']
    }
}

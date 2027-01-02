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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.datastore.mapping.query.Query
import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Requires
import spock.lang.Shared

import jakarta.persistence.criteria.JoinType

/**
 * A query that sorts by the identifier of an association after another association, as {@code offer.release.id},
 * through each way of joining the first association. The identifier is read from the foreign key that the offer
 * holds, so the release is never joined for the sort and a quote whose offer has no release is kept. Whether a
 * quote without an offer is kept depends on the join of the offer: an alias without a join type and an association
 * block join it with an inner join, a left join requested with {@code createAlias}, {@code join}, a block or the
 * {@code fetch} argument keeps it, and a sort that only goes through the offer joins it with an inner join unless
 * the {@code grails.gorm.leftJoinAssociationSort} setting is enabled.
 * <p>
 * The pending features describe the result of forms that fail today: {@code createAlias} given a
 * {@code jakarta.persistence.criteria.JoinType}, an association block that names an alias outside {@code and},
 * {@code or} and {@code not}, and a sort of a detached criteria that starts with the alias of the queried class.
 */
class NestedIdentifierOrderSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    @Shared
    final NestedIdSqlCapture sqlCapture = new NestedIdSqlCapture()

    /**
     * Whether the specification runs with the {@code grails.gorm.leftJoinAssociationSort} setting
     */
    protected boolean isLeftJoinSort() {
        false
    }

    void setupSpec() {
        manager.grailsConfig.grails.gorm.leftJoinAssociationSort = leftJoinSort
        manager.grailsConfig.hibernate.session_factory.statement_inspector = sqlCapture
        manager.registerDomainClasses(NestedIdQuote, NestedIdOffer, NestedIdRelease)
    }

    void setup() {
        final first = new NestedIdRelease(name: 'R1').save(failOnError: true)
        final second = new NestedIdRelease(name: 'R2').save(failOnError: true)
        new NestedIdQuote(name: 'A', status: 'OK', offer: new NestedIdOffer(state: 'OK', release: second).save(failOnError: true)).save(failOnError: true)
        new NestedIdQuote(name: 'B', status: 'OK', offer: new NestedIdOffer(state: 'OK', release: first).save(failOnError: true)).save(failOnError: true)
        new NestedIdQuote(name: 'C', status: 'OK', offer: new NestedIdOffer(state: 'OK').save(failOnError: true)).save(failOnError: true)
        new NestedIdQuote(name: 'D', status: 'OK').save(failOnError: true, flush: true)
        manager.session.clear()
        sqlCapture.statements.clear()
    }

    void 'a criteria query #form returns the quotes in the order of their release without joining the release'() {
        when:
        final result = inReleaseOrder(query)

        then:
        result == (leftJoinSort ? withSetting : withoutSetting)
        !joinsRelease()

        where:
        form                                                            | query                                                                                                                                  || withoutSetting       | withSetting
        'with order(offer.release.id)'                                  | { NestedIdQuote.createCriteria().list { order('offer.release.id') } }                                                                 || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'with order(offer.release.id) and max'                          | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { order('offer.release.id') } }                                            || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'sorted by offer.release.id'                                    | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { } }                                                      || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'with an alias offer and order(offer.release.id)'               | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer'); order('offer.release.id') } }                                || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with an alias offer, max and order(offer.release.id)'          | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer'); order('offer.release.id') } }           || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with an alias offer sorted by offer.release.id'                | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { createAlias('offer', 'offer') } }                       || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with a left join alias offer and order(offer.release.id)'      | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); order('offer.release.id') } }                             || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias offer, max and order(offer.release.id)' | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', 1); order('offer.release.id') } }        || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias offer sorted by offer.release.id'       | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { createAlias('offer', 'offer', 1) } }                    || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias offer and a Query.Order'                | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); order(Query.Order.asc('offer.release.id')) } }           || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with an inner join alias offer and order(offer.release.id)'    | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 0); order('offer.release.id') } }                             || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with an alias o and order(o.release.id)'                       | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o'); order('o.release.id') } }                                        || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with a left join alias o and order(o.release.id)'              | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', 1); order('o.release.id') } }                                     || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias o, max and order(o.release.id)'         | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'o', 1); order('o.release.id') } }                || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias o sorted by o.release.id'               | { NestedIdQuote.createCriteria().list(sort: 'o.release.id', max: 10) { createAlias('offer', 'o', 1) } }                            || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with an offer block and order(offer.release.id)'               | { NestedIdQuote.createCriteria().list { offer { }; order('offer.release.id') } }                                                    || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with an offer block, max and order(offer.release.id)'          | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { offer { }; order('offer.release.id') } }                               || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with an offer block sorted by offer.release.id'                | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { offer { } } }                                           || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with a left join offer block and order(offer.release.id)'      | { NestedIdQuote.createCriteria().list { offer(1) { }; order('offer.release.id') } }                                                 || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with order(release.id) in an offer block'                      | { NestedIdQuote.createCriteria().list { offer { order('release.id') } } }                                                           || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'with order(release.id) in a left join offer block'             | { NestedIdQuote.createCriteria().list { offer(1) { order('release.id') } } }                                                        || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join of offer and order(offer.release.id)'         | { NestedIdQuote.createCriteria().list { join('offer', JoinType.LEFT); order('offer.release.id') } }                                 || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join of offer, max and order(offer.release.id)'    | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { join('offer', JoinType.LEFT); order('offer.release.id') } }            || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join of offer sorted by offer.release.id'          | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { join('offer', JoinType.LEFT) } }                        || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias offer in and and order(offer.release.id)' | { NestedIdQuote.createCriteria().list { and { createAlias('offer', 'offer', 1) }; order('offer.release.id') } }                || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with a left join alias offer and order(offer.release.id) in and' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); and { order('offer.release.id') } } }                || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'with an offer block in or and order(offer.release.id)'         | { NestedIdQuote.createCriteria().list { or { offer { eq('state', 'OK') }; isNull('offer') }; order('offer.release.id') } }          || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'from withCriteria with a left join alias offer'                | { NestedIdQuote.withCriteria { createAlias('offer', 'offer', 1); order('offer.release.id') } }                                      || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
    }

    void 'a criteria query with a left join alias offer and a descending order(offer.release.id) puts the quotes without a release last'() {
        when:
        final names = NestedIdQuote.createCriteria().list {
            createAlias('offer', 'offer', 1)
            order('offer.release.id', 'desc')
        }*.name

        then: 'the database decides the order of the quotes without a release'
        names.take(2) == ['A', 'B']
        names.drop(2).sort() == ['C', 'D']
        !joinsRelease()
    }

    void 'get of a criteria query with a left join alias offer and order(offer.release.id) returns a quote without a release'() {
        when:
        final quote = NestedIdQuote.createCriteria().get {
            createAlias('offer', 'offer', 1)
            order('offer.release.id')
            maxResults(1)
        }

        then:
        quote.name in ['C', 'D']
        !joinsRelease()
    }

    void 'a #api sorted by offer.release.id #form returns the quotes in the order of their release without joining the release'() {
        when:
        final result = inReleaseOrder(query)

        then:
        result == (leftJoinSort ? withSetting : withoutSetting)
        !joinsRelease()

        where:
        api                  | form                               | query                                                                                                                  || withoutSetting       | withSetting
        'static list'        | ''                                 | { NestedIdQuote.list(sort: 'offer.release.id') }                                                                      || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'static list'        | 'with max'                         | { NestedIdQuote.list(sort: 'offer.release.id', max: 10) }                                                             || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'static list'        | 'with a left join of offer'        | { NestedIdQuote.list(sort: 'offer.release.id', fetch: [offer: JoinType.LEFT]) }                                       || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'static list'        | 'with a join fetch of offer'       | { NestedIdQuote.list(sort: 'offer.release.id', fetch: [offer: 'join']) }                                              || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'where query'        | ''                                 | { NestedIdQuote.where { status == 'OK' }.list(sort: 'offer.release.id') }                                             || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'where query'        | 'with max'                         | { NestedIdQuote.where { status == 'OK' }.list(sort: 'offer.release.id', max: 10) }                                    || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'where query'        | 'with a left join of offer'        | { NestedIdQuote.where { status == 'OK' }.join('offer', JoinType.LEFT).list(sort: 'offer.release.id') }                || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'where query'        | 'with a left join fetch of offer'  | { NestedIdQuote.where { status == 'OK' }.list(sort: 'offer.release.id', fetch: [offer: JoinType.LEFT]) }              || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'where query'        | 'through an alias o of the offer'  | { NestedIdQuote.where { def o = offer; o.state == 'OK' }.list(sort: 'o.release.id') }                                 || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'detached criteria'  | ''                                 | { new DetachedCriteria(NestedIdQuote).list(sort: 'offer.release.id') }                                                || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'detached criteria'  | 'with max'                         | { new DetachedCriteria(NestedIdQuote).list(sort: 'offer.release.id', max: 10) }                                       || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'detached criteria'  | 'with a left join of offer'        | { new DetachedCriteria(NestedIdQuote).join('offer', JoinType.LEFT).list(sort: 'offer.release.id') }                   || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
        'detached criteria'  | 'with an alias offer'              | { new DetachedCriteria(NestedIdQuote).build { createAlias('offer', 'offer') }.list(sort: 'offer.release.id') }        || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'detached criteria'  | 'through an alias o of the offer'  | { new DetachedCriteria(NestedIdQuote).build { createAlias('offer', 'o') }.list(sort: 'o.release.id') }                || ['C', 'B', 'A']      | ['C', 'B', 'A']
        'dynamic finder'     | ''                                 | { NestedIdQuote.findAllByStatus('OK', [sort: 'offer.release.id']) }                                                   || ['C', 'B', 'A']      | ['C', 'D', 'B', 'A']
        'dynamic finder'     | 'with a left join fetch of offer'  | { NestedIdQuote.findAllByStatus('OK', [sort: 'offer.release.id', fetch: [offer: JoinType.LEFT]]) }                    || ['C', 'D', 'B', 'A'] | ['C', 'D', 'B', 'A']
    }

    void 'a paged criteria query with a left join alias of offer, other criteria and order(offer.release.id) keeps the quote whose offer has no release'() {
        when:
        final page = NestedIdQuote.createCriteria().list(max: 10, offset: 0) {
            createAlias('offer', 'offer', 1)
            eq('status', 'OK')
            'in'('offer.state', ['OK'])
            order('offer.release.id', 'asc')
            order('id', 'desc')
        }

        then:
        page*.name == ['C', 'B', 'A']
        page.totalCount == 3
        !joinsRelease()
    }

    void 'an order by offer.release.id uses the left join of an alias of the release'() {
        when: 'the query joins the release itself, the order reads its identifier through that join'
        final result = inReleaseOrder {
            NestedIdQuote.createCriteria().list {
                createAlias('offer', 'offer', 1)
                createAlias('offer.release', 'r', 1)
                order('offer.release.id')
            }
        }

        then:
        result == ['C', 'D', 'B', 'A']
        joinsRelease()
    }

    void 'a criteria query #form returns the quotes in the order of the name of their release'() {
        when:
        final result = inReleaseOrder(query)

        then: 'the release is joined for its name, with an inner join unless the setting asks for a left join'
        result == (leftJoinSort ? withSetting : withoutSetting)
        joinsRelease()

        where:
        form                                                         | query                                                                                                            || withoutSetting | withSetting
        'with order(offer.release.name)'                             | { NestedIdQuote.createCriteria().list { order('offer.release.name') } }                                         || ['B', 'A']     | ['C', 'D', 'B', 'A']
        'with an alias offer and order(offer.release.name)'          | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer'); order('offer.release.name') } }         || ['B', 'A']     | ['C', 'B', 'A']
        'with a left join alias offer and order(offer.release.name)' | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); order('offer.release.name') } }      || ['B', 'A']     | ['C', 'D', 'B', 'A']
        'with a left join alias o and order(o.release.name)'         | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', 1); order('o.release.name') } }              || ['B', 'A']     | ['C', 'D', 'B', 'A']
        'with an offer block and order(offer.release.name)'          | { NestedIdQuote.createCriteria().list { offer { }; order('offer.release.name') } }                              || ['B', 'A']     | ['C', 'B', 'A']
        'with a left join of offer and order(offer.release.name)'    | { NestedIdQuote.createCriteria().list { join('offer', JoinType.LEFT); order('offer.release.name') } }          || ['B', 'A']     | ['C', 'D', 'B', 'A']
        'static list sorted by offer.release.name'                   | { NestedIdQuote.list(sort: 'offer.release.name') }                                                              || ['B', 'A']     | ['C', 'D', 'B', 'A']
        'where query sorted by offer.release.name'                   | { NestedIdQuote.where { status == 'OK' }.list(sort: 'offer.release.name') }                                     || ['B', 'A']     | ['C', 'D', 'B', 'A']
        'detached criteria sorted by offer.release.name'             | { new DetachedCriteria(NestedIdQuote).list(sort: 'offer.release.name') }                                        || ['B', 'A']     | ['C', 'D', 'B', 'A']
    }

    void 'a criteria query #form returns the quotes in the order of their offer'() {
        expect: 'the identifier of the offer is read from the foreign key, or from the join of the offer'
        query.call()*.name == names

        where:
        form                                                      | query                                                                                                     || names
        'with order(offer.id)'                                    | { NestedIdQuote.createCriteria().list { order('offer.id') } }                                            || ['D', 'A', 'B', 'C']
        'with an alias offer and order(offer.id)'                 | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer'); order('offer.id') } }            || ['A', 'B', 'C']
        'with a left join alias offer and order(offer.id)'        | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', 1); order('offer.id') } }         || ['D', 'A', 'B', 'C']
        'with a left join alias o and order(o.id)'                | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', 1); order('o.id') } }                 || ['D', 'A', 'B', 'C']
        'with an offer block and order(offer.id)'                 | { NestedIdQuote.createCriteria().list { offer { }; order('offer.id') } }                                 || ['A', 'B', 'C']
        'with a left join of offer and order(offer.id)'           | { NestedIdQuote.createCriteria().list { join('offer', JoinType.LEFT); order('offer.id') } }             || ['D', 'A', 'B', 'C']
        'static list sorted by offer.id'                          | { NestedIdQuote.list(sort: 'offer.id') }                                                                 || ['D', 'A', 'B', 'C']
        'where query sorted by offer.id'                          | { NestedIdQuote.where { status == 'OK' }.list(sort: 'offer.id') }                                        || ['D', 'A', 'B', 'C']
        'detached criteria sorted by offer.id'                    | { new DetachedCriteria(NestedIdQuote).list(sort: 'offer.id') }                                           || ['D', 'A', 'B', 'C']
    }

    /**
     * A {@code jakarta.persistence.criteria.JoinType} given to {@code createAlias} is ignored, so an alias named like
     * the association does not join the offer with the left join it asks for, and the quote without an offer is left
     * out while the setting is disabled. With the setting, the left join of the sort keeps it, as the next feature
     * shows.
     *
     * @see <a href="https://github.com/apache/grails-core/issues/17394">#17394</a>
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17394')
    @Requires({ !instance.leftJoinSort })
    void 'a criteria query with a left join alias offer given as a JoinType #form keeps the quote without an offer'() {
        when:
        final result = inReleaseOrder(query)

        then: 'the rows of createAlias(offer, offer, 1)'
        result == ['C', 'D', 'B', 'A']
        !joinsRelease()

        where:
        form                                    | query
        'and order(offer.release.id)'           | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', JoinType.LEFT); order('offer.release.id') } }
        'with max and order(offer.release.id)'  | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', JoinType.LEFT); order('offer.release.id') } }
        'sorted by offer.release.id'            | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { createAlias('offer', 'offer', JoinType.LEFT) } }
    }

    @Requires({ instance.leftJoinSort })
    void 'a criteria query with a left join alias offer given as a JoinType #form keeps the quote without an offer through the left join of the setting'() {
        when:
        final result = inReleaseOrder(query)

        then:
        result == ['C', 'D', 'B', 'A']
        !joinsRelease()

        where:
        form                                    | query
        'and order(offer.release.id)'           | { NestedIdQuote.createCriteria().list { createAlias('offer', 'offer', JoinType.LEFT); order('offer.release.id') } }
        'with max and order(offer.release.id)'  | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'offer', JoinType.LEFT); order('offer.release.id') } }
        'sorted by offer.release.id'            | { NestedIdQuote.createCriteria().list(sort: 'offer.release.id', max: 10) { createAlias('offer', 'offer', JoinType.LEFT) } }
    }

    /**
     * A {@code jakarta.persistence.criteria.JoinType} given to {@code createAlias} is ignored, so an alias with another
     * name than the association is never created, and an order through it fails with {@code Invalid sort property}.
     *
     * @see <a href="https://github.com/apache/grails-core/issues/17394">#17394</a>
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17394')
    void 'a criteria query with a left join alias o given as a JoinType #form returns the rows of the int join type'() {
        when:
        final result = inReleaseOrder(query)

        then: 'the rows of createAlias(offer, o, 1)'
        result == ['C', 'D', 'B', 'A']
        !joinsRelease()

        where:
        form                                | query
        'and order(o.release.id)'           | { NestedIdQuote.createCriteria().list { createAlias('offer', 'o', JoinType.LEFT); order('o.release.id') } }
        'with max and order(o.release.id)'  | { NestedIdQuote.createCriteria().list(max: 10, offset: 0) { createAlias('offer', 'o', JoinType.LEFT); order('o.release.id') } }
        'sorted by o.release.id'            | { NestedIdQuote.createCriteria().list(sort: 'o.release.id', max: 10) { createAlias('offer', 'o', JoinType.LEFT) } }
    }

    void 'a criteria query with an offer block that names the alias o inside and, and order(o.release.id) returns the rows of createAlias(offer, o)'() {
        when:
        final result = inReleaseOrder {
            NestedIdQuote.createCriteria().list {
                and {
                    offer('o') { }
                }
                order('o.release.id')
            }
        }

        then:
        result == ['C', 'B', 'A']
        !joinsRelease()
    }

    /**
     * An association block that names an alias is accepted only inside {@code and}, {@code or} and {@code not}:
     * outside a junction it fails with a {@code MissingMethodException}.
     *
     * @see <a href="https://github.com/apache/grails-core/issues/17395">#17395</a>
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17395')
    void 'a criteria query with an offer block that names the alias o #form returns the rows of createAlias(offer, o)'() {
        when:
        final result = inReleaseOrder(query)

        then:
        result == ['C', 'B', 'A']
        !joinsRelease()

        where:
        form                       | query
        'and order(o.release.id)'  | { NestedIdQuote.createCriteria().list { offer('o') { }; order('o.release.id') } }
        'sorted by o.release.id'   | { NestedIdQuote.createCriteria().list(sort: 'o.release.id', max: 10) { offer('o') { } } }
    }

    /**
     * A sort of a detached criteria that starts with the alias of the queried class is the sort of the path without the alias, as a
     * where clause reads it.
     *
     * @see <a href="https://github.com/apache/grails-core/issues/17167">#17167</a>
     */
    @Issue('https://github.com/apache/grails-core/issues/17167')
    void 'a detached criteria with the root alias q sorted by #sort returns the quotes in the order of the sort without the alias'() {
        expect: 'the quote without an offer is left out by an inner join of the sort, as it is when the sort has no alias'
        new DetachedCriteria(NestedIdQuote, 'q').list(sort: sort)*.name == (isLeftJoinSort() ? names : names - withoutOffer)

        where:
        sort          || names                     | withoutOffer
        'q.name'      || ['A', 'B', 'C', 'D']      | []
        'q.offer.id'  || ['D', 'A', 'B', 'C']      | ['D']
    }

    /**
     * A sort of a detached criteria that starts with the alias of the queried class is rejected with
     * {@code Invalid sort property}.
     *
     * @see <a href="https://github.com/apache/grails-core/issues/17167">#17167</a>
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17167')
    void 'a detached criteria with the root alias q #form returns the quotes in the order of their release without joining the release'() {
        when:
        final result = inReleaseOrder(query)

        then: 'the rows of the sort without the alias'
        result == (leftJoinSort ? ['C', 'D', 'B', 'A'] : ['C', 'B', 'A'])
        !joinsRelease()

        where:
        form                                     | query
        'sorted by q.offer.release.id'           | { new DetachedCriteria(NestedIdQuote, 'q').list(sort: 'q.offer.release.id') }
        'with max, sorted by q.offer.release.id' | { new DetachedCriteria(NestedIdQuote, 'q').list(sort: 'q.offer.release.id', max: 10) }
    }

    /**
     * Whether a statement of the query joined the release.
     */
    protected boolean joinsRelease() {
        sqlCapture.statements.any { it.toLowerCase().contains('join nested_id_release ') }
    }

    /**
     * Runs the query and returns the names of the quotes it finds, after checking that it returns them in the order
     * of the release of their offer, a quote without a release first, and that a page counts them all. The quotes
     * without a release come out in the order of their names, since the query leaves their order to the database.
     */
    protected static List<String> inReleaseOrder(Closure<List<NestedIdQuote>> query) {
        final quotes = query.call()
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

    static constraints = {
        offer nullable: true
    }
}

@Entity
class NestedIdOffer {
    String state
    NestedIdRelease release

    static constraints = {
        release nullable: true
    }
}

@Entity
class NestedIdRelease {
    String name
}

class NestedIdSqlCapture implements StatementInspector {
    final List<String> statements = Collections.synchronizedList([])

    @Override
    String inspect(String sql) {
        statements.add(sql)
        sql
    }
}

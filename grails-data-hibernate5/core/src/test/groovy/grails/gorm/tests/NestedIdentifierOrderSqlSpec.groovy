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

import grails.gorm.hibernate.HibernateEntity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.Specification

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne

/**
 * The SQL of a criteria query that sorts by the identifier of an association after an alias of the Hibernate
 * criteria, as {@code offer.release.id}: the order reads the foreign key that the aliased class has and does not
 * join the association, with and without the {@code grails.gorm.leftJoinAssociationSort} setting. Hibernate reads
 * the identifier from the foreign key under the name of the identifier property and under the name {@code id}, also
 * for a GORM entity that gives its identifier another name. A foreign key that refers to a unique key of the
 * associated class does not hold the identifier, so that association is joined for the order. It holds that unique
 * key, which an order reads from it without a join.
 */
class NestedIdentifierOrderSqlSpec extends Specification {

    private final SqlCapture sqlCapture = new SqlCapture()

    private HibernateDatastore createDatastore(boolean leftJoinSort) {
        Map config = [
                'dataSource.url'                               : "jdbc:h2:mem:nestedIdOrderSql${leftJoinSort};LOCK_TIMEOUT=10000".toString(),
                'hibernate.hbm2ddl.auto'                       : 'create-drop',
                'hibernate.session_factory.statement_inspector': sqlCapture,
                'grails.gorm.leftJoinAssociationSort'          : leftJoinSort,
        ]
        final datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config),
                NestedIdQuote, NestedIdOffer, NestedIdRelease, NestedIdKeyedRelease, NestedIdCompositeRelease, NestedIdJpaQuote, NestedIdJpaOffer, NestedIdJpaRelease, NestedIdJpaEdition)
        NestedIdQuote.withTransaction {
            final first = new NestedIdRelease(name: 'R1').save(failOnError: true)
            final second = new NestedIdRelease(name: 'R2').save(failOnError: true)
            final firstKeyed = new NestedIdKeyedRelease(name: 'K1').save(failOnError: true)
            final secondKeyed = new NestedIdKeyedRelease(name: 'K2').save(failOnError: true)
            new NestedIdQuote(name: 'A', status: 'OK', offer: new NestedIdOffer(state: 'OK', release: second, renamedRelease: secondKeyed).save(failOnError: true)).save(failOnError: true)
            new NestedIdQuote(name: 'B', status: 'OK', offer: new NestedIdOffer(state: 'OK', release: first, renamedRelease: firstKeyed).save(failOnError: true)).save(failOnError: true)
            new NestedIdQuote(name: 'C', status: 'OK', offer: new NestedIdOffer(state: 'OK').save(failOnError: true)).save(failOnError: true)
            new NestedIdQuote(name: 'D', status: 'OK').save(failOnError: true, flush: true)
        }
        NestedIdJpaQuote.withTransaction {
            final firstRelease = new NestedIdJpaRelease(name: 'R1').save(validate: false, flush: true)
            final secondRelease = new NestedIdJpaRelease(name: 'R2').save(validate: false, flush: true)
            final firstEdition = new NestedIdJpaEdition(code: 'E2').save(validate: false, flush: true)
            final secondEdition = new NestedIdJpaEdition(code: 'E1').save(validate: false, flush: true)
            new NestedIdJpaQuote(name: 'A', offer: new NestedIdJpaOffer(release: secondRelease, edition: secondEdition).save(validate: false, flush: true)).save(validate: false, flush: true)
            new NestedIdJpaQuote(name: 'B', offer: new NestedIdJpaOffer(release: firstRelease, edition: firstEdition).save(validate: false, flush: true)).save(validate: false, flush: true)
            new NestedIdJpaQuote(name: 'C', offer: new NestedIdJpaOffer().save(validate: false, flush: true)).save(validate: false, flush: true)
            new NestedIdJpaQuote(name: 'D').save(validate: false, flush: true)
        }
        datastore
    }

    void 'with leftJoinAssociationSort #leftJoinSort, a criteria query with a Hibernate left join alias offer, the arguments #arguments and order(#path) reads the foreign key of the offer and does not join the release'() {
        given:
        final datastore = createDatastore(leftJoinSort)
        sqlCapture.statements.clear()

        when:
        List<String> names = null
        Integer total = null
        NestedIdQuote.withTransaction {
            final Closure criteria = {
                createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
                order(path)
            }
            final List<NestedIdQuote> quotes = arguments ? NestedIdQuote.createCriteria().list(arguments, criteria) : NestedIdQuote.createCriteria().list(criteria)
            total = arguments ? quotes.totalCount : quotes.size()
            names = quotes*.name
        }
        final select = sqlCapture.statements*.toLowerCase().find { it.contains(' order by ') }

        then:
        names.sort(false) == ['A', 'B', 'C', 'D']
        names[2..3] == ['B', 'A']
        total == 4
        (select =~ /order by offer\d+_\.${column} asc/).find()
        !select.contains(' join nested_id_release ')
        !select.contains(' join nested_id_keyed_release ')

        cleanup:
        datastore?.close()

        where:
        [leftJoinSort, path, arguments] << [
                [false, true],
                ['offer.release.id', 'offer.renamedRelease.id', 'offer.renamedRelease.releaseKey'],
                [[:], [max: 10, offset: 0]]
        ].combinations()
        column = path.startsWith('offer.release.') ? 'release_id' : 'renamed_release_id'
    }

    void 'with leftJoinAssociationSort #leftJoinSort, a criteria query with #form reads the foreign key of that identifier and does not join the association'() {
        given:
        final datastore = createDatastore(leftJoinSort)
        sqlCapture.statements.clear()

        when:
        NestedIdQuote.withTransaction {
            NestedIdQuote.createCriteria().list(criteria)
        }
        final select = sqlCapture.statements*.toLowerCase().find { it.contains(' order by ') }

        then:
        (select =~ orderBy).find()
        !select.contains(' join nested_id_keyed_release ')
        !select.contains(' join nested_id_composite_release ')

        cleanup:
        datastore?.close()

        where:
        [leftJoinSort, [form, criteria, orderBy]] << [
                [false, true],
                [
                        ['order(renamed.id)', { order('renamed.id') }, /order by this_\.renamed_id asc/],
                        ['order(composite.id)', { order('composite.id') }, /order by this_\.\w*code asc, this_\.\w*revision asc/],
                        ['order(composite.code)', { order('composite.code') }, /order by this_\.\w*code asc$/],
                        ['a left join alias o and order(o.renamedRelease.id)', { createAlias('offer', 'o', 1); order('o.renamedRelease.id') }, /order by o1_\.renamed_release_id asc/],
                        ['a left join alias o and order(o.composite.id)', { createAlias('offer', 'o', 1); order('o.composite.id') }, /order by o1_\.\w*code asc, o1_\.\w*revision asc/]
                ]
        ].combinations()
    }

    void 'with leftJoinAssociationSort #leftJoinSort, a criteria query on JPA entities with a Hibernate left join alias offer, the arguments #arguments and order(#path) reads #reads'() {
        given:
        final datastore = createDatastore(leftJoinSort)
        sqlCapture.statements.clear()

        when:
        List<String> names = null
        List<String> releases = null
        Integer total = null
        NestedIdJpaQuote.withTransaction {
            final Closure criteria = {
                createAlias('offer', 'offer', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN)
                order(path)
            }
            final List<NestedIdJpaQuote> quotes = arguments ? NestedIdJpaQuote.createCriteria().list(arguments, criteria) : NestedIdJpaQuote.createCriteria().list(criteria)
            total = arguments ? quotes.totalCount : quotes.size()
            releases = quotes.collect { it.offer?.release?.name ?: '' }
            names = quotes.sort(false) { NestedIdJpaQuote quote -> "${quote.offer?.release?.name ?: ''} ${quote.name}".toString() }*.name
        }
        final select = sqlCapture.statements*.toLowerCase().find { it.contains(' order by ') }

        then: 'the quotes come in the order of the identifier of the release and of the edition of their offer, which is the same, and the reverse of the order of the codes of the editions'
        names == expected
        releases == releases.sort(false)
        total == expected.size()

        and: 'the order reads the foreign key of the offer, without a join, when the foreign key holds the identifier'
        (select =~ /order by offer\d+_\.release_key asc/).find() == (reads == 'the foreign key')
        select.contains(" join ${joined} ") == (reads != 'the foreign key')

        and: 'and the identifier of the joined class, not the unique key that the foreign key holds, when it does not'
        (select =~ /join nestedidjpaedition (\w+) on .* order by \1\.id asc/).find() == (reads != 'the foreign key')

        cleanup:
        datastore?.close()

        where:
        leftJoinSort | path                       | arguments              | joined               || reads             | expected
        false        | 'offer.release.id'         | [:]                    | 'nestedidjparelease' || 'the foreign key' | ['C', 'D', 'B', 'A']
        false        | 'offer.release.id'         | [max: 10, offset: 0]   | 'nestedidjparelease' || 'the foreign key' | ['C', 'D', 'B', 'A']
        false        | 'offer.release.releaseKey' | [:]                    | 'nestedidjparelease' || 'the foreign key' | ['C', 'D', 'B', 'A']
        false        | 'offer.edition.id'         | [:]                    | 'nestedidjpaedition' || 'the joined class' | ['B', 'A']
        false        | 'offer.edition.id'         | [max: 10, offset: 0]   | 'nestedidjpaedition' || 'the joined class' | ['B', 'A']
        true         | 'offer.release.id'         | [:]                    | 'nestedidjparelease' || 'the foreign key' | ['C', 'D', 'B', 'A']
        true         | 'offer.release.id'         | [max: 10, offset: 0]   | 'nestedidjparelease' || 'the foreign key' | ['C', 'D', 'B', 'A']
        true         | 'offer.release.releaseKey' | [:]                    | 'nestedidjparelease' || 'the foreign key' | ['C', 'D', 'B', 'A']
        true         | 'offer.edition.id'         | [:]                    | 'nestedidjpaedition' || 'the joined class' | ['C', 'D', 'B', 'A']
        true         | 'offer.edition.id'         | [max: 10, offset: 0]   | 'nestedidjpaedition' || 'the joined class' | ['C', 'D', 'B', 'A']
    }

    void 'with leftJoinAssociationSort #leftJoinSort, a criteria query on a JPA entity with the arguments #arguments and order(edition.code) reads the unique key from the foreign key and does not join the edition'() {
        given:
        final datastore = createDatastore(leftJoinSort)
        sqlCapture.statements.clear()

        when:
        List<String> codes = null
        Integer total = null
        NestedIdJpaOffer.withTransaction {
            final Closure criteria = {
                order('edition.code')
            }
            final List<NestedIdJpaOffer> offers = arguments ? NestedIdJpaOffer.createCriteria().list(arguments, criteria) : NestedIdJpaOffer.createCriteria().list(criteria)
            total = arguments ? offers.totalCount : offers.size()
            codes = offers.collect { it.edition?.code }
        }
        final select = sqlCapture.statements*.toLowerCase().find { it.contains(' order by ') }

        then: 'the offer without an edition is in the result'
        codes == [null, 'E1', 'E2']
        total == 3
        (select =~ /order by this_\.edition_code asc/).find()
        !select.contains(' join ')

        cleanup:
        datastore?.close()

        where:
        [leftJoinSort, arguments] << [[false, true], [[:], [max: 10]]].combinations()
    }

    static class SqlCapture implements StatementInspector {

        final List<String> statements = Collections.synchronizedList(new ArrayList<String>())

        @Override
        String inspect(String sql) {
            statements.add(sql)
            sql
        }
    }
}

@Entity
class NestedIdJpaQuote implements HibernateEntity<NestedIdJpaQuote> {
    @Id
    @GeneratedValue
    Long id
    String name
    @ManyToOne(fetch = FetchType.LAZY)
    NestedIdJpaOffer offer
}

@Entity
class NestedIdJpaOffer implements HibernateEntity<NestedIdJpaOffer> {
    @Id
    @GeneratedValue
    Long id
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = 'release_key')
    NestedIdJpaRelease release
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = 'edition_code', referencedColumnName = 'code')
    NestedIdJpaEdition edition
}

@Entity
class NestedIdJpaRelease implements HibernateEntity<NestedIdJpaRelease> {
    @Id
    @GeneratedValue
    Long releaseKey
    String name
}

@Entity
class NestedIdJpaEdition implements HibernateEntity<NestedIdJpaEdition>, Serializable {
    @Id
    @GeneratedValue
    Long id
    @Column(unique = true)
    String code
}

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
package org.grails.orm.hibernate.query

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import org.hibernate.stat.Statistics
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings

/**
 * Public-API integration tests verifying HQL {@code IN (:param)} / {@code IN :param} padded scalar
 * expansion, Hibernate 7 native {@code QueryInterpretationCache} reuse, and edge-case fidelity
 * across {@code executeQuery}, {@code executeUpdate}, {@code findAll}, {@code findAllWithSql},
 * and {@code getAll}.
 */
class HqlInClauseCachingSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    @Shared
    List<Long> allProductIds = []

    @Shared
    List<Long> authorIds = []

    void setupSpec() {
        Map config = [
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'hibernate.generate_statistics': 'true'
        ]
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                HqlInClauseAuthor,
                HqlInClauseProduct
        )
        HqlInClauseAuthor.withTransaction {
            def a1 = new HqlInClauseAuthor(name: 'Author One').save(flush: true, failOnError: true)
            def a2 = new HqlInClauseAuthor(name: 'Author Two').save(flush: true, failOnError: true)
            def a3 = new HqlInClauseAuthor(name: 'Author Three').save(flush: true, failOnError: true)
            authorIds = [a1.id, a2.id, a3.id]
            def authors = [a1, a2, a3]
            def statuses = HqlInClauseStatus.values()

            for (int i = 1; i <= 70; i++) {
                String name = (i == 1) ? 'in (:ids)' : "Product-${i}"
                def product = new HqlInClauseProduct(
                        name: name,
                        altCode: "ALT-${i}",
                        rankNum: i,
                        parentRef: (i <= 10) ? (i + 100L) : (long) i,
                        status: statuses[i % statuses.length],
                        payload: ("bin-${i}".bytes),
                        author: authors[i % authors.size()]
                ).save(flush: true, failOnError: true)
                allProductIds.add(product.id)
            }
        }
    }

    @Unroll
    void "executeQuery with in (:ids) returns exact rows for size #size"() {
        given:
        List<Long> targetIds = allProductIds.subList(0, size)

        when:
        List results = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id, p.name from HqlInClauseProduct p where p.id in (:ids) order by p.id',
                    [ids: targetIds]
            )
        }

        then:
        results.size() == size
        results.collect { it[0] } == targetIds

        where:
        size << [1, 2, 3, 5, 17, 64, 65]
    }

    void "executeQuery supports bare IN :ids, NOT IN, mixed case, and multiline whitespace"() {
        given:
        List<Long> subset = allProductIds.subList(0, 5)
        List<Long> excludeAllButThree = allProductIds.subList(3, allProductIds.size())

        when:
        List bareIn = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id IN :ids order by p.id',
                    [ids: subset]
            )
        }
        List notInParens = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id not in (:ids) order by p.id',
                    [ids: excludeAllButThree]
            )
        }
        List notInBare = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id nOt In :ids order by p.id',
                    [ids: allProductIds.subList(5, allProductIds.size())]
            )
        }
        List multilineIn = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    "select p.id\nfrom HqlInClauseProduct p\nwhere p.id In (\n  :ids\n)\norder by p.id",
                    [ids: subset]
            )
        }

        then:
        bareIn == subset
        notInParens == allProductIds.subList(0, 3)
        notInBare == subset
        multilineIn == subset
    }

    void "executeQuery handles empty list, list containing null, and Object array parameters"() {
        given:
        Long id1 = allProductIds[0]
        Long id2 = allProductIds[1]

        when:
        List emptyResult = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'from HqlInClauseProduct p where p.id in (:ids)',
                    [ids: []]
            )
        }
        List withNullResult = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id in (:ids) order by p.id',
                    [ids: [id1, null, id2]]
            )
        }
        List arrayResult = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id in (:ids) order by p.id',
                    [ids: [id1, id2] as Long[]]
            )
        }

        then:
        emptyResult.isEmpty()
        withNullResult == [id1, id2]
        arrayResult == [id1, id2]
    }

    void "executeQuery binds byte[] scalar parameter without treating it as multi-valued"() {
        given:
        byte[] expectedBytes = 'bin-2'.bytes
        List<Long> candidateIds = allProductIds.subList(0, 5)

        when:
        List results = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.name from HqlInClauseProduct p where p.payload = :data and p.id in (:ids)',
                    [data: expectedBytes, ids: candidateIds]
            )
        }

        then:
        results == ['Product-2']
    }

    void "executeQuery handles entity and enum parameter lists"() {
        when:
        List byAuthors = HqlInClauseProduct.withTransaction {
            List<HqlInClauseAuthor> authors = HqlInClauseAuthor.getAll(authorIds[0], authorIds[1])
            HqlInClauseProduct.executeQuery(
                    'select count(p.id) from HqlInClauseProduct p where p.author in (:authors)',
                    [authors: authors]
            )
        }
        List byStatuses = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select count(p.id) from HqlInClauseProduct p where p.status in (:statuses)',
                    [statuses: [HqlInClauseStatus.ACTIVE, HqlInClauseStatus.ARCHIVED]]
            )
        }

        then:
        byAuthors[0] > 0L
        byStatuses[0] > 0L
        byStatuses[0] < 70L
    }

    void "string literals and block comments containing in (:ids) are never rewritten"() {
        given:
        List<Long> subset = allProductIds.subList(0, 3)

        when:
        List literalAndIn = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    "select p.id from HqlInClauseProduct p where p.name = 'in (:ids)' and p.id in (:ids)",
                    [ids: subset]
            )
        }
        List commentAndIn = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    '/* in (:ids) */ select p.id from HqlInClauseProduct p /* not in (:ids) */ where p.id in (:ids) order by p.id',
                    [ids: subset]
            )
        }

        then:
        literalAndIn == [allProductIds[0]]
        commentAndIn == subset
    }

    void "parameter reused in two IN clauses and multiple distinct IN parameters both work"() {
        given:
        List<Long> ranks = [1L, 2L, 101L]

        when:
        List reusedIn = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.rankNum from HqlInClauseProduct p where p.parentRef in (:refs) or p.id in (:refs) order by p.rankNum',
                    [refs: ranks]
            )
        }
        List multiIn = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id in (:ids) and p.status in (:statuses) order by p.id',
                    [ids: allProductIds.subList(0, 10), statuses: [HqlInClauseStatus.ACTIVE]]
            )
        }

        then:
        reusedIn.contains(1)
        !multiIn.isEmpty()
        multiIn.size() < 10
    }

    void "collision with user parameter named __gorm_in_0_0 and function call LHS both work"() {
        given:
        List<Long> subset = allProductIds.subList(0, 5)

        when:
        List collisionResult = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.rankNum > :__gorm_in_0_0 and p.id in (:ids) order by p.id',
                    [__gorm_in_0_0: 2, ids: subset]
            )
        }
        List coalesceResult = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.altCode from HqlInClauseProduct p where coalesce(p.altCode, p.name) in (:codes) order by p.rankNum',
                    [codes: ['ALT-2', 'ALT-4', 'ALT-6']]
            )
        }
        List gstringResult = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    "select p.id from HqlInClauseProduct p where p.id in (${subset}) order by p.id"
            )
        }

        then:
        collisionResult == allProductIds.subList(2, 5)
        coalesceResult == ['ALT-2', 'ALT-4', 'ALT-6']
        gstringResult == subset
    }

    void "executeUpdate with IN (:ids) executes accurately without rewriting"() {
        given:
        List<Long> tempIds = []
        HqlInClauseProduct.withTransaction {
            HqlInClauseAuthor author = HqlInClauseAuthor.get(authorIds[0])
            for (int i = 1; i <= 3; i++) {
                def p = new HqlInClauseProduct(
                        name: "TempUpd-${i}",
                        altCode: "T-${i}",
                        rankNum: 900 + i,
                        parentRef: 900L + i,
                        status: HqlInClauseStatus.DRAFT,
                        payload: 'tmp'.bytes,
                        author: author
                ).save(flush: true, failOnError: true)
                tempIds.add(p.id)
            }
        }

        when:
        int updated = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeUpdate(
                    'update HqlInClauseProduct p set p.status = :st where p.id in (:ids)',
                    [st: HqlInClauseStatus.ARCHIVED, ids: tempIds]
            )
        }
        int deleted = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeUpdate(
                    'delete from HqlInClauseProduct p where p.id in (:ids)',
                    [ids: tempIds]
            )
        }

        then:
        updated == 3
        deleted == 3
    }

    void "escaped HQL literals in executeQuery and executeUpdate return and delete exact expected rows"() {
        given:
        Long javaLiteralId
        Long doubleQuoteLiteralId
        Long normalId
        HqlInClauseProduct.withTransaction {
            HqlInClauseAuthor author = HqlInClauseAuthor.get(authorIds[0])
            def p1 = new HqlInClauseProduct(
                    name: "a' in (:ids) b",
                    altCode: 'ESC-1',
                    rankNum: 951,
                    parentRef: 951L,
                    status: HqlInClauseStatus.DRAFT,
                    payload: 'e1'.bytes,
                    author: author
            ).save(flush: true, failOnError: true)
            def p2 = new HqlInClauseProduct(
                    name: 'a" in (:ids) b',
                    altCode: 'ESC-2',
                    rankNum: 952,
                    parentRef: 952L,
                    status: HqlInClauseStatus.DRAFT,
                    payload: 'e2'.bytes,
                    author: author
            ).save(flush: true, failOnError: true)
            def p3 = new HqlInClauseProduct(
                    name: 'NormalEscRow',
                    altCode: 'ESC-3',
                    rankNum: 953,
                    parentRef: 953L,
                    status: HqlInClauseStatus.DRAFT,
                    payload: 'e3'.bytes,
                    author: author
            ).save(flush: true, failOnError: true)
            javaLiteralId = p1.id
            doubleQuoteLiteralId = p2.id
            normalId = p3.id
        }
        List<Long> pairJava = [javaLiteralId, normalId]
        List<Long> pairDoubleQuote = [doubleQuoteLiteralId, normalId]

        when:
        List<Long> javaQueryRows = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    "select p.id from HqlInClauseProduct p where p.id in (:ids) and p.name <> j'a\\' in (:ids) b' order by p.id",
                    [ids: pairJava]
            )
        }
        List<Long> doubleQuoteQueryRows = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id in (:ids) and p.name <> "a\\" in (:ids) b" order by p.id',
                    [ids: pairDoubleQuote]
            )
        }
        int deletedCount = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeUpdate(
                    "delete from HqlInClauseProduct p where p.id in (:ids) and p.name <> j'a\\' in (:ids) b'",
                    [ids: pairJava]
            )
        }
        List<Long> remainingIds = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id in (:ids) order by p.id',
                    [ids: [javaLiteralId, doubleQuoteLiteralId, normalId]]
            )
        }

        then:
        javaQueryRows == [normalId]
        doubleQuoteQueryRows == [normalId]
        deletedCount == 1
        remainingIds == [javaLiteralId, doubleQuoteLiteralId]

        cleanup:
        HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeUpdate(
                    'delete from HqlInClauseProduct p where p.id in (:ids)',
                    [ids: [javaLiteralId, doubleQuoteLiteralId, normalId]]
            )
        }
    }

    void "whitespace or block comments between colon and parameter name execute without error"() {
        given:
        List<Long> subset = allProductIds.subList(0, 4)

        when:
        List<Long> spacedColonRows = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id in (:ids) or p.id in (: ids) order by p.id',
                    [ids: subset]
            )
        }
        List<Long> commentedColonRows = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.executeQuery(
                    'select p.id from HqlInClauseProduct p where p.id in (:ids) or p.id in (:/*c*/ids) order by p.id',
                    [ids: subset]
            )
        }

        then:
        spacedColonRows == subset
        commentedColonRows == subset
    }

    void "native SQL findAllWithSql is unaffected by HQL IN expansion"() {
        when:
        List<HqlInClauseProduct> results = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.findAllWithSql(
                    "select * from hql_in_clause_product where rank_num in (1, 2, 3) order by rank_num"
            )
        }

        then:
        results.size() == 3
        results*.rankNum == [1, 2, 3]
    }

    void "Domain.getAll preserves order, duplicates, and missing slots across varying sizes"() {
        given:
        Long missingId = 999_999L
        List<Long> requested = [allProductIds[4], allProductIds[1], missingId, allProductIds[4], allProductIds[0]]

        when:
        List<HqlInClauseProduct> byIterable = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.getAll(requested)
        }
        List<HqlInClauseProduct> byVarargs = HqlInClauseProduct.withTransaction {
            HqlInClauseProduct.getAll(allProductIds[2], allProductIds[0], allProductIds[5])
        }

        then:
        byIterable.size() == 5
        byIterable[0].id == allProductIds[4]
        byIterable[1].id == allProductIds[1]
        byIterable[2] == null
        byIterable[3].id == allProductIds[4]
        byIterable[4].id == allProductIds[0]
        byVarargs*.id == [allProductIds[2], allProductIds[0], allProductIds[5]]
    }

    void "Hibernate Statistics confirms SelectQueryPlan cache hits on IN (:ids), IN :ids, and getAll across varying sizes"() {
        given:
        Statistics stats = datastore.sessionFactory.statistics
        List<List<Long>> varyingLists = [
                allProductIds.subList(0, 5),
                allProductIds.subList(0, 10),
                allProductIds.subList(0, 12),
                allProductIds.subList(0, 20),
                allProductIds.subList(0, 24)
        ]
        String inParensHql = 'select p.id, p.name from HqlInClauseProduct p where p.id in (:ids)'
        String bareInHql = 'select p.id, p.name from HqlInClauseProduct p where p.id IN :ids'

        when: "warming up the bounded power-of-2 buckets (8, 16, 32)"
        HqlInClauseProduct.withTransaction {
            varyingLists.each { List<Long> ids ->
                assert HqlInClauseProduct.executeQuery(inParensHql, [ids: ids]).size() == ids.size()
                assert HqlInClauseProduct.executeQuery(bareInHql, [ids: ids]).size() == ids.size()
                assert HqlInClauseProduct.getAll(ids).size() == ids.size()
            }
        }
        stats.clear()

        int iterations = 25
        HqlInClauseProduct.withTransaction {
            for (int i = 0; i < iterations; i++) {
                List<Long> ids = varyingLists[i % varyingLists.size()]
                assert HqlInClauseProduct.executeQuery(inParensHql, [ids: ids]).size() == ids.size()
                assert HqlInClauseProduct.executeQuery(bareInHql, [ids: ids]).size() == ids.size()
                assert HqlInClauseProduct.getAll(ids).size() == ids.size()
            }
        }

        then: "every execution hits both SQM interpretation cache AND SelectQueryPlan cache (2 hits per execution, 0 misses)"
        int totalExecutions = iterations * 3
        stats.queryPlanCacheMissCount == 0L
        stats.queryPlanCacheHitCount == totalExecutions * 2L
    }
}

enum HqlInClauseStatus {
    DRAFT,
    ACTIVE,
    ARCHIVED
}

@Entity
class HqlInClauseAuthor implements HibernateEntity<HqlInClauseAuthor> {
    String name
}

@Entity
class HqlInClauseProduct implements HibernateEntity<HqlInClauseProduct> {
    String name
    String altCode
    Integer rankNum
    Long parentRef
    HqlInClauseStatus status
    byte[] payload
    HqlInClauseAuthor author
}

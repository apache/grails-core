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

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.util.UUID

import groovy.transform.CompileStatic
import jakarta.persistence.criteria.JoinType

import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.jdbc.datasource.DriverManagerDataSource
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore

/**
 * The {@code timeout} argument of a static {@code list}, {@code findWhere} and {@code findAllWhere} reaches the JDBC
 * statement with and without a requested join type: a session that gives every query a timeout of one second, an
 * omitted timeout takes it, an explicit zero takes its place, and a positive timeout wins, also inside a transaction
 * with a timeout. The {@code fetchSize} argument and hint of these calls reach the JDBC statement as well, with and
 * without a sort.
 */
class RequestedJoinTimeoutSpec extends Specification {

    @Shared
    private Connection databaseConnection

    @Shared
    private RequestedJoinTimeoutRecordingDataSource recordingDataSource

    @Shared
    private HibernateDatastore datastore

    void setupSpec() {
        String url = "jdbc:h2:mem:requestedJoinTimeout${UUID.randomUUID().toString().replace('-', '')};LOCK_TIMEOUT=10000".toString()
        DriverManagerDataSource target = new DriverManagerDataSource(url, 'sa', '')
        target.setDriverClassName('org.h2.Driver')
        // keeps the in-memory database open for the whole spec
        databaseConnection = target.getConnection()
        recordingDataSource = new RequestedJoinTimeoutRecordingDataSource(target)
        Map configuration = [
                'dataSource.url': url,
                'dataSource.dbCreate': 'create-drop',
                'dataSource.dialect': H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop',
                'hibernate.flush.mode': 'COMMIT',
                'hibernate.cache.queries': false,
                'hibernate.cache.use_query_cache': false,
                'hibernate.cache.use_second_level_cache': false
        ]
        datastore = new HibernateDatastore(recordingDataSource, DatastoreUtils.createPropertyResolver(configuration),
                new DefaultApplicationEventPublisher(), RequestedJoinTimeoutAuthor, RequestedJoinTimeoutBook)

        RequestedJoinTimeoutBook.withNewSession {
            RequestedJoinTimeoutBook.withNewTransaction {
                RequestedJoinTimeoutAuthor author = new RequestedJoinTimeoutAuthor(name: 'Timeout author').save(failOnError: true)
                new RequestedJoinTimeoutBook(title: 'Timeout book', author: author).save(failOnError: true, flush: true)
            }
        }
    }

    void cleanupSpec() {
        try {
            datastore?.close()
        }
        finally {
            databaseConnection?.close()
        }
    }

    @Unroll
    void '#api with requestedLeft=#requestedLeft and timeout #setting executes with JDBC timeout #expectedTimeout'() {
        given:
        Map arguments = requestedLeft ? [fetch: [author: JoinType.LEFT]] : [:]
        if (setting != 'omitted') {
            arguments.timeout = setting == 'zero' ? 0 : 3
        }
        List<String> titles = []
        List<RequestedJoinTimeoutObservation> executions = []

        when: 'a new session gives every query a timeout of one second, and the call reads the book'
        RequestedJoinTimeoutBook.withNewSession {
            RequestedJoinTimeoutBook.withNewTransaction {
                RequestedJoinTimeoutBook.withSession { Session session ->
                    session.setProperty('jakarta.persistence.query.timeout', 1000)
                    recordingDataSource.startRecording()
                    try {
                        titles = runQuery(api, arguments).collect { RequestedJoinTimeoutBook book -> book.title }
                    }
                    finally {
                        executions = recordingDataSource.stopRecording()
                    }
                }
            }
        }
        List<RequestedJoinTimeoutObservation> bookStatements = executions.findAll { RequestedJoinTimeoutObservation execution ->
            execution.sql.toLowerCase(Locale.ROOT).contains('from requested_join_timeout_book ')
        }

        then: 'the statement that reads the book was executed with a timeout that was set on it'
        titles == ['Timeout book']
        bookStatements.size() == 1
        bookStatements.every { !it.timeoutAssignments.empty }
        bookStatements.collect { it.timeoutAssignments.last() } == [expectedTimeout]
        bookStatements*.timeoutAtExecution == [expectedTimeout]

        where:
        [api, requestedLeft, setting] << [
                ['list', 'findWhere', 'findAllWhere'],
                [false, true],
                ['omitted', 'zero', 'positive']
        ].combinations()
        expectedTimeout = setting == 'omitted' ? 1 : setting == 'zero' ? 0 : 3
    }

    /**
     * A sorted {@code findWhere} and {@code findAllWhere} without a join type run as a criteria query, which existed
     * on 8.0.x: an omitted timeout takes the one second of the session and a positive timeout wins, as without a sort.
     * A sorted static {@code list} runs its HQL query, and its timeout of zero takes the place of the session's too.
     */
    @Unroll
    void 'sorted #api with timeout #setting executes with JDBC timeout #expectedTimeout'() {
        given:
        Map arguments = [sort: 'title']
        if (setting != 'omitted') {
            arguments.timeout = setting == 'zero' ? 0 : 3
        }

        when:
        Map observed = observe(api, arguments, true)

        then:
        [titles: observed.titles, failure: observed.failure, statements: observed.statements.size(),
         lastAssignment: observed.statements.collect { it.timeoutAssignments ? it.timeoutAssignments.last() : null },
         atExecution: observed.statements*.timeoutAtExecution] ==
                [titles: ['Timeout book'], failure: null, statements: 1, lastAssignment: [expectedTimeout],
                 atExecution: [expectedTimeout]]

        where:
        api            | setting    || expectedTimeout
        'findWhere'    | 'omitted'  || 1
        'findWhere'    | 'positive' || 3
        'findAllWhere' | 'omitted'  || 1
        'findAllWhere' | 'positive' || 3
        'list'         | 'omitted'  || 1
        'list'         | 'zero'     || 0
        'list'         | 'positive' || 3
    }

    /**
     * The sorted {@code findWhere} and {@code findAllWhere} of the feature above with a join type for the author,
     * {@code fetch: [author: JoinType.LEFT]}: an omitted timeout takes the one second of the session and a positive
     * timeout wins, as without a join type and as on 8.0.x (847e06d5f92). GORM for Hibernate 5 sets no timeout on the
     * statement for an omitted one, as for the calls without a sort (the specification of the same name of its module).
     */
    @Unroll
    void 'sorted #api with a join type and timeout #setting executes with JDBC timeout #expectedTimeout'() {
        given:
        Map arguments = [sort: 'title', fetch: [author: JoinType.LEFT]]
        if (setting != 'omitted') {
            arguments.timeout = 3
        }

        when:
        Map observed = observe(api, arguments, true)

        then:
        [titles: observed.titles, failure: observed.failure, statements: observed.statements.size(),
         lastAssignment: observed.statements.collect { it.timeoutAssignments ? it.timeoutAssignments.last() : null },
         atExecution: observed.statements*.timeoutAtExecution] ==
                [titles: ['Timeout book'], failure: null, statements: 1, lastAssignment: [expectedTimeout],
                 atExecution: [expectedTimeout]]

        where:
        api            | setting    || expectedTimeout
        'findWhere'    | 'omitted'  || 1
        'findWhere'    | 'positive' || 3
        'findAllWhere' | 'omitted'  || 1
        'findAllWhere' | 'positive' || 3
    }

    /**
     * A sorted {@code findWhere} and {@code findAllWhere} with {@code timeout: 0} execute with a JDBC timeout of zero,
     * which takes the place of the one second of the session, as the same call without a sort does, and as GORM for
     * Hibernate 5 does with and without a sort. Hibernate 7 leaves a timeout that is not positive out of the criteria
     * query of the sorted call, so the statement takes the timeout of the session.
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17337')
    @Unroll
    void 'sorted #api with timeout zero executes with JDBC timeout 0'() {
        when:
        Map observed = observe(api, [sort: 'title', timeout: 0], true)

        then:
        [titles: observed.titles, failure: observed.failure, statements: observed.statements.size(),
         lastAssignment: observed.statements.collect { it.timeoutAssignments ? it.timeoutAssignments.last() : null },
         atExecution: observed.statements*.timeoutAtExecution] ==
                [titles: ['Timeout book'], failure: null, statements: 1, lastAssignment: [0], atExecution: [0]]

        where:
        api << ['findWhere', 'findAllWhere']
    }

    /**
     * The sorted calls of the feature above with a join type for the author: {@code timeout: 0} executes with a JDBC
     * timeout of zero, as the same call without a sort does, and as GORM for Hibernate 5 does with and without a sort.
     * Hibernate 7 runs the sorted call with a join type as the sorted call without one, as on 8.0.x (847e06d5f92), and
     * leaves the timeout of zero out of its criteria query, so the statement takes the one second of the session.
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17337')
    @Unroll
    void 'sorted #api with a join type and timeout zero executes with JDBC timeout 0'() {
        when:
        Map observed = observe(api, [sort: 'title', fetch: [author: JoinType.LEFT], timeout: 0], true)

        then:
        [titles: observed.titles, failure: observed.failure, statements: observed.statements.size(),
         lastAssignment: observed.statements.collect { it.timeoutAssignments ? it.timeoutAssignments.last() : null },
         atExecution: observed.statements*.timeoutAtExecution] ==
                [titles: ['Timeout book'], failure: null, statements: 1, lastAssignment: [0], atExecution: [0]]

        where:
        api << ['findWhere', 'findAllWhere']
    }

    /**
     * {@code findWhere} and {@code findAllWhere}, with and without a sort and a join type for the author, inside a
     * transaction with a timeout of thirty seconds: an omitted timeout takes what is left of the timeout of the
     * transaction, a positive timeout wins, and without a sort a timeout of zero takes its place. These are the values
     * of 8.0.x (847e06d5f92) and of GORM for Hibernate 5; the sorted calls with a timeout of zero are the feature below.
     */
    @Unroll
    void '#api with sorted=#sorted, a join type #typedFetch and timeout #setting in a transaction with a timeout executes with #expected'() {
        given:
        Map arguments = sorted ? [sort: 'title'] : [:]
        if (typedFetch) {
            arguments.fetch = [author: JoinType.LEFT]
        }
        if (setting != 'omitted') {
            arguments.timeout = setting == 'zero' ? 0 : 3
        }

        when:
        Map observed = observeInTransactionWithTimeout(api, arguments)

        then:
        [titles: observed.titles, failure: observed.failure, statements: observed.statements.size(),
         atExecution: observed.statements.collect { transactionTimeoutOf(it.timeoutAtExecution) }] ==
                [titles: ['Timeout book'], failure: null, statements: 1, atExecution: [expected]]

        where:
        api            | sorted | typedFetch | setting    || expected
        'findWhere'    | false  | false      | 'omitted'  || 'the transaction'
        'findWhere'    | false  | false      | 'zero'     || 0
        'findWhere'    | false  | false      | 'positive' || 3
        'findWhere'    | false  | true       | 'omitted'  || 'the transaction'
        'findWhere'    | false  | true       | 'zero'     || 0
        'findWhere'    | false  | true       | 'positive' || 3
        'findWhere'    | true   | false      | 'omitted'  || 'the transaction'
        'findWhere'    | true   | false      | 'positive' || 3
        'findWhere'    | true   | true       | 'omitted'  || 'the transaction'
        'findWhere'    | true   | true       | 'positive' || 3
        'findAllWhere' | false  | false      | 'omitted'  || 'the transaction'
        'findAllWhere' | false  | false      | 'zero'     || 0
        'findAllWhere' | false  | false      | 'positive' || 3
        'findAllWhere' | false  | true       | 'omitted'  || 'the transaction'
        'findAllWhere' | false  | true       | 'zero'     || 0
        'findAllWhere' | false  | true       | 'positive' || 3
        'findAllWhere' | true   | false      | 'omitted'  || 'the transaction'
        'findAllWhere' | true   | false      | 'positive' || 3
        'findAllWhere' | true   | true       | 'omitted'  || 'the transaction'
        'findAllWhere' | true   | true       | 'positive' || 3
    }

    /**
     * A sorted {@code findWhere} and {@code findAllWhere}, with and without a join type for the author, with
     * {@code timeout: 0} inside a transaction with a timeout execute with a JDBC timeout of zero, as the same calls
     * without a sort do, and as GORM for Hibernate 5 does with and without a sort. Hibernate 7 leaves the timeout of zero
     * out of the criteria query of a sorted call, as on 8.0.x (847e06d5f92), so the statement takes what is left of the
     * timeout of the transaction.
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17337')
    @Unroll
    void 'sorted #api with a join type #typedFetch and timeout zero in a transaction with a timeout executes with JDBC timeout 0'() {
        given:
        Map arguments = [sort: 'title', timeout: 0]
        if (typedFetch) {
            arguments.fetch = [author: JoinType.LEFT]
        }

        when:
        Map observed = observeInTransactionWithTimeout(api, arguments)

        then:
        [titles: observed.titles, failure: observed.failure, statements: observed.statements.size(),
         atExecution: observed.statements.collect { transactionTimeoutOf(it.timeoutAtExecution) }] ==
                [titles: ['Timeout book'], failure: null, statements: 1, atExecution: [0]]

        where:
        api            | typedFetch
        'findWhere'    | false
        'findWhere'    | true
        'findAllWhere' | false
        'findAllWhere' | true
    }

    /**
     * The {@code fetchSize} argument reaches the JDBC statement with and without a sort, as with GORM for Hibernate 5:
     * a fetch size of zero is set on the statement, and H2 rejects a negative one. The {@code org.hibernate.fetchSize}
     * hint reaches the statement of {@code findWhere} and {@code findAllWhere} as their HQL query hands it to the
     * driver, except that a sorted call without a join type leaves out a hint that is not positive, as on 8.0.x: GORM
     * for Hibernate 5 reads no fetch size hint there. The HQL query of a static {@code list} does not read the hint.
     */
    @Unroll
    void '#api with sorted=#sorted and the fetch size #fetchSize as the #source sets #expectedFetchSizes or fails with #expectedFailure'() {
        given:
        Map arguments = sorted ? [sort: 'title'] : [:]
        arguments.put(source == 'argument' ? 'fetchSize' : 'org.hibernate.fetchSize', fetchSize)

        when:
        Map observed = observe(api, arguments, false)

        then:
        [titles: observed.titles, failure: observed.failure, fetchSizes: observed.statements*.fetchSizeAssignments] ==
                (expectedFailure ? [titles: null, failure: expectedFailure, fetchSizes: []] :
                        [titles: ['Timeout book'], failure: null, fetchSizes: [expectedFetchSizes]])

        where:
        api            | sorted | source     | fetchSize         || expectedFetchSizes | expectedFailure
        'findWhere'    | false  | 'argument' | 10                || [10]               | null
        'findWhere'    | false  | 'argument' | 0                 || [0]                | null
        'findWhere'    | false  | 'argument' | -1                || null               | 'DataIntegrityViolationException'
        'findWhere'    | false  | 'argument' | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'findWhere'    | false  | 'hint'     | 10                || [10]               | null
        'findWhere'    | false  | 'hint'     | 0                 || [0]                | null
        'findWhere'    | false  | 'hint'     | -1                || null               | 'DataIntegrityViolationException'
        'findWhere'    | false  | 'hint'     | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'findWhere'    | true   | 'argument' | 10                || [10]               | null
        'findWhere'    | true   | 'argument' | 0                 || [0]                | null
        'findWhere'    | true   | 'argument' | -1                || null               | 'DataIntegrityViolationException'
        'findWhere'    | true   | 'argument' | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'findWhere'    | true   | 'hint'     | 10                || [10]               | null
        'findWhere'    | true   | 'hint'     | 0                 || []                 | null
        'findWhere'    | true   | 'hint'     | -1                || []                 | null
        'findWhere'    | true   | 'hint'     | Integer.MIN_VALUE || []                 | null
        'findAllWhere' | false  | 'argument' | 10                || [10]               | null
        'findAllWhere' | false  | 'argument' | 0                 || [0]                | null
        'findAllWhere' | false  | 'argument' | -1                || null               | 'DataIntegrityViolationException'
        'findAllWhere' | false  | 'argument' | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'findAllWhere' | false  | 'hint'     | 10                || [10]               | null
        'findAllWhere' | false  | 'hint'     | 0                 || [0]                | null
        'findAllWhere' | false  | 'hint'     | -1                || null               | 'DataIntegrityViolationException'
        'findAllWhere' | false  | 'hint'     | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'findAllWhere' | true   | 'argument' | 10                || [10]               | null
        'findAllWhere' | true   | 'argument' | 0                 || [0]                | null
        'findAllWhere' | true   | 'argument' | -1                || null               | 'DataIntegrityViolationException'
        'findAllWhere' | true   | 'argument' | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'findAllWhere' | true   | 'hint'     | 10                || [10]               | null
        'findAllWhere' | true   | 'hint'     | 0                 || []                 | null
        'findAllWhere' | true   | 'hint'     | -1                || []                 | null
        'findAllWhere' | true   | 'hint'     | Integer.MIN_VALUE || []                 | null
        'list'         | false  | 'argument' | 10                || [10]               | null
        'list'         | false  | 'argument' | 0                 || [0]                | null
        'list'         | false  | 'argument' | -1                || null               | 'DataIntegrityViolationException'
        'list'         | false  | 'argument' | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'list'         | false  | 'hint'     | 10                || []                 | null
        'list'         | false  | 'hint'     | 0                 || []                 | null
        'list'         | false  | 'hint'     | -1                || []                 | null
        'list'         | false  | 'hint'     | Integer.MIN_VALUE || []                 | null
        'list'         | true   | 'argument' | 10                || [10]               | null
        'list'         | true   | 'argument' | 0                 || [0]                | null
        'list'         | true   | 'argument' | -1                || null               | 'DataIntegrityViolationException'
        'list'         | true   | 'argument' | Integer.MIN_VALUE || null               | 'DataIntegrityViolationException'
        'list'         | true   | 'hint'     | 10                || []                 | null
        'list'         | true   | 'hint'     | 0                 || []                 | null
        'list'         | true   | 'hint'     | -1                || []                 | null
        'list'         | true   | 'hint'     | Integer.MIN_VALUE || []                 | null
    }

    /**
     * A sorted {@code findWhere} and {@code findAllWhere} with a {@code fetchSize} argument that is not positive and
     * the {@code org.hibernate.fetchSize} hint 10 hand the driver the argument, with and without a join type, as GORM
     * for Hibernate 5 on 7.0.x (f3e134d2445) does, which reads no fetch size hint there: H2 rejects -1 with a
     * {@code DataIntegrityViolationException}, and runs the statement with its default fetch size of 100 for 0. On
     * 8.0.x the hint won with a join type, and the statement ran with the fetch size 10.
     */
    @Unroll
    void 'sorted #api with a join type #typedFetch, the fetchSize #argument and the hint 10 runs with #expectedFetchSize or fails with #expectedFailure'() {
        given:
        Map arguments = [sort: 'title', fetchSize: argument, 'org.hibernate.fetchSize': 10]
        if (typedFetch) {
            arguments.fetch = [author: JoinType.LEFT]
        }

        when:
        Map observed = observe(api, arguments, false)

        then:
        [titles: observed.titles, failure: observed.failure, fetchSizes: observed.statements*.fetchSizeAtExecution] ==
                (expectedFailure ? [titles: null, failure: expectedFailure, fetchSizes: []] :
                        [titles: ['Timeout book'], failure: null, fetchSizes: [expectedFetchSize]])

        where:
        api            | typedFetch | argument || expectedFetchSize | expectedFailure
        'findWhere'    | false      | -1       || null              | 'DataIntegrityViolationException'
        'findAllWhere' | false      | -1       || null              | 'DataIntegrityViolationException'
        'findWhere'    | true       | -1       || null              | 'DataIntegrityViolationException'
        'findAllWhere' | true       | -1       || null              | 'DataIntegrityViolationException'
        'findWhere'    | false      | 0        || 100               | null
        'findAllWhere' | false      | 0        || 100               | null
        'findWhere'    | true       | 0        || 100               | null
        'findAllWhere' | true       | 0        || 100               | null
    }

    /**
     * A sorted {@code findWhere} and {@code findAllWhere} with a positive {@code fetchSize} argument next to the
     * {@code org.hibernate.fetchSize} hint, with the hint without the argument, or with the argument without the hint,
     * with and without a join type. The values are those of the head before the call with a join type handed the
     * driver an argument that is not positive (b7b5abfb987), which this change leaves as they were: the hint 10 takes
     * the place of a positive argument, a sorted call without a join type leaves out a hint that is not positive, and
     * one with a join type hands it to the driver, which runs with its default fetch size of 100 for 0 and rejects -1.
     */
    @Unroll
    void 'sorted #api with a join type #typedFetch, the fetchSize #argument and the hint #hint runs with #expectedFetchSize and the assignments #expectedAssignments or fails with #expectedFailure'() {
        given:
        Map arguments = [sort: 'title']
        if (argument != null) {
            arguments.fetchSize = argument
        }
        if (hint != null) {
            arguments.put('org.hibernate.fetchSize', hint)
        }
        if (typedFetch) {
            arguments.fetch = [author: JoinType.LEFT]
        }

        when:
        Map observed = observe(api, arguments, false)
        Map actual = [titles: observed.titles, failure: observed.failure,
                      fetchSizes: observed.statements*.fetchSizeAtExecution,
                      assignments: observed.statements*.fetchSizeAssignments]

        then:
        actual == (expectedFailure ? [titles: null, failure: expectedFailure, fetchSizes: [], assignments: []] :
                [titles: ['Timeout book'], failure: null, fetchSizes: [expectedFetchSize],
                 assignments: [expectedAssignments]])

        where:
        api            | typedFetch | argument | hint || expectedFetchSize | expectedAssignments | expectedFailure
        'findWhere'    | false      | 5        | 10   || 10                | [10]                | null
        'findAllWhere' | false      | 5        | 10   || 10                | [10]                | null
        'findWhere'    | true       | 5        | 10   || 10                | [10]                | null
        'findAllWhere' | true       | 5        | 10   || 10                | [10]                | null
        'findWhere'    | false      | null     | 10   || 10                | [10]                | null
        'findAllWhere' | false      | null     | 10   || 10                | [10]                | null
        'findWhere'    | true       | null     | 10   || 10                | [10]                | null
        'findAllWhere' | true       | null     | 10   || 10                | [10]                | null
        'findWhere'    | false      | null     | 0    || 100               | []                  | null
        'findAllWhere' | false      | null     | 0    || 100               | []                  | null
        'findWhere'    | true       | null     | 0    || 100               | [0]                 | null
        'findAllWhere' | true       | null     | 0    || 100               | [0]                 | null
        'findWhere'    | false      | null     | -1   || 100               | []                  | null
        'findAllWhere' | false      | null     | -1   || 100               | []                  | null
        'findWhere'    | true       | null     | -1   || null              | null                | 'DataIntegrityViolationException'
        'findAllWhere' | true       | null     | -1   || null              | null                | 'DataIntegrityViolationException'
        'findWhere'    | false      | 5        | null || 5                 | [5]                 | null
        'findAllWhere' | false      | 5        | null || 5                 | [5]                 | null
        'findWhere'    | true       | 5        | null || 5                 | [5]                 | null
        'findAllWhere' | true       | 5        | null || 5                 | [5]                 | null
    }

    /**
     * Runs the call in a new session and transaction, which gives every query a timeout of one second when
     * {@code sessionTimeout} is set, and records the statements that read the book.
     */
    private Map observe(String api, Map arguments, boolean sessionTimeout) {
        List<String> titles = null
        String failure = null
        List<RequestedJoinTimeoutObservation> executions = []
        RequestedJoinTimeoutBook.withNewSession {
            RequestedJoinTimeoutBook.withNewTransaction {
                RequestedJoinTimeoutBook.withSession { Session session ->
                    if (sessionTimeout) {
                        session.setProperty('jakarta.persistence.query.timeout', 1000)
                    }
                    recordingDataSource.startRecording()
                    try {
                        titles = runQuery(api, arguments).collect { RequestedJoinTimeoutBook book -> book.title }
                    }
                    catch (Exception e) {
                        failure = e.class.simpleName
                    }
                    finally {
                        executions = recordingDataSource.stopRecording()
                    }
                }
            }
        }
        [titles: titles, failure: failure, statements: executions.findAll { RequestedJoinTimeoutObservation execution ->
            execution.sql.toLowerCase(Locale.ROOT).contains('from requested_join_timeout_book ')
        }]
    }

    /**
     * Runs the call in a new session and a new transaction with a timeout of thirty seconds, and records the
     * statements that read the book.
     */
    private Map observeInTransactionWithTimeout(String api, Map arguments) {
        List<String> titles = null
        String failure = null
        List<RequestedJoinTimeoutObservation> executions = []
        RequestedJoinTimeoutBook.withNewSession {
            RequestedJoinTimeoutBook.withNewTransaction([timeout: 30]) {
                recordingDataSource.startRecording()
                try {
                    titles = runQuery(api, arguments).collect { RequestedJoinTimeoutBook book -> book.title }
                }
                catch (Exception e) {
                    failure = e.class.simpleName
                }
                finally {
                    executions = recordingDataSource.stopRecording()
                }
            }
        }
        [titles: titles, failure: failure, statements: executions.findAll { RequestedJoinTimeoutObservation execution ->
            execution.sql.toLowerCase(Locale.ROOT).contains('from requested_join_timeout_book ')
        }]
    }

    /**
     * The JDBC timeout of a statement, with {@code 'the transaction'} for what is left of the thirty seconds of the
     * transaction, which depends on when the statement runs: the timeout of three seconds and zero are kept.
     */
    private static Object transactionTimeoutOf(int timeout) {
        timeout == 0 || timeout == 3 ? timeout : timeout >= 1 && timeout <= 30 ? 'the transaction' : timeout
    }

    private static List<RequestedJoinTimeoutBook> runQuery(String api, Map arguments) {
        switch (api) {
            case 'list':
                return RequestedJoinTimeoutBook.list(arguments)
            case 'findWhere':
                RequestedJoinTimeoutBook book = RequestedJoinTimeoutBook.findWhere([title: 'Timeout book'], arguments)
                return book == null ? [] : [book]
            case 'findAllWhere':
                return RequestedJoinTimeoutBook.findAllWhere([title: 'Timeout book'], arguments)
            default:
                throw new IllegalArgumentException("Unknown query API: ${api}")
        }
    }
}

/**
 * Records the statements that the thread that started the recording executes, with the timeouts that were set on
 * each statement before it was executed.
 */
@CompileStatic
class RequestedJoinTimeoutRecordingDataSource extends DelegatingDataSource {

    private final ThreadLocal<List<RequestedJoinTimeoutObservation>> recordings = new ThreadLocal<>()

    RequestedJoinTimeoutRecordingDataSource(DriverManagerDataSource target) {
        super(target)
    }

    void startRecording() {
        recordings.set(new ArrayList<RequestedJoinTimeoutObservation>())
    }

    List<RequestedJoinTimeoutObservation> stopRecording() {
        List<RequestedJoinTimeoutObservation> result = recordings.get()
        recordings.remove()
        return result
    }

    @Override
    Connection getConnection() {
        return wrapConnection(super.getConnection())
    }

    @Override
    Connection getConnection(String username, String password) {
        return wrapConnection(super.getConnection(username, password))
    }

    private Connection wrapConnection(Connection target) {
        return (Connection) Proxy.newProxyInstance(Connection.classLoader, [Connection] as Class[],
                { Object proxy, Method method, Object[] arguments ->
                    Object result = invokeTarget(target, proxy, method, arguments)
                    if (method.name == 'prepareStatement' && result instanceof PreparedStatement) {
                        return wrapStatement((PreparedStatement) result, (String) arguments[0])
                    }
                    return result
                } as InvocationHandler)
    }

    private PreparedStatement wrapStatement(PreparedStatement target, String sql) {
        List<Integer> assignedTimeouts = new ArrayList<>()
        List<Integer> assignedFetchSizes = new ArrayList<>()
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.classLoader, [PreparedStatement] as Class[],
                { Object proxy, Method method, Object[] arguments ->
                    List<RequestedJoinTimeoutObservation> recording = recordings.get()
                    boolean execution = recording != null &&
                            (method.name == 'executeQuery' || method.name == 'execute') &&
                            (arguments == null || arguments.length == 0)
                    // read before the statement runs: Hibernate may reset the timeout when it releases the result
                    int timeout = execution ? target.getQueryTimeout() : -1
                    int fetchSize = execution ? target.getFetchSize() : -1
                    List<Integer> assignments = execution ? new ArrayList<Integer>(assignedTimeouts) : null
                    List<Integer> fetchSizes = execution ? new ArrayList<Integer>(assignedFetchSizes) : null
                    Object result = invokeTarget(target, proxy, method, arguments)
                    if (method.name == 'setQueryTimeout') {
                        assignedTimeouts.add(((Number) arguments[0]).intValue())
                    }
                    if (method.name == 'setFetchSize') {
                        assignedFetchSizes.add(((Number) arguments[0]).intValue())
                    }
                    if (execution) {
                        recording.add(new RequestedJoinTimeoutObservation(sql, timeout, assignments, fetchSizes, fetchSize))
                    }
                    return result
                } as InvocationHandler)
    }

    private static Object invokeTarget(Object target, Object proxy, Method method, Object[] arguments) {
        if (method.name == 'equals' && method.parameterCount == 1) {
            return proxy.is(arguments[0])
        }
        if (method.name == 'hashCode' && method.parameterCount == 0) {
            return System.identityHashCode(proxy)
        }
        if (method.name == 'unwrap' && ((Class) arguments[0]).isInstance(proxy)) {
            return proxy
        }
        if (method.name == 'isWrapperFor' && ((Class) arguments[0]).isInstance(proxy)) {
            return true
        }
        try {
            return method.invoke(target, arguments)
        }
        catch (InvocationTargetException exception) {
            throw exception.targetException
        }
    }
}

@CompileStatic
class RequestedJoinTimeoutObservation {
    final String sql
    final int timeoutAtExecution
    final List<Integer> timeoutAssignments
    final List<Integer> fetchSizeAssignments
    final int fetchSizeAtExecution

    RequestedJoinTimeoutObservation(String sql, int timeoutAtExecution, List<Integer> timeoutAssignments,
                                    List<Integer> fetchSizeAssignments, int fetchSizeAtExecution) {
        this.sql = sql
        this.timeoutAtExecution = timeoutAtExecution
        this.timeoutAssignments = timeoutAssignments
        this.fetchSizeAssignments = fetchSizeAssignments
        this.fetchSizeAtExecution = fetchSizeAtExecution
    }
}

@Entity
class RequestedJoinTimeoutAuthor {
    String name

    static mapping = {
        table 'requested_join_timeout_author'
    }
}

@Entity
class RequestedJoinTimeoutBook {
    String title
    RequestedJoinTimeoutAuthor author

    static mapping = {
        table 'requested_join_timeout_book'
        author lazy: true
    }
}

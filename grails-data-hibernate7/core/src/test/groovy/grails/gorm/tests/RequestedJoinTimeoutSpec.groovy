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
 * omitted timeout takes it, an explicit zero takes its place, and a positive timeout wins.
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
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.classLoader, [PreparedStatement] as Class[],
                { Object proxy, Method method, Object[] arguments ->
                    List<RequestedJoinTimeoutObservation> recording = recordings.get()
                    boolean execution = recording != null &&
                            (method.name == 'executeQuery' || method.name == 'execute') &&
                            (arguments == null || arguments.length == 0)
                    // read before the statement runs: Hibernate may reset the timeout when it releases the result
                    int timeout = execution ? target.getQueryTimeout() : -1
                    List<Integer> assignments = execution ? new ArrayList<Integer>(assignedTimeouts) : null
                    Object result = invokeTarget(target, proxy, method, arguments)
                    if (method.name == 'setQueryTimeout') {
                        assignedTimeouts.add(((Number) arguments[0]).intValue())
                    }
                    if (execution) {
                        recording.add(new RequestedJoinTimeoutObservation(sql, timeout, assignments))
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

    RequestedJoinTimeoutObservation(String sql, int timeoutAtExecution, List<Integer> timeoutAssignments) {
        this.sql = sql
        this.timeoutAtExecution = timeoutAtExecution
        this.timeoutAssignments = timeoutAssignments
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

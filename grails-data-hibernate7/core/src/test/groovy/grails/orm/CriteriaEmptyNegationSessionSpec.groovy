/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.orm

import grails.gorm.annotation.Entity

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.support.hibernate7.SessionHolder
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * The criteria builder refuses an empty {@code not {}} wherever it stands, as it does on Hibernate 5, through every call that
 * runs the query: the ones that take the criteria as a closure and the ones that run what the builder holds, as
 * {@code c.not {}; c.list()} does. A builder that opened its own session closes it when it refuses, so no session stays open and
 * bound to the thread for the next builder to reuse; a builder that takes part in a session of its caller leaves it as it was.
 */
class CriteriaEmptyNegationSessionSpec extends Specification {

    private static final String MESSAGE = 'Logical expression [not] must contain at least 1 expression'

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver((Settings.SETTING_DB_CREATE): 'create-drop'), EmptyNegationBook, EmptyNegationAuthor)

    void setup() {
        EmptyNegationBook.withNewTransaction {
            EmptyNegationBook.executeUpdate('delete from EmptyNegationBook')
            EmptyNegationAuthor.executeUpdate('delete from EmptyNegationAuthor')
            EmptyNegationBook.withSession { it.flush() }
            new EmptyNegationBook(title: 'kept', author: new EmptyNegationAuthor(name: 'a').save(failOnError: true)).save(failOnError: true)
        }
    }

    private boolean sessionBound() {
        TransactionSynchronizationManager.hasResource(datastore.sessionFactory)
    }

    private static final Map<String, Closure> POSITIONS = [
        'alone'               : { not { } },
        'in an or'            : { or { not { }; eq('title', 'kept') } },
        'in an and'           : { and { not { }; eq('title', 'kept') } },
        'in an association'   : { author { not { } } },
        'in a negation'       : { not { not { } } },
        'beside a property'   : { eq('title', 'kept'); not { } },
    ]

    private static final Map<String, Closure> ENTRY_POINTS = [
        'list'                    : { Closure criteria -> EmptyNegationBook.createCriteria().list(criteria) },
        'list with arguments'     : { Closure criteria -> EmptyNegationBook.createCriteria().list([max: 5], criteria) },
        'listDistinct'            : { Closure criteria -> EmptyNegationBook.createCriteria().listDistinct(criteria) },
        'count'                   : { Closure criteria -> EmptyNegationBook.createCriteria().count(criteria) },
        'get'                     : { Closure criteria -> EmptyNegationBook.createCriteria().get(criteria) },
        'scroll'                  : { Closure criteria -> EmptyNegationBook.createCriteria().scroll(criteria) },
        'steps, then list()'      : { Closure criteria ->
            def c = EmptyNegationBook.createCriteria()
            criteria.delegate = c
            criteria.resolveStrategy = Closure.DELEGATE_FIRST
            criteria.call()
            c.list()
        },
        'steps, then singleResult()' : { Closure criteria ->
            def c = EmptyNegationBook.createCriteria()
            criteria.delegate = c
            criteria.resolveStrategy = Closure.DELEGATE_FIRST
            criteria.call()
            c.singleResult()
        },
    ]

    void "an empty negation #position is refused by #entry and leaves no session bound"() {
        given:
        assert !sessionBound()

        when:
        ENTRY_POINTS[entry].call(POSITIONS[position])

        then:
        IllegalArgumentException e = thrown()
        e.message == MESSAGE

        and: 'the session that the builder opened is closed and unbound'
        !sessionBound()

        and: 'a later builder on the thread finds the data, with a session of its own'
        EmptyNegationBook.createCriteria().list { eq('title', 'kept') }*.title == ['kept']
        !sessionBound()

        where:
        [position, entry] << [POSITIONS.keySet().toList(), ENTRY_POINTS.keySet().toList()].combinations()
    }

    void "an empty negation #position is refused by #entry inside a session of the caller, which stays bound and usable"() {
        expect:
        EmptyNegationBook.withNewSession {
            assert sessionBound()
            boolean refused = false
            try {
                ENTRY_POINTS[entry].call(POSITIONS[position])
            }
            catch (IllegalArgumentException e) {
                refused = e.message == MESSAGE
            }
            assert refused
            assert sessionBound()
            assert EmptyNegationBook.createCriteria().list { eq('title', 'kept') }*.title == ['kept']
            true
        }

        where:
        [position, entry] << [POSITIONS.keySet().toList(), ENTRY_POINTS.keySet().toList()].combinations()
    }

    private static final Map<String, Closure> NEXT_QUERIES = [
        'a list with a closure'           : { c -> c.list { eq('title', 'kept') }*.title },
        'steps, then list()'              : { c -> c.eq('title', 'kept'); c.list()*.title },
        'steps, then singleResult()'      : { c -> c.eq('title', 'kept'); [c.singleResult().title] },
    ]

    void "a builder that the caller keeps runs #next after #refusing refused an empty negation #position"() {
        expect:
        EmptyNegationBook.withNewSession {
            def c = EmptyNegationBook.createCriteria()
            Closure steps = POSITIONS[position].clone() as Closure
            steps.delegate = c
            steps.resolveStrategy = Closure.DELEGATE_FIRST
            steps.call()
            boolean refused = false
            try {
                refusing == 'list()' ? c.list() : c.singleResult()
            }
            catch (IllegalArgumentException e) {
                refused = e.message == MESSAGE
            }
            assert refused
            assert sessionBound()
            assert NEXT_QUERIES[next].call(c) == ['kept']
            true
        }

        where:
        [position, refusing, next] << [POSITIONS.keySet().toList(), ['list()', 'singleResult()'], NEXT_QUERIES.keySet().toList()].combinations()
    }

    private static final Map<String, Closure> REFUSING_CALLS = [
        'a list with a closure': { Closure steps, c -> c.list(steps) },
        'steps, then list()'   : { Closure steps, c -> steps.delegate = c; steps.resolveStrategy = Closure.DELEGATE_FIRST; steps.call(); c.list() },
        'steps, then singleResult()' : { Closure steps, c -> steps.delegate = c; steps.resolveStrategy = Closure.DELEGATE_FIRST; steps.call(); c.singleResult() },
    ]

    /** what the next query on a builder gives, or the error it raises: the builder opened its own session, outside any session of the caller */
    private Object nextOutcome(Closure first) {
        assert !sessionBound()
        def c = EmptyNegationBook.createCriteria()
        try {
            first.call(c)
        }
        catch (IllegalArgumentException ignored) {
            // a refusal is the first call's own result
        }
        try {
            return c.list { eq('title', 'kept') }*.title
        }
        catch (RuntimeException e) {
            return e.getClass().name + ': ' + e.message
        }
        finally {
            SessionHolder holder = TransactionSynchronizationManager.unbindResourceIfPossible(datastore.sessionFactory) as SessionHolder
            holder?.session?.close()
        }
    }

    void "a builder that opened its own session is left by #refusing that refused an empty negation #position as a call that ran leaves it"() {
        expect: 'the next query on the same builder gives what it gives after a list that ran, which is the way a builder that opened its own session is left by any call'
        nextOutcome({ c -> REFUSING_CALLS[refusing].call(POSITIONS[position].clone() as Closure, c) }) == nextOutcome({ c -> c.list { eq('title', 'kept') } })

        where:
        [position, refusing] << [POSITIONS.keySet().toList(), REFUSING_CALLS.keySet().toList()].combinations()
    }

    void "a criteria with a negation that holds a condition is not refused by #entry"() {
        when:
        def result = ENTRY_POINTS[entry].call({ not { eq('title', 'other') } })

        then:
        result != null

        cleanup: 'the calls that run what the builder holds leave its session bound, with or without this change'
        SessionHolder holder = TransactionSynchronizationManager.unbindResourceIfPossible(datastore.sessionFactory) as SessionHolder
        holder?.session?.close()

        where:
        entry << ENTRY_POINTS.keySet().toList().findAll { it != 'scroll' }
    }
}

@Entity
class EmptyNegationAuthor {
    String name
}

@Entity
class EmptyNegationBook {
    String title
    EmptyNegationAuthor author
    static constraints = {
        author(nullable: true)
    }
}

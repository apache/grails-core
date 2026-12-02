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
package grails.plugin.springsecurity.rest.token.storage.memcached

import java.util.concurrent.ExecutionException

import net.spy.memcached.CASValue
import net.spy.memcached.MemcachedClient
import net.spy.memcached.internal.CheckedOperationTimeoutException
import net.spy.memcached.internal.OperationFuture
import net.spy.memcached.ops.OperationStatus
import net.spy.memcached.ops.StatusCode
import spock.lang.Specification
import spock.lang.Unroll

import org.springframework.security.core.userdetails.User

import grails.plugin.springsecurity.rest.token.storage.TokenNotFoundException

class MemcachedTokenStorageServiceSpec extends Specification {

    private MemcachedClient memcachedClient = Mock(MemcachedClient)
    private MemcachedTokenStorageService service = new MemcachedTokenStorageService(memcachedClient: memcachedClient)
    private OperationFuture<Boolean> deleted = Stub(OperationFuture) { get() >> true }

    @Unroll
    void "a token that is #description is not found, and memcached is not asked for it"() {
        when:
        service.loadUserByToken(token)

        then:
        thrown(TokenNotFoundException)
        0 * memcachedClient._

        when:
        service.removeToken(token)

        then:
        thrown(TokenNotFoundException)
        0 * memcachedClient._

        where:
        description                                 | token
        'null'                                      | null
        'empty'                                     | ''
        'longer than 250 bytes'                     | 'a' * 251
        'longer than 250 bytes in fewer characters' | '\u00e9' * 126
    }

    @Unroll
    void "a stored token that is #description is found and removed"() {
        given:
        def principal = new User('foo', 'bar', [])

        when:
        def loaded = service.loadUserByToken(token)

        then:
        1 * memcachedClient.getAndTouch(token, 3600) >> new CASValue<Object>(1L, principal)
        loaded == principal

        when:
        service.removeToken(token)

        then: 'it is looked up and deleted'
        1 * memcachedClient.getAndTouch(token, 3600) >> new CASValue<Object>(1L, principal)
        1 * memcachedClient.delete(token) >> deleted
        0 * memcachedClient._

        where:
        // the plugin configures the client for the binary protocol, whose keys can hold a space or a line break
        description                  | token
        'made of letters and digits' | 'abc123'
        '250 bytes long'             | 'a' * 250
        'holding a space'            | 'a b'
        'holding a line break'       | 'a\nb'
    }

    void "a token that memcached does not have is not found"() {
        when:
        service.loadUserByToken('12345')

        then:
        1 * memcachedClient.getAndTouch('12345', 3600) >> null
        thrown(TokenNotFoundException)

        when:
        service.removeToken('12345')

        then: 'it is looked up, and not deleted'
        1 * memcachedClient.getAndTouch('12345', 3600) >> null
        0 * memcachedClient._
        thrown(TokenNotFoundException)
    }

    void "of two removals of the same token, the one whose delete memcached answers that it did not hold the token throws"() {
        when: 'the token is removed after another removal has looked it up and deleted it'
        service.removeToken('12345')

        then:
        1 * memcachedClient.getAndTouch('12345', 3600) >> stored()
        1 * memcachedClient.delete('12345') >> refused(StatusCode.ERR_NOT_FOUND)
        0 * memcachedClient._
        thrown(TokenNotFoundException)
    }

    @Unroll
    void "a delete that memcached refuses with #statusCode is not taken for a token that was not found"() {
        when:
        service.removeToken('12345')

        then:
        1 * memcachedClient.getAndTouch('12345', 3600) >> stored()
        1 * memcachedClient.delete('12345') >> refused(statusCode)
        RuntimeException exception = thrown()
        !(exception instanceof TokenNotFoundException)
        exception.message.contains(statusCode.name())

        where:
        statusCode << [StatusCode.ERR_TEMP_FAIL, StatusCode.ERR_BUSY]
    }

    @Unroll
    void "a delete that #description is not taken for a token that was not found"() {
        given:
        OperationFuture<Boolean> unfinished = Stub(OperationFuture) {
            get() >> { throw failure }
        }

        when:
        service.removeToken('12345')

        then: 'the exception of the delete is thrown, as it is or as the cause of a RuntimeException'
        1 * memcachedClient.getAndTouch('12345', 3600) >> stored()
        1 * memcachedClient.delete('12345') >> unfinished
        RuntimeException exception = thrown()
        !(exception instanceof TokenNotFoundException)
        (wrapped ? exception.cause : exception).is(failure)

        where:
        description | failure                                                     || wrapped
        'fails'     | new ExecutionException(new IOException('Connection reset')) || true
        'times out' | timedOut()                                                  || false
    }

    void "a delete that is interrupted is not taken for a token that was not found, and the thread stays interrupted"() {
        given:
        InterruptedException interruption = new InterruptedException()
        OperationFuture<Boolean> unfinished = Stub(OperationFuture) {
            get() >> { throw interruption }
        }

        when:
        service.removeToken('12345')

        then:
        1 * memcachedClient.getAndTouch('12345', 3600) >> stored()
        1 * memcachedClient.delete('12345') >> unfinished
        RuntimeException exception = thrown()
        !(exception instanceof TokenNotFoundException)
        exception.cause.is(interruption)
        Thread.currentThread().isInterrupted()

        cleanup:
        Thread.interrupted()
    }

    private static CASValue<Object> stored() {
        new CASValue<Object>(1L, new User('foo', 'bar', []))
    }

    /**
     * A delete that memcached answers with the status code, as {@link MemcachedClient#delete(String)} completes it.
     */
    private OperationFuture<Boolean> refused(StatusCode statusCode) {
        Stub(OperationFuture) {
            get() >> false
            getStatus() >> new OperationStatus(false, statusCode.name(), statusCode)
        }
    }

    /**
     * What {@link OperationFuture#get()} throws when the operation times out.
     */
    private static RuntimeException timedOut() {
        new RuntimeException('Timed out waiting for operation',
                new CheckedOperationTimeoutException('Timed out waiting for operation', []))
    }
}

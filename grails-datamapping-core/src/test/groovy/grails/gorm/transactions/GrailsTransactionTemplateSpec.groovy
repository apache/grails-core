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
package grails.gorm.transactions

import java.lang.reflect.UndeclaredThrowableException

import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.interceptor.NoRollbackRuleAttribute
import org.springframework.transaction.interceptor.RuleBasedTransactionAttribute
import org.springframework.transaction.support.CallbackPreferringPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionDefinition
import org.springframework.transaction.support.TransactionCallback
import spock.lang.Specification

import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.mapping.transactions.CustomizableRollbackTransactionAttribute

/**
 * Covers the template instance methods, and the static methods that the methods woven by
 * {@code @Transactional}, {@code @ReadOnly} and {@code @Rollback} call, which must demarcate a
 * transaction as Spring's {@code TransactionTemplate} does.
 */
class GrailsTransactionTemplateSpec extends Specification {

    TransactionStatus status = Mock(TransactionStatus)
    PlatformTransactionManager transactionManager = Mock(PlatformTransactionManager) {
        getTransaction(_) >> status
    }
    GrailsTransactionTemplate template = new GrailsTransactionTemplate(transactionManager)

    void "executeAndRollback returns the closure's result and always marks the transaction rollback-only"() {
        when:
        def result = template.executeAndRollback { TransactionStatus s -> 'the result' }

        then:
        result == 'the result'
        1 * status.setRollbackOnly()
    }

    void "executeAndRollback rethrows a RuntimeException thrown by the closure, still marking rollback-only"() {
        when:
        template.executeAndRollback { throw new IllegalStateException('boom') }

        then:
        def e = thrown(IllegalStateException)
        e.message == 'boom'
        1 * status.setRollbackOnly()
    }

    void "executeAndRollback rethrows a checked exception thrown by the closure unwrapped"() {
        when:
        template.executeAndRollback { throw new java.io.IOException('io boom') }

        then:
        def e = thrown(java.io.IOException)
        e.message == 'io boom'
        1 * status.setRollbackOnly()
    }

    void "the static execute passes the settings of the attribute to the transaction manager and commits"() {
        given:
        def attribute = new CustomizableRollbackTransactionAttribute(name: 'named', timeout: 7, readOnly: true,
                isolationLevel: TransactionDefinition.ISOLATION_SERIALIZABLE,
                propagationBehavior: TransactionDefinition.PROPAGATION_REQUIRES_NEW)

        when:
        def result = GrailsTransactionTemplate.execute(transactionManager, attribute, null) { TransactionStatus s ->
            assert !GormRegistry.insideConnectionScope()
            'the result'
        }

        then:
        result == 'the result'
        1 * transactionManager.getTransaction({ TransactionDefinition definition ->
            definition.name == 'named' && definition.timeout == 7 && definition.readOnly &&
                    definition.isolationLevel == TransactionDefinition.ISOLATION_SERIALIZABLE &&
                    definition.propagationBehavior == TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }) >> status
        1 * transactionManager.commit(status)
        0 * transactionManager.rollback(_)
        0 * status.setRollbackOnly()
    }

    void "the static execute rolls back and rethrows #thrownException.class.simpleName unwrapped"() {
        when:
        GrailsTransactionTemplate.execute(transactionManager, new CustomizableRollbackTransactionAttribute(), null) {
            throw thrownException
        }

        then:
        def e = thrown(Throwable)
        e.is(thrownException)
        1 * transactionManager.getTransaction(_) >> status
        1 * transactionManager.rollback(status)
        0 * transactionManager.commit(_)

        where:
        thrownException << [new IllegalStateException('runtime'), new AssertionError((Object) 'error'), new IOException('checked')]
    }

    void "the static execute commits and rethrows an exception that a rule says not to roll back for"() {
        given:
        def attribute = new CustomizableRollbackTransactionAttribute()
        attribute.rollbackRules.add(new NoRollbackRuleAttribute(IOException))

        when:
        GrailsTransactionTemplate.execute(transactionManager, attribute, null) { throw new IOException('expected') }

        then:
        def e = thrown(IOException)
        e.message == 'expected'
        1 * transactionManager.getTransaction(_) >> status
        1 * transactionManager.commit(status)
        0 * transactionManager.rollback(_)
    }

    void "a rollback-only status is inherited only when the attribute says so: #inherit"() {
        given:
        def attribute = new CustomizableRollbackTransactionAttribute()
        attribute.inheritRollbackOnly = inherit
        status.isRollbackOnly() >> true

        when:
        GrailsTransactionTemplate.execute(transactionManager, attribute, null) { 'done' }

        then:
        calls * status.setRollbackOnly()

        where:
        inherit | calls
        true    | 1
        false   | 0
    }

    void "a rollback that fails with a TransactionSystemException keeps the application exception"() {
        given:
        def applicationException = new IllegalStateException('application')
        transactionManager.rollback(_) >> { throw new TransactionSystemException('rollback failed') }

        when:
        GrailsTransactionTemplate.execute(transactionManager, new CustomizableRollbackTransactionAttribute(), null) {
            throw applicationException
        }

        then:
        def e = thrown(TransactionSystemException)
        e.applicationException.is(applicationException)
    }

    void "a rollback that fails with a RuntimeException propagates it"() {
        given:
        transactionManager.rollback(_) >> { throw new UnsupportedOperationException('rollback failed') }

        when:
        GrailsTransactionTemplate.execute(transactionManager, new CustomizableRollbackTransactionAttribute(), null) {
            throw new IllegalStateException('application')
        }

        then:
        def e = thrown(UnsupportedOperationException)
        e.message == 'rollback failed'
    }

    void "a checked exception escaping the status handling rolls back, as with Spring's TransactionTemplate"() {
        given:
        status.isRollbackOnly() >> { throw new IOException('status failed') }

        when:
        GrailsTransactionTemplate.execute(transactionManager, new CustomizableRollbackTransactionAttribute(), null) { 'done' }

        then:
        def e = thrown(UndeclaredThrowableException)
        e.undeclaredThrowable.message == 'status failed'
        1 * transactionManager.rollback(status)
        0 * transactionManager.commit(_)
    }

    void "the static executeAndRollback returns the result and always marks the transaction rollback-only"() {
        given:
        def attribute = new CustomizableRollbackTransactionAttribute()

        when:
        def result = GrailsTransactionTemplate.executeAndRollback(transactionManager, attribute, null) { TransactionStatus s -> 'the result' }

        then:
        result == 'the result'
        1 * transactionManager.getTransaction({ !it.is(attribute) }) >> status
        1 * status.setRollbackOnly()
        1 * transactionManager.commit(status)
    }

    void "the static executeAndRollback rethrows a checked exception unwrapped"() {
        when:
        GrailsTransactionTemplate.executeAndRollback(transactionManager, new CustomizableRollbackTransactionAttribute(), null) {
            throw new IOException('io boom')
        }

        then:
        def e = thrown(IOException)
        e.message == 'io boom'
        1 * status.setRollbackOnly()
    }

    void "a transaction manager that prefers callbacks is given the callback by the static #method"() {
        given:
        CallbackPreferringPlatformTransactionManager callbackManager = Mock()
        def attribute = new CustomizableRollbackTransactionAttribute()

        when:
        def result = GrailsTransactionTemplate."$method"(callbackManager, attribute, null) { TransactionStatus s -> 'the result' }

        then:
        result == 'the result'
        1 * callbackManager.execute({ !it.is(attribute) }, _) >> { definition, TransactionCallback callback ->
            callback.doInTransaction(status)
        }
        0 * callbackManager.getTransaction(_)
        rollbackOnlyCalls * status.setRollbackOnly()

        where:
        method               | rollbackOnlyCalls
        'execute'            | 0
        'executeAndRollback' | 1
    }

    void "a checked exception thrown through a transaction manager that prefers callbacks is unwrapped"() {
        given:
        CallbackPreferringPlatformTransactionManager callbackManager = Stub() {
            execute(_, _) >> { definition, TransactionCallback callback -> callback.doInTransaction(status) }
        }

        when:
        GrailsTransactionTemplate.execute(callbackManager, new CustomizableRollbackTransactionAttribute(), null) {
            throw new IOException('io boom')
        }

        then:
        def e = thrown(IOException)
        e.message == 'io boom'
    }

    void "a change that a transaction manager makes to the definition does not outlast the call of the static #method"() {
        given:
        def timeouts = []
        def attribute = new CustomizableRollbackTransactionAttribute()

        when:
        2.times {
            GrailsTransactionTemplate."$method"(transactionManager, attribute, null) { 'done' }
        }

        then:
        2 * transactionManager.getTransaction(_) >> { DefaultTransactionDefinition definition ->
            timeouts << definition.timeout
            definition.timeout = 42
            status
        }
        timeouts == [TransactionDefinition.TIMEOUT_DEFAULT] * 2
        attribute.timeout == TransactionDefinition.TIMEOUT_DEFAULT

        where:
        method << ['execute', 'executeAndRollback']
    }

    void "a transaction manager cannot reach the rollback rules through the definition"() {
        given:
        def attribute = new CustomizableRollbackTransactionAttribute()
        attribute.rollbackRules.add(new NoRollbackRuleAttribute(IOException))

        when:
        GrailsTransactionTemplate.execute(transactionManager, attribute, null) { throw new IOException('expected') }

        then:
        thrown(IOException)
        1 * transactionManager.getTransaction(_) >> { TransactionDefinition definition ->
            clearRollbackRules(definition)
            status
        }
        1 * transactionManager.commit(status)
        0 * transactionManager.rollback(_)
        attribute.rollbackRules.size() == 1
    }

    void "a transaction manager that prefers callbacks cannot change the attribute either"() {
        given:
        def timeouts = []
        def attribute = new CustomizableRollbackTransactionAttribute()
        attribute.rollbackRules.add(new NoRollbackRuleAttribute(IOException))
        CallbackPreferringPlatformTransactionManager callbackManager = Stub() {
            execute(_, _) >> { DefaultTransactionDefinition definition, TransactionCallback callback ->
                timeouts << definition.timeout
                definition.timeout = 42
                clearRollbackRules(definition)
                callback.doInTransaction(status)
            }
        }

        when:
        2.times {
            GrailsTransactionTemplate.execute(callbackManager, attribute, null) { 'done' }
        }

        then:
        timeouts == [TransactionDefinition.TIMEOUT_DEFAULT] * 2
        attribute.rollbackRules.size() == 1
    }

    void "a transaction attribute set on the template while the action runs decides whether to roll back"() {
        given:
        def replacement = new CustomizableRollbackTransactionAttribute()
        replacement.rollbackRules.add(new NoRollbackRuleAttribute(IOException))

        when:
        template.execute {
            template.transactionAttribute = replacement
            throw new IOException('expected')
        }

        then:
        def e = thrown(IOException)
        e.message == 'expected'
        1 * transactionManager.getTransaction(_) >> status
        1 * transactionManager.commit(status)
        0 * transactionManager.rollback(_)
    }

    void "a transaction attribute set on the template while the action runs decides whether rollback-only is inherited"() {
        given:
        status.isRollbackOnly() >> true

        when:
        template.execute {
            template.transactionAttribute = new CustomizableRollbackTransactionAttribute(inheritRollbackOnly: false)
        }

        then:
        0 * status.setRollbackOnly()
    }

    void "a template that overrides getTransactionAttribute decides whether to roll back"() {
        given:
        def overriding = new CommittingTransactionTemplate(transactionManager)

        when:
        overriding.execute { throw new IOException('expected') }

        then:
        thrown(IOException)
        1 * transactionManager.getTransaction(_) >> status
        1 * transactionManager.commit(status)
        0 * transactionManager.rollback(_)
    }

    void "a missing transaction manager is reported"() {
        when:
        GrailsTransactionTemplate.execute(null, new CustomizableRollbackTransactionAttribute(), null) { 'never' }

        then:
        def e = thrown(IllegalStateException)
        e.message == 'No PlatformTransactionManager set'
    }

    void "the action of the static #method runs in the scope of the named connection"() {
        when:
        def inside = GrailsTransactionTemplate."$method"(transactionManager, new CustomizableRollbackTransactionAttribute(), 'books') {
            GormRegistry.insideConnectionScope()
        }

        then:
        inside
        !GormRegistry.insideConnectionScope()

        where:
        method << ['execute', 'executeAndRollback']
    }

    void "the action of the instance #method runs in the scope of the connection of the template"() {
        given:
        def connectionTemplate = new GrailsTransactionTemplate(transactionManager, new CustomizableRollbackTransactionAttribute(), 'books')

        when:
        def inside = connectionTemplate."$method" { GormRegistry.insideConnectionScope() }

        then:
        inside
        !GormRegistry.insideConnectionScope()

        where:
        method << ['execute', 'executeAndRollback']
    }

    private static void clearRollbackRules(TransactionDefinition definition) {
        if (definition instanceof RuleBasedTransactionAttribute) {
            definition.rollbackRules.clear()
        }
    }
}

class CommittingTransactionTemplate extends GrailsTransactionTemplate {

    CommittingTransactionTemplate(PlatformTransactionManager transactionManager) {
        super(transactionManager)
    }

    @Override
    CustomizableRollbackTransactionAttribute getTransactionAttribute() {
        def attribute = new CustomizableRollbackTransactionAttribute()
        attribute.rollbackRules.add(new NoRollbackRuleAttribute(IOException))
        attribute
    }
}

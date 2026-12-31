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

import groovy.transform.CompileStatic
import groovy.transform.stc.ClosureParams
import groovy.transform.stc.SimpleType

import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionException
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.interceptor.TransactionAttribute
import org.springframework.transaction.support.CallbackPreferringPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionDefinition
import org.springframework.transaction.support.TransactionCallback
import org.springframework.util.Assert

import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.mapping.transactions.CustomizableRollbackTransactionAttribute

/**
 * Template class that simplifies programmatic transaction demarcation and
 * transaction exception handling.
 *
 * @author Kazuki YAMAMOTO
 * @author Graeme Rocher
 *
 * @since 5.0
 */
@CompileStatic
class GrailsTransactionTemplate {

    private static final Logger log = LoggerFactory.getLogger(GrailsTransactionTemplate)

    CustomizableRollbackTransactionAttribute transactionAttribute

    /**
     * The named connection whose transaction manager this template runs, or {@code null}. Given one, the action
     * routes the unqualified GORM operations of every domain class mapped to that connection to it, as the
     * connection's own {@code withTransaction} does for its class.
     *
     * @since 8.0
     */
    String connectionName

    private org.springframework.transaction.support.TransactionTemplate transactionTemplate

    GrailsTransactionTemplate(PlatformTransactionManager transactionManager) {
        this(transactionManager, new CustomizableRollbackTransactionAttribute())
    }

    GrailsTransactionTemplate(PlatformTransactionManager transactionManager, TransactionDefinition transactionDefinition) {
        this(transactionManager, transactionDefinition instanceof TransactionAttribute ? (TransactionAttribute) transactionDefinition : new GrailsTransactionAttribute(transactionDefinition))
    }

    GrailsTransactionTemplate(PlatformTransactionManager transactionManager, TransactionAttribute transactionAttribute) {
        this(transactionManager, transactionAttribute instanceof CustomizableRollbackTransactionAttribute ? (CustomizableRollbackTransactionAttribute) transactionAttribute : new CustomizableRollbackTransactionAttribute(transactionAttribute))
    }

    GrailsTransactionTemplate(PlatformTransactionManager transactionManager, CustomizableRollbackTransactionAttribute transactionAttribute) {
        this(transactionManager, transactionAttribute, null)
    }

    /**
     * A template for the transaction manager of a named connection; see {@link #getConnectionName()}. A method
     * annotated {@code @Transactional(connection = 'books')} runs through one.
     *
     * @param transactionManager The connection's transaction manager
     * @param transactionAttribute The transaction attribute
     * @param connectionName The connection, or {@code null} for none
     * @since 8.0
     */
    GrailsTransactionTemplate(PlatformTransactionManager transactionManager, CustomizableRollbackTransactionAttribute transactionAttribute, String connectionName) {
        this.transactionAttribute = transactionAttribute
        this.transactionTemplate = new org.springframework.transaction.support.TransactionTemplate(transactionManager, this.transactionAttribute)
        this.connectionName = connectionName
    }

    <T> T executeAndRollback(@ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> action) throws TransactionException {
        if (connectionName == null) {
            return doExecuteAndRollback(action)
        }
        return GormRegistry.withConnectionScope(connectionName) { doExecuteAndRollback(action) }
    }

    private <T> T doExecuteAndRollback(Closure<T> action) throws TransactionException {
        try {
            Object result = transactionTemplate.execute(new TransactionCallback() {
                Object doInTransaction(TransactionStatus status) {
                    return invokeAndRollback(status, action)
                }
            })
            return (T) unwrapResult(result)
        }
        catch (ThrowableHolderException e) {
            throw e.getCause()
        }
    }

    <T> T execute(@ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> action) throws TransactionException {
        if (connectionName == null) {
            return doExecute(action)
        }
        return GormRegistry.withConnectionScope(connectionName) { doExecute(action) }
    }

    private <T> T doExecute(Closure<T> action) throws TransactionException {
        try {
            Object result = transactionTemplate.execute(new TransactionCallback() {
                Object doInTransaction(TransactionStatus status) {
                    // the attribute is read after the action has run, which may have replaced it
                    try {
                        return action.call(status)
                    }
                    catch (Throwable e) {
                        return rollbackOrHold(getTransactionAttribute(), e)
                    } finally {
                        inheritRollbackOnly(getTransactionAttribute(), status)
                    }
                }
            })
            return (T) unwrapResult(result)
        }
        catch (ThrowableHolderException e) {
            throw e.getCause()
        }
    }

    /**
     * Runs the action in a transaction as {@link #execute(Closure)} does, without creating a template. The methods
     * that {@code @Transactional} and {@code @ReadOnly} annotate call this with one attribute shared by every call,
     * so the attribute must not be modified once it has been passed here. The transaction manager receives a copy of
     * its transaction definition, made for this call, so that a change the manager makes does not reach other calls.
     *
     * @param transactionManager The transaction manager
     * @param transactionAttribute The transaction attribute
     * @param connectionName The connection the transaction manager belongs to, or {@code null} for none; see
     * {@link #getConnectionName()}
     * @param action The action to run in the transaction
     * @return The result of the action
     * @since 10.0
     */
    static <T> T execute(PlatformTransactionManager transactionManager,
                         CustomizableRollbackTransactionAttribute transactionAttribute,
                         String connectionName,
                         @ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> action) throws TransactionException {
        if (connectionName == null) {
            return (T) executeDirectly(transactionManager, transactionAttribute, action, false)
        }
        return (T) GormRegistry.withConnectionScope(connectionName) {
            executeDirectly(transactionManager, transactionAttribute, action, false)
        }
    }

    /**
     * Runs the action in a transaction that is always rolled back, as {@link #executeAndRollback(Closure)} does,
     * without creating a template. The methods that {@code @Rollback} annotates call this.
     *
     * @param transactionManager The transaction manager
     * @param transactionAttribute The transaction attribute, which must not be modified once passed here
     * @param connectionName The connection the transaction manager belongs to, or {@code null} for none; see
     * {@link #getConnectionName()}
     * @param action The action to run in the transaction
     * @return The result of the action
     * @since 10.0
     */
    static <T> T executeAndRollback(PlatformTransactionManager transactionManager,
                                    CustomizableRollbackTransactionAttribute transactionAttribute,
                                    String connectionName,
                                    @ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> action) throws TransactionException {
        if (connectionName == null) {
            return (T) executeDirectly(transactionManager, transactionAttribute, action, true)
        }
        return (T) GormRegistry.withConnectionScope(connectionName) {
            executeDirectly(transactionManager, transactionAttribute, action, true)
        }
    }

    /**
     * Demarcates the transaction against the transaction manager with the semantics of Spring's
     * {@code TransactionTemplate.execute}.
     */
    private static Object executeDirectly(PlatformTransactionManager transactionManager,
                                          CustomizableRollbackTransactionAttribute transactionAttribute,
                                          Closure<?> action,
                                          boolean alwaysRollback) throws TransactionException {
        Assert.state(transactionManager != null, 'No PlatformTransactionManager set')
        // The attribute is shared by every call, so the manager, which may change what it is given, gets a copy. The
        // rollback rules are not part of it: as with Spring's TransactionTemplate, only this class applies them.
        TransactionDefinition definition = new DefaultTransactionDefinition(transactionAttribute)
        try {
            if (transactionManager instanceof CallbackPreferringPlatformTransactionManager) {
                Object result = ((CallbackPreferringPlatformTransactionManager) transactionManager).execute(definition, new TransactionCallback<Object>() {
                    Object doInTransaction(TransactionStatus status) {
                        return alwaysRollback ? invokeAndRollback(status, action) : invokeWithRollbackRules(status, transactionAttribute, action)
                    }
                })
                return unwrapResult(result)
            }

            TransactionStatus status = transactionManager.getTransaction(definition)
            Object result
            try {
                result = alwaysRollback ? invokeAndRollback(status, action) : invokeWithRollbackRules(status, transactionAttribute, action)
            }
            catch (RuntimeException | Error e) {
                rollbackOnException(transactionManager, status, e)
                throw e
            }
            catch (Throwable e) {
                rollbackOnException(transactionManager, status, e)
                throw new UndeclaredThrowableException(e, 'TransactionCallback threw undeclared checked exception')
            }
            transactionManager.commit(status)
            return unwrapResult(result)
        }
        catch (ThrowableHolderException e) {
            throw e.getCause()
        }
    }

    private static Object invokeAndRollback(TransactionStatus status, Closure<?> action) {
        try {
            return action.call(status)
        }
        catch (Throwable e) {
            log.debug('Rolling back after the action threw', e)
            return new ThrowableHolder(e)
        } finally {
            status.setRollbackOnly()
        }
    }

    private static Object invokeWithRollbackRules(TransactionStatus status, CustomizableRollbackTransactionAttribute transactionAttribute, Closure<?> action) {
        try {
            return action.call(status)
        }
        catch (Throwable e) {
            return rollbackOrHold(transactionAttribute, e)
        } finally {
            inheritRollbackOnly(transactionAttribute, status)
        }
    }

    /**
     * Throws what the action threw when the attribute says to roll back for it, and otherwise returns it in a holder,
     * so that it is thrown after the commit.
     */
    private static ThrowableHolder rollbackOrHold(CustomizableRollbackTransactionAttribute transactionAttribute, Throwable e) {
        if (transactionAttribute.rollbackOn(e)) {
            if (e instanceof RuntimeException) {
                throw e
            }
            throw new ThrowableHolderException(e)
        }
        return new ThrowableHolder(e)
    }

    private static void inheritRollbackOnly(CustomizableRollbackTransactionAttribute transactionAttribute, TransactionStatus status) {
        boolean inherit = transactionAttribute == null || transactionAttribute.isInheritRollbackOnly()
        if (inherit && status.isRollbackOnly()) {
            status.setRollbackOnly()
        }
    }

    private static Object unwrapResult(Object result) {
        if (result instanceof ThrowableHolder) {
            throw ((ThrowableHolder) result).getThrowable()
        }
        return result
    }

    private static void rollbackOnException(PlatformTransactionManager transactionManager, TransactionStatus status, Throwable ex) {
        log.debug('Initiating transaction rollback on application exception', ex)
        try {
            transactionManager.rollback(status)
        }
        catch (TransactionSystemException e) {
            log.error('Application exception overridden by rollback exception', ex)
            e.initApplicationException(ex)
            throw e
        }
        catch (RuntimeException | Error e) {
            log.error('Application exception overridden by rollback exception', ex)
            throw e
        }
    }

    /**
     * Internal holder class for a Throwable, used as a return value
     * from a TransactionCallback (to be subsequently unwrapped again).
     */
    private static class ThrowableHolder {

        private final Throwable throwable

        ThrowableHolder(Throwable throwable) {
            this.throwable = throwable
        }

        Throwable getThrowable() {
            return this.throwable
        }
    }

    /**
     * Internal holder class for a Throwable, used as a RuntimeException to be
     * thrown from a TransactionCallback (and subsequently unwrapped again).
     */
    private static class ThrowableHolderException extends RuntimeException {

        ThrowableHolderException(Throwable throwable) {
            super(throwable)
        }

        @Override
        String toString() {
            return getCause().toString()
        }
    }
}

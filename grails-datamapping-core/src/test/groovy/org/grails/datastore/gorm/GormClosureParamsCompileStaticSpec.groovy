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
package org.grails.datastore.gorm

import org.codehaus.groovy.control.MultipleCompilationErrorsException
import spock.lang.Specification

class GormClosureParamsCompileStaticSpec extends Specification {

    void 'withTransaction, withNewTransaction, and withDatastoreSession infer closure parameter types under @CompileStatic'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)

        when:
        Class<?> compiled = gcl.parseClass('''
            package org.grails.datastore.gorm.test

            import groovy.transform.CompileStatic
            import org.springframework.transaction.TransactionDefinition
            import org.springframework.transaction.support.DefaultTransactionDefinition
            import grails.gorm.annotation.Entity
            import grails.gorm.api.GormStaticOperations
            import org.grails.datastore.gorm.GormStaticApi
            import org.grails.datastore.gorm.multitenancy.TenantDelegatingGormOperations

            @Entity
            class ClosureParamsBook {
                String title
            }

            @CompileStatic
            class ClosureParamsCaller {
                boolean entityWithTransaction() {
                    ClosureParamsBook.withTransaction { status ->
                        status.setRollbackOnly()
                        status.isRollbackOnly()
                    }
                }

                boolean entityWithTransactionMap() {
                    ClosureParamsBook.withTransaction(readOnly: true) { status ->
                        status.isNewTransaction()
                    }
                }

                boolean entityWithTransactionDefinition() {
                    TransactionDefinition defn = new DefaultTransactionDefinition()
                    ClosureParamsBook.withTransaction(defn) { status ->
                        status.isRollbackOnly()
                    }
                }

                boolean entityWithNewTransaction() {
                    ClosureParamsBook.withNewTransaction { status ->
                        status.setRollbackOnly()
                        status.isNewTransaction()
                    }
                }

                boolean entityWithNewTransactionMap() {
                    ClosureParamsBook.withNewTransaction(readOnly: true) { status ->
                        status.isRollbackOnly()
                    }
                }

                boolean entityWithDatastoreSession() {
                    ClosureParamsBook.withDatastoreSession { s ->
                        s.flush()
                        s.isConnected()
                    }
                }

                boolean staticOperationsCalls(GormStaticOperations<ClosureParamsBook> ops) {
                    boolean tx = ops.withTransaction { status -> status.isRollbackOnly() }
                    boolean txMap = ops.withTransaction(readOnly: true) { status -> status.isNewTransaction() }
                    boolean txDef = ops.withTransaction(new DefaultTransactionDefinition()) { status -> status.isCompleted() }
                    boolean newTx = ops.withNewTransaction { status -> status.isRollbackOnly() }
                    boolean newTxMap = ops.withNewTransaction(readOnly: true) { status -> status.isNewTransaction() }
                    boolean ds = ops.withDatastoreSession { s -> s.flush(); s.isConnected() }
                    tx && txMap && txDef && newTx && newTxMap && ds
                }

                boolean staticApiCalls(GormStaticApi<ClosureParamsBook> api) {
                    boolean tx = api.withTransaction { status -> status.isRollbackOnly() }
                    boolean txMap = api.withTransaction(readOnly: true) { status -> status.isNewTransaction() }
                    boolean txDef = api.withTransaction(new DefaultTransactionDefinition()) { status -> status.isCompleted() }
                    boolean newTx = api.withNewTransaction { status -> status.isRollbackOnly() }
                    boolean newTxMap = api.withNewTransaction(readOnly: true) { status -> status.isNewTransaction() }
                    boolean ds = api.withDatastoreSession { s -> s.flush(); s.isConnected() }
                    tx && txMap && txDef && newTx && newTxMap && ds
                }

                boolean tenantDelegatingCalls(TenantDelegatingGormOperations<ClosureParamsBook> ops) {
                    boolean tx = ops.withTransaction { status -> status.isRollbackOnly() }
                    boolean txMap = ops.withTransaction(readOnly: true) { status -> status.isNewTransaction() }
                    boolean txDef = ops.withTransaction(new DefaultTransactionDefinition()) { status -> status.isCompleted() }
                    boolean newTx = ops.withNewTransaction { status -> status.isRollbackOnly() }
                    boolean newTxMap = ops.withNewTransaction(readOnly: true) { status -> status.isNewTransaction() }
                    boolean ds = ops.withDatastoreSession { s -> s.flush(); s.isConnected() }
                    tx && txMap && txDef && newTx && newTxMap && ds
                }
            }
        '''.stripIndent())

        then:
        compiled != null
    }

    void 'withTransaction rejects invalid method on inferred TransactionStatus under @CompileStatic'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)

        when:
        gcl.parseClass('''
            package org.grails.datastore.gorm.test

            import groovy.transform.CompileStatic
            import grails.gorm.annotation.Entity

            @Entity
            class InvalidTxStatusBook {
                String title
            }

            @CompileStatic
            class InvalidTxStatusCaller {
                void call() {
                    InvalidTxStatusBook.withTransaction { status ->
                        status.nonExistentTransactionMethod()
                    }
                }
            }
        '''.stripIndent())

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('org.springframework.transaction.TransactionStatus#nonExistentTransactionMethod')
    }

    void 'withDatastoreSession rejects invalid method on inferred datastore Session under @CompileStatic'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)

        when:
        gcl.parseClass('''
            package org.grails.datastore.gorm.test

            import groovy.transform.CompileStatic
            import grails.gorm.annotation.Entity

            @Entity
            class InvalidDatastoreSessionBook {
                String title
            }

            @CompileStatic
            class InvalidDatastoreSessionCaller {
                void call() {
                    InvalidDatastoreSessionBook.withDatastoreSession { s ->
                        s.nonExistentSessionMethod()
                    }
                }
            }
        '''.stripIndent())

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('org.grails.datastore.mapping.core.Session#nonExistentSessionMethod')
    }
}

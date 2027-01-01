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

import groovy.transform.CompileStatic
import org.codehaus.groovy.control.MultipleCompilationErrorsException

import org.springframework.transaction.support.DefaultTransactionDefinition

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import org.grails.orm.hibernate.GrailsHibernateTemplate
import org.grails.orm.hibernate.HibernateDatastore

class HibernateCompileStaticClosureParamsSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(ClosureParamsHibernateBook, ClosureParamsPlainEntityBook)
    }

    void 'HibernateEntity withSession, withNewSession, withTransaction, withNewTransaction, and withDatastoreSession work under @CompileStatic'() {
        given:
        HibernateClosureParamsHelper helper = new HibernateClosureParamsHelper()

        when:
        Map<String, Object> results = helper.exerciseHibernateEntity(datastore)

        then:
        results.withSessionReadOnly instanceof Boolean
        results.withSessionEntityCount >= 0
        results.withNewSessionReadOnly instanceof Boolean
        results.withNewSessionEntityCount >= 0
        results.withTransactionRollbackOnly == true
        results.withTransactionMapNewTx instanceof Boolean
        results.withTransactionDefRollbackOnly == true
        results.withNewTransactionNewTx == true
        results.withNewTransactionMapRollbackOnly == true
        results.withDatastoreSessionConnected == true
        results.datastoreWithSessionReadOnly instanceof Boolean
        results.datastoreWithNewSessionReadOnly instanceof Boolean
        results.templateExecuteReadOnly instanceof Boolean
        results.templateExecuteWithNewSessionReadOnly instanceof Boolean
        results.plainEntityWithTransactionRollbackOnly == true
        results.plainEntityWithDatastoreSessionConnected == true
        results.plainEntityWithExplicitHibernateSession instanceof Boolean
    }

    void 'HibernateEntity withSession rejects invalid method on inferred org.hibernate.Session under @CompileStatic'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)

        when:
        gcl.parseClass('''
            package grails.gorm.tests

            import groovy.transform.CompileStatic

            @CompileStatic
            class InvalidHibernateSessionCaller {
                void call() {
                    ClosureParamsHibernateBook.withSession { s ->
                        s.nonExistentHibernateMethod()
                    }
                }
            }
        '''.stripIndent())

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('org.hibernate.Session#nonExistentHibernateMethod')
    }

    void 'HibernateEntity withNewSession rejects invalid method on inferred org.hibernate.Session under @CompileStatic'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)

        when:
        gcl.parseClass('''
            package grails.gorm.tests

            import groovy.transform.CompileStatic

            @CompileStatic
            class InvalidHibernateNewSessionCaller {
                void call() {
                    ClosureParamsHibernateBook.withNewSession { s ->
                        s.nonExistentHibernateMethod()
                    }
                }
            }
        '''.stripIndent())

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('org.hibernate.Session#nonExistentHibernateMethod')
    }
}

@CompileStatic
class HibernateClosureParamsHelper {

    Map<String, Object> exerciseHibernateEntity(HibernateDatastore datastore) {
        Map<String, Object> results = [:]

        ClosureParamsHibernateBook.withSession { session ->
            results.withSessionReadOnly = session.isDefaultReadOnly()
            results.withSessionEntityCount = session.getStatistics().getEntityCount()
            session.flush()
            session.clear()
        }

        ClosureParamsHibernateBook.withNewSession { session ->
            results.withNewSessionReadOnly = session.isDefaultReadOnly()
            results.withNewSessionEntityCount = session.getStatistics().getEntityCount()
            session.clear()
        }

        results.withTransactionRollbackOnly = ClosureParamsHibernateBook.withTransaction { status ->
            status.setRollbackOnly()
            status.isRollbackOnly()
        }

        results.withTransactionMapNewTx = ClosureParamsHibernateBook.withTransaction(readOnly: true) { status ->
            status.isNewTransaction()
        }

        results.withTransactionDefRollbackOnly = ClosureParamsHibernateBook.withTransaction(new DefaultTransactionDefinition()) { status ->
            status.setRollbackOnly()
            status.isRollbackOnly()
        }

        results.withNewTransactionNewTx = ClosureParamsHibernateBook.withNewTransaction { status ->
            status.setRollbackOnly()
            status.isNewTransaction()
        }

        results.withNewTransactionMapRollbackOnly = ClosureParamsHibernateBook.withNewTransaction(readOnly: true) { status ->
            status.setRollbackOnly()
            status.isRollbackOnly()
        }

        results.withDatastoreSessionConnected = ClosureParamsHibernateBook.withDatastoreSession { s ->
            s.flush()
            s.isConnected()
        }

        results.datastoreWithSessionReadOnly = datastore.withSession { s ->
            s.isDefaultReadOnly()
        }

        results.datastoreWithNewSessionReadOnly = datastore.withNewSession { s ->
            s.isDefaultReadOnly()
        }

        GrailsHibernateTemplate template = (GrailsHibernateTemplate) datastore.hibernateTemplate
        results.templateExecuteReadOnly = template.execute { s ->
            s.isDefaultReadOnly()
        }
        results.templateExecuteWithNewSessionReadOnly = template.executeWithNewSession { s ->
            s.isDefaultReadOnly()
        }

        results.plainEntityWithTransactionRollbackOnly = ClosureParamsPlainEntityBook.withTransaction { status ->
            status.setRollbackOnly()
            status.isRollbackOnly()
        }

        results.plainEntityWithDatastoreSessionConnected = ClosureParamsPlainEntityBook.withDatastoreSession { s ->
            s.flush()
            s.isConnected()
        }

        results.plainEntityWithExplicitHibernateSession = ClosureParamsPlainEntityBook.withSession { org.hibernate.Session s ->
            s.isDefaultReadOnly()
        }

        results
    }
}

@Entity
class ClosureParamsHibernateBook implements HibernateEntity<ClosureParamsHibernateBook> {
    String title
}

@Entity
class ClosureParamsPlainEntityBook {
    String title
}

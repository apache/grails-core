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
package grails.plugin.hibernate

import org.springframework.transaction.support.DefaultTransactionDefinition
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import grails.compiler.GrailsCompileStatic
import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.transactions.Rollback
import org.grails.orm.hibernate.HibernateDatastore

@Rollback
class HibernateGrailsCompileStaticClosureParamsSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(GrailsCompileStaticHibernateBook)

    void 'HibernateEntity closure parameter types resolve under @GrailsCompileStatic'() {
        given:
        GrailsCompileStaticHibernateCaller caller = new GrailsCompileStaticHibernateCaller()

        when:
        Map<String, Object> results = caller.exercise()

        then:
        results.withSessionReadOnly instanceof Boolean
        results.withSessionEntityCount >= 0
        results.withNewSessionReadOnly instanceof Boolean
        results.withTransactionRollbackOnly == true
        results.withTransactionMapNewTx instanceof Boolean
        results.withTransactionDefRollbackOnly == true
        results.withNewTransactionNewTx == true
        results.withNewTransactionMapRollbackOnly == true
        results.withDatastoreSessionConnected == true
    }
}

@GrailsCompileStatic
class GrailsCompileStaticHibernateCaller {

    Map<String, Object> exercise() {
        Map<String, Object> results = [:]

        GrailsCompileStaticHibernateBook.withSession { session ->
            results.withSessionReadOnly = session.isDefaultReadOnly()
            results.withSessionEntityCount = session.getStatistics().getEntityCount()
            session.flush()
            session.clear()
        }

        GrailsCompileStaticHibernateBook.withNewSession { session ->
            results.withNewSessionReadOnly = session.isDefaultReadOnly()
            results.withNewSessionEntityCount = session.getStatistics().getEntityCount()
            session.clear()
        }

        results.withTransactionRollbackOnly = GrailsCompileStaticHibernateBook.withTransaction { status ->
            status.setRollbackOnly()
            status.isRollbackOnly()
        }

        results.withTransactionMapNewTx = GrailsCompileStaticHibernateBook.withTransaction(readOnly: true) { status ->
            status.isNewTransaction()
        }

        results.withTransactionDefRollbackOnly = GrailsCompileStaticHibernateBook.withTransaction(new DefaultTransactionDefinition()) { status ->
            status.setRollbackOnly()
            status.isRollbackOnly()
        }

        results.withNewTransactionNewTx = GrailsCompileStaticHibernateBook.withNewTransaction { status ->
            status.setRollbackOnly()
            status.isNewTransaction()
        }

        results.withNewTransactionMapRollbackOnly = GrailsCompileStaticHibernateBook.withNewTransaction(readOnly: true) { status ->
            status.setRollbackOnly()
            status.isRollbackOnly()
        }

        results.withDatastoreSessionConnected = GrailsCompileStaticHibernateBook.withDatastoreSession { s ->
            s.flush()
            s.isConnected()
        }

        results
    }
}

@Entity
class GrailsCompileStaticHibernateBook implements HibernateEntity<GrailsCompileStaticHibernateBook> {
    String title
}

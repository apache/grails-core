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
package org.grails.orm.hibernate

import java.sql.Connection
import java.sql.SQLException

import javax.sql.DataSource

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import org.apache.grails.data.testing.tck.domains.Book
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.support.hibernate5.HibernateJdbcException
import org.grails.orm.hibernate.support.hibernate5.HibernateSystemException
import org.grails.orm.hibernate.support.hibernate5.SessionHolder
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.dialect.H2Dialect
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.exception.GenericJDBCException
import org.hibernate.service.spi.ServiceRegistryImplementor
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.datasource.ConnectionHandle
import org.springframework.jdbc.datasource.ConnectionHolder
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.AutoCleanup
import spock.lang.Specification

class GrailsHibernateTemplateSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    GrailsHibernateTemplate template

    void setup() {
        datastore = new HibernateDatastore([(Settings.SETTING_DB_CREATE): 'create-drop'], Book, TemplateTestEntity)
        template = new GrailsHibernateTemplate(datastore.sessionFactory, datastore)
    }

    void "convertHibernateAccessException falls back to SessionFactoryUtils when translator returns null"() {
        given:
        GenericJDBCException genericEx = new GenericJDBCException('msg', new SQLException('untranslatable'))

        when:
        DataAccessException converted = template.convertHibernateAccessException(genericEx)

        then:
        converted instanceof HibernateJdbcException
        converted.cause == genericEx
    }

    void "doExecute wraps untranslatable GenericJDBCException as HibernateJdbcException"() {
        when:
        Book.withTransaction {
            template.execute { Session sess -> throw new GenericJDBCException('msg', new SQLException('untranslatable')) }
        }

        then:
        thrown(HibernateJdbcException)
    }

    void "executeWithNewSession translates raw HibernateException to Spring DataAccessException"() {
        when:
        Book.withNewSession { Session s ->
            s.get(Book, 'not-a-long')
        }

        then:
        thrown(HibernateSystemException)
    }

    void "doExecute translates HibernateException thrown during flushIfNecessary to DataAccessException"() {
        given:
        template.setFlushMode(GrailsHibernateTemplate.FLUSH_EAGER)
        TemplateTestEntity entity = null
        TemplateTestEntity.withTransaction {
            entity = new TemplateTestEntity(code: 'abc').save(flush: true)
        }

        when: "an update exceeding column length is flushed during template execute"
        TemplateTestEntity.withTransaction {
            template.execute { Session session ->
                TemplateTestEntity loaded = session.get(TemplateTestEntity, entity.id)
                loaded.code = 'this string is much too long for varchar 5'
                null
            }
        }

        then:
        thrown(DataIntegrityViolationException)
    }

    void "executeWithNewSession restores outer session and propagates exception when openSession fails"() {
        given:
        Session outerSession = datastore.sessionFactory.openSession()
        SessionHolder outerHolder = new SessionHolder(outerSession)

        SessionFactoryImplementor mockFactory = Mock(SessionFactoryImplementor)
        ServiceRegistryImplementor registry = Mock(ServiceRegistryImplementor)
        mockFactory.getServiceRegistry() >> registry
        mockFactory.openSession() >> { throw new RuntimeException("Simulated openSession failure") }
        GrailsHibernateTemplate mockTemplate = new GrailsHibernateTemplate(mockFactory, datastore)
        TransactionSynchronizationManager.bindResource(mockFactory, outerHolder)

        when:
        mockTemplate.executeWithNewSession { Session s -> 'unreachable' }

        then:
        RuntimeException ex = thrown(RuntimeException)
        ex.message == "Simulated openSession failure"
        TransactionSynchronizationManager.getResource(mockFactory) == outerHolder

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(mockFactory)
        outerSession?.close()
    }

    void "executeWithNewSession restores the outer session when the cleanup of the new session throws"() {
        given:
        SessionFactory factory = datastore.sessionFactory
        Session outerSession = factory.openSession()
        SessionHolder outerHolder = new SessionHolder(outerSession)
        TransactionSynchronizationManager.bindResource(factory, outerHolder)
        DataSource dataSource = template.dataSource
        when:
        template.executeWithNewSession { Session s ->
            // a holder without a connection: the cleanup asks it for the connection and fails
            TransactionSynchronizationManager.unbindResourceIfPossible(dataSource)
            TransactionSynchronizationManager.bindResource(dataSource, new ConnectionHolder((ConnectionHandle) null))
            'done'
        }

        then: 'the failure of the cleanup is reported, and the outer session is bound again all the same'
        thrown(IllegalArgumentException)
        TransactionSynchronizationManager.getResource(factory) == outerHolder

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(factory)
        outerSession?.close()
    }

    void "executeWithNewSession succeeds and restores TSM when DataSource holder is pre-bound without a SessionFactory holder"() {
        given: "a fresh datastore with no active outer transaction and synchronization inactive"
        assert !TransactionSynchronizationManager.isSynchronizationActive()
        HibernateDatastore localDatastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver([
                'dataSource.url'        : "jdbc:h2:mem:h5TsmTest_${UUID.randomUUID().toString().replace('-', '')};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'   : 'create-drop',
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop',
            ]), H5TemplateBook)
        GrailsHibernateTemplate localTemplate = new GrailsHibernateTemplate(localDatastore.sessionFactory)

        and: "synchronization is activated then the DataSource is pre-bound, simulating SQLErrorCodesFactory behaviour"
        // Spring's SQLErrorCodesFactory.getErrorCodes() calls DataSourceUtils.getConnection()
        // while a parent-transaction sync is active, binding DS to TSM without a matching SF.
        // Without the fix, executeWithNewSession skipped the DS unbind when SF was absent,
        // leaving DS bound so HibernateTransactionManager.doBegin threw "Already value bound".
        TransactionSynchronizationManager.initSynchronization()
        DataSource ds = localTemplate.@dataSource
        Connection preBoundConn = ds.getConnection()
        TransactionSynchronizationManager.bindResource(ds, new ConnectionHolder(preBoundConn))
        assert !TransactionSynchronizationManager.hasResource(localDatastore.sessionFactory)

        when: "executeWithNewSession is called with DS bound but SF not bound in TSM"
        localTemplate.executeWithNewSession { sess -> }

        then: "no exception is thrown — the bug caused 'Already value bound' for the DataSource"
        noExceptionThrown()

        and: "the DataSource resource is accessible in TSM after the nested-session scope exits"
        TransactionSynchronizationManager.hasResource(ds)

        cleanup:
        if (ds != null && TransactionSynchronizationManager.hasResource(ds)) {
            TransactionSynchronizationManager.unbindResource(ds)
        }
        preBoundConn?.close()
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization()
        }
        localDatastore?.close()
    }
}

@Entity
class TemplateTestEntity {
    Long id
    Long version
    String code

    static mapping = {
        code length: 5
    }
}

@Entity
class H5TemplateBook implements HibernateEntity<H5TemplateBook> {
    String title
    String author
}

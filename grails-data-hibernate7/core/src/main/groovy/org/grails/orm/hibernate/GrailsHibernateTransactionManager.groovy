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
package org.grails.orm.hibernate

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import javax.sql.DataSource
import org.hibernate.FlushMode
import org.hibernate.Session
import org.hibernate.SessionFactory

import org.grails.orm.hibernate.support.hibernate7.HibernateTransactionManager
import org.grails.orm.hibernate.support.hibernate7.SessionHolder
import org.springframework.transaction.TransactionDefinition

/**
 * Extends the standard class to always set the flush mode to manual when in a read-only transaction.
 *
 * @author Burt Beckwith
 */
@CompileStatic
@Slf4j
class GrailsHibernateTransactionManager extends HibernateTransactionManager {

    final FlushMode defaultFlushMode

    GrailsHibernateTransactionManager(SessionFactory sessionFactory, DataSource dataSource, FlushMode defaultFlushMode = FlushMode.AUTO) {
        super(sessionFactory)
        if (dataSource != null) {
            setDataSource(dataSource)
        }
        this.defaultFlushMode = defaultFlushMode
    }

    @Override
    protected void prepareSessionForTransaction(Session session, SessionHolder sessionHolder, TransactionDefinition definition) {
        if (definition.isReadOnly()) {
            // always set to manual; the base class doesn't because the OSIV has already registered a session
            FlushMode currentFlushMode = session.getHibernateFlushMode()
            if (currentFlushMode != FlushMode.MANUAL) {
                if (sessionHolder.previousFlushMode == null) {
                    sessionHolder.previousFlushMode = currentFlushMode
                }
                session.setHibernateFlushMode(FlushMode.MANUAL)
            }
        } else if (defaultFlushMode != FlushMode.AUTO) {
            FlushMode currentFlushMode = session.getHibernateFlushMode()
            if (currentFlushMode != defaultFlushMode) {
                if (sessionHolder.previousFlushMode == null) {
                    sessionHolder.previousFlushMode = currentFlushMode
                }
                session.setHibernateFlushMode(defaultFlushMode)
            }
        }
    }
}

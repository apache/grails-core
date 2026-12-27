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
package grails.orm;

import org.hibernate.Session;
import org.hibernate.SessionFactory;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import org.grails.orm.hibernate.support.hibernate7.SessionHolder;

/**
 * The session that the calls of a {@link HibernateCriteriaBuilder} run in: the one already bound to the thread, or
 * one that is opened and bound for the builder and closed when a call ends, whether it returns or throws.
 */
final class CriteriaSession {

    private final SessionFactory sessionFactory;
    private final boolean participating;

    /** The holder that this object bound, until it closes it; another holder bound later is not its own. */
    private SessionHolder ownedSessionHolder;

    private CriteriaSession(SessionFactory sessionFactory, SessionHolder ownedSessionHolder) {
        this.sessionFactory = sessionFactory;
        this.participating = ownedSessionHolder == null;
        this.ownedSessionHolder = ownedSessionHolder;
    }

    @SuppressWarnings("PMD.CloseResource")
    static CriteriaSession open(SessionFactory sessionFactory) {
        if (TransactionSynchronizationManager.hasResource(sessionFactory)) {
            return new CriteriaSession(sessionFactory, null);
        }
        Session session = sessionFactory.openSession();
        SessionHolder sessionHolder = new SessionHolder(session);
        TransactionSynchronizationManager.bindResource(sessionFactory, sessionHolder);
        return new CriteriaSession(sessionFactory, sessionHolder);
    }

    /** Whether the session was already bound, so that it belongs to the caller. */
    boolean isParticipating() {
        return participating;
    }

    /** Whether the session that this object opened is still the one bound to the thread. */
    boolean ownsBoundSession() {
        return ownedSessionHolder != null && TransactionSynchronizationManager.getResource(sessionFactory) == ownedSessionHolder;
    }

    /** Unbinds and closes the session that this object opened, once; any other session is left as it is. */
    @SuppressWarnings("PMD.NullAssignment")
    void close() {
        if (ownsBoundSession()) {
            TransactionSynchronizationManager.unbindResource(sessionFactory);
            if (ownedSessionHolder.getSession().isOpen()) {
                ownedSessionHolder.getSession().close();
            }
            ownedSessionHolder = null;
        }
    }
}

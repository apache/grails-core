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
 * one that is opened and bound for the builder and closed when a call ends.
 */
final class CriteriaSession {

    private final SessionFactory sessionFactory;
    private final boolean participating;

    private CriteriaSession(SessionFactory sessionFactory, boolean participating) {
        this.sessionFactory = sessionFactory;
        this.participating = participating;
    }

    @SuppressWarnings("PMD.CloseResource")
    static CriteriaSession open(SessionFactory sessionFactory) {
        if (TransactionSynchronizationManager.hasResource(sessionFactory)) {
            return new CriteriaSession(sessionFactory, true);
        }
        Session session = sessionFactory.openSession();
        TransactionSynchronizationManager.bindResource(sessionFactory, new SessionHolder(session));
        return new CriteriaSession(sessionFactory, false);
    }

    /** Whether the session was already bound, so that it belongs to the caller. */
    boolean isParticipating() {
        return participating;
    }

    /** Unbinds and closes the session, unless it belongs to the caller. */
    void close() {
        if (!participating) {
            SessionHolder sessionHolder = (SessionHolder) TransactionSynchronizationManager.unbindResource(sessionFactory);
            if (sessionHolder.getSession().isOpen()) {
                sessionHolder.getSession().close();
            }
        }
    }
}

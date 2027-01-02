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
package org.grails.orm.hibernate.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import groovy.transform.Internal;

import org.hibernate.FlushMode;
import org.hibernate.engine.spi.LoadQueryInfluencers;
import org.hibernate.engine.spi.QueryParameters;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.AutoFlushEvent;
import org.hibernate.event.spi.AutoFlushEventListener;
import org.hibernate.event.spi.EventSource;
import org.hibernate.event.spi.EventType;
import org.hibernate.internal.CriteriaImpl;
import org.hibernate.loader.criteria.CriteriaLoader;
import org.hibernate.loader.spi.AfterLoadAction;
import org.hibernate.persister.entity.OuterJoinLoadable;
import org.hibernate.transform.ResultTransformer;

@Internal
public final class ProjectedRowCount {

    private ProjectedRowCount() {
    }

    /** Counts the rows of an unpaged, unordered projected criteria without loading its results. */
    public static int count(SessionImplementor implementor, CriteriaImpl projected, OuterJoinLoadable persister, FlushMode flushMode) {
        // The unwrapped query has the same cache key but returns projected rows, not their count.
        projected.setCacheable(false);
        SessionFactoryImplementor factory = implementor.getFactory();
        String rootName = projected.getEntityOrClassName();
        CriteriaLoader loader = new ProjectedCountLoader(persister, factory, projected, rootName, implementor.getLoadQueryInfluencers());
        // CriteriaImpl.list() flushes what the query reads, as the flush mode of the criteria or the session says, before it calls the
        // loader, inside a transaction; the loader is called here, so that step is done here, or a change of a managed instance is not in the count
        FlushMode previousFlushMode = implementor.getHibernateFlushMode();
        if (flushMode != null) {
            implementor.setHibernateFlushMode(flushMode);
        }
        List<?> counted;
        try {
            // SessionImpl.autoFlushIfRequired flushes only inside a transaction: outside one, a query writes nothing
            if (implementor.isTransactionInProgress()) {
                factory.getServiceRegistry().getService(EventListenerRegistry.class).getEventListenerGroup(EventType.AUTO_FLUSH)
                        .fireEventOnEachListener(new AutoFlushEvent(loader.getQuerySpaces(), (EventSource) implementor), AutoFlushEventListener::onAutoFlush);
            }
            counted = loader.list(implementor);
        }
        finally {
            implementor.setHibernateFlushMode(previousFlushMode);
            // SessionImpl.list ends each operation as this does: outside a transaction the connection goes back as the connection handling mode says
            if (!implementor.isTransactionInProgress()) {
                implementor.getJdbcCoordinator().afterTransaction();
            }
        }
        return ((Number) counted.get(0)).intValue();
    }

    /**
     * Runs the projected query that Hibernate builds for a criteria, inside <code>select count(*) from (...)</code>, so the
     * database counts the rows. Hibernate binds the parameters of the query as it does for
     * the query itself.
     */
    private static final class ProjectedCountLoader extends CriteriaLoader {

        ProjectedCountLoader(OuterJoinLoadable persister, SessionFactoryImplementor factory, CriteriaImpl criteria, String rootEntityName,
                         LoadQueryInfluencers loadQueryInfluencers) {
            super(persister, factory, criteria, rootEntityName, loadQueryInfluencers);
        }

        @Override
        protected String preprocessSQL(String sql, QueryParameters parameters, SessionFactoryImplementor factory,
                                       List<AfterLoadAction> afterLoadActions) {
            return "select count(*) from (" + super.preprocessSQL(sql, parameters, factory, afterLoadActions) + ") grouped_rows";
        }

        @Override
        protected Object[] getResultRow(Object[] row, ResultSet rs, SharedSessionContractImplementor session) throws SQLException {
            return new Object[] {rs.getLong(1)};
        }

        @Override
        protected Object getResultColumnOrRow(Object[] row, ResultTransformer transformer, ResultSet rs,
                                              SharedSessionContractImplementor session) throws SQLException {
            return rs.getLong(1);
        }
    }

}

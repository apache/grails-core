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

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.hibernate.Criteria;
import org.hibernate.HibernateException;
import org.hibernate.Session;
import org.hibernate.criterion.Projection;
import org.hibernate.criterion.Projections;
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

import org.grails.orm.hibernate.GrailsHibernateTemplate;
import org.grails.orm.hibernate.query.HibernateQuery;

/**
 * A result list for Criteria list calls, which is aware of the totalCount for
 * the paged result.
 *
 * @author Siegfried Puchbauer
 * @since 1.0
 * @deprecated Use {@link org.grails.orm.hibernate.query.PagedResultList} instead.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
@Deprecated(forRemoval = true)
public class PagedResultList extends org.grails.orm.hibernate.query.PagedResultList {

    private transient GrailsHibernateTemplate hibernateTemplate;
    private final Criteria criteria;

    /** The flush mode that the arguments of the page asked for; the count behind the total uses it too. Set by the criteria builder. */
    org.hibernate.FlushMode flushMode;

    public PagedResultList(GrailsHibernateTemplate template, Criteria crit) {
        super(template, null, null, null, null, null);
        resultList = crit.list();
        criteria = crit;
        hibernateTemplate = template;
    }

    public PagedResultList(GrailsHibernateTemplate template, HibernateQuery query) {
        super(template, null, null, null, null, null);
        resultList = query.listForCriteria();
        criteria = query.getHibernateCriteria();
        hibernateTemplate = template;
    }

    @Override
    protected void initialize() {
        // no-op, already initialized
    }

    @Override
    public int getTotalCount() {
        if (totalCount == Integer.MIN_VALUE) {
            totalCount = hibernateTemplate.execute(new GrailsHibernateTemplate.HibernateCallback<>() {
                public Integer doInHibernate(Session session) throws HibernateException, SQLException {
                    CriteriaImpl impl = (CriteriaImpl) criteria;
                    Projection projection = impl.getProjection();
                    if (projection != null && projection.isGrouped() && impl.getProjectionCriteria() == impl) {
                        // the session the application holds may be a decorator or a proxy of Session alone: the native session it wraps is used from here
                        SessionImplementor implementor = (SessionImplementor) session.unwrap(Session.class);
                        // a grouping of a subcriteria, or a root that is not a mapped entity (an interface of mapped classes), keeps the count of rows
                        Object persister = implementor.getFactory().getMetamodel().entityPersisters().get(impl.getEntityOrClassName());
                        if (persister instanceof OuterJoinLoadable) {
                            return countGroups(implementor, impl, projection, (OuterJoinLoadable) persister);
                        }
                    }
                    Criteria totalCriteria = totalCriteria(session, impl);
                    totalCriteria.setProjection(Projections.rowCount());
                    return ((Number) totalCriteria.uniqueResult()).intValue();
                }
            });
        }
        return totalCount;
    }

    private Criteria totalCriteria(Session session, CriteriaImpl impl) {
        Criteria totalCriteria = rootOfTotalCriteria(session, impl);
        Iterator entryIterator = impl.iterateExpressionEntries();
        while (entryIterator.hasNext()) {
            CriteriaImpl.CriterionEntry entry = (CriteriaImpl.CriterionEntry) entryIterator.next();
            totalCriteria.add(entry.getCriterion());
        }
        Iterator subcriteriaIterator = impl.iterateSubcriteria();
        while (subcriteriaIterator.hasNext()) {
            CriteriaImpl.Subcriteria sub = (CriteriaImpl.Subcriteria) subcriteriaIterator.next();
            totalCriteria.createAlias(sub.getPath(), sub.getAlias(), sub.getJoinType(), sub.getWithClause());
        }
        return totalCriteria;
    }

    private Criteria rootOfTotalCriteria(Session session, CriteriaImpl impl) {
        // the root alias of the page's criteria, as a property of the grouped or restricted query may name it, as in i.city
        Criteria totalCriteria = session.createCriteria(impl.getEntityOrClassName(), impl.getAlias());
        hibernateTemplate.applySettings(totalCriteria);
        // the count has to read the data the page read: the flush mode and the timeout of the page's arguments are its too
        if (flushMode != null) {
            totalCriteria.setFlushMode(flushMode);
        }
        if (impl.getTimeout() != null) {
            totalCriteria.setTimeout(impl.getTimeout());
        }

        return totalCriteria;
    }

    /**
     * Joins the associations of the page's criteria to the copy, each to the copy of the criteria it was created on, because the path of a
     * nested criteria is relative to its parent: attached to the root, <code>address</code> of <code>customer</code> would be the address of the root.
     * The restrictions follow the same rule.
     */
    private static void joinAsNested(CriteriaImpl impl, Criteria copyOfRoot) {
        Map<Criteria, Criteria> copies = new IdentityHashMap<>();
        copies.put(impl, copyOfRoot);
        Iterator subcriteriaIterator = impl.iterateSubcriteria();
        while (subcriteriaIterator.hasNext()) {
            CriteriaImpl.Subcriteria sub = (CriteriaImpl.Subcriteria) subcriteriaIterator.next();
            copies.put(sub, copies.get(sub.getParent()).createCriteria(sub.getPath(), sub.getAlias(), sub.getJoinType(), sub.getWithClause()));
        }
        // a restriction belongs to the criteria it was added to: on the root, one of a nested criteria would name a property the root may not have
        Iterator entryIterator = impl.iterateExpressionEntries();
        while (entryIterator.hasNext()) {
            CriteriaImpl.CriterionEntry entry = (CriteriaImpl.CriterionEntry) entryIterator.next();
            copies.get(entry.getCriteria()).add(entry.getCriterion());
        }
    }

    /**
     * The number of groups of a grouped criteria, counted by the database as the rows of the grouped query, so a group
     * whose values are all null is one group, whatever the number of columns of the grouped properties.
     */
    private int countGroups(SessionImplementor implementor, CriteriaImpl impl, Projection projection, OuterJoinLoadable persister) {
        CriteriaImpl grouped = (CriteriaImpl) rootOfTotalCriteria(implementor, impl);
        joinAsNested(impl, grouped);
        grouped.setProjection(projection);
        // the query cache keys a result on the grouped query, which holds the groups of an unpaged list, not their number
        grouped.setCacheable(false);
        SessionFactoryImplementor factory = implementor.getFactory();
        String rootName = grouped.getEntityOrClassName();
        CriteriaLoader loader = new GroupCountLoader(persister, factory, grouped, rootName, implementor.getLoadQueryInfluencers());
        // CriteriaImpl.list() flushes what the query reads, as the flush mode of the criteria or the session says, before it calls the
        // loader, inside a transaction; the loader is called here, so that step is done here, or a change of a managed instance is not in the count
        org.hibernate.FlushMode previousFlushMode = implementor.getHibernateFlushMode();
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
     * Runs the grouped query that Hibernate builds for a criteria, inside <code>select count(*) from (...)</code>, so the
     * database counts the groups. Hibernate binds the parameters of the query as it does for
     * the query itself.
     */
    private static final class GroupCountLoader extends CriteriaLoader {

        GroupCountLoader(OuterJoinLoadable persister, SessionFactoryImplementor factory, CriteriaImpl criteria, String rootEntityName,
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

    public void setTotalCount(int totalCount) {
        this.totalCount = totalCount;
    }
}

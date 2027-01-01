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
package org.grails.orm.hibernate;

import java.io.Serializable;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import javax.sql.DataSource;

import groovy.lang.Closure;
import org.codehaus.groovy.runtime.DefaultGroovyMethods;

import jakarta.persistence.PersistenceException;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;

import org.hibernate.FlushMode;
import org.hibernate.HibernateException;
import org.hibernate.JDBCException;
import org.hibernate.LockMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.engine.jdbc.connections.spi.ConnectionProvider;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.event.spi.EventSource;
import org.hibernate.query.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.jdbc.support.SQLErrorCodeSQLExceptionTranslator;
import org.springframework.jdbc.support.SQLExceptionTranslator;
import org.springframework.util.Assert;

import org.grails.orm.hibernate.support.hibernate7.DefaultTransactionResources;
import org.grails.orm.hibernate.support.hibernate7.SessionFactoryUtils;
import org.grails.orm.hibernate.support.hibernate7.SessionHolder;
import org.grails.orm.hibernate.support.hibernate7.TransactionResources;

@SuppressWarnings({"PMD.CloseResource", "PMD.DataflowAnomalyAnalysis", "PMD.CompareObjectsWithEquals", "PMD.EmptyIfStmt"
})
public class GrailsHibernateTemplate implements IHibernateTemplate {

    /**
     * Never flush is a good strategy for read-only units of work.
     * Hibernate will not track and look
     * for changes in this case, avoiding any overhead of modification detection.
     *
     * <p>In case of an existing Session, FLUSH_NEVER will turn the flush mode to NEVER for the scope
     * of the current operation, resetting the previous flush mode afterwards.
     *
     * @see #setFlushMode
     */
    public static final int FLUSH_NEVER = 0;
    /**
     * Automatic flushing is the default mode for a Hibernate Session. A session will get flushed on
     * transaction commit, and on certain find operations that might involve already modified
     * instances, but not after each unit of work like with eager flushing.
     *
     * <p>In case of an existing Session, FLUSH_AUTO will participate in the existing flush mode, not
     * modifying it for the current operation. This in particular means that this setting will not
     * modify an existing flush mode NEVER, in contrast to FLUSH_EAGER.
     *
     * @see #setFlushMode
     */
    public static final int FLUSH_AUTO = 1;
    /**
     * Eager flushing leads to immediate synchronization with the database, even if in a transaction.
     * This causes inconsistencies to show up and throw a respective exception immediately, and JDBC
     * access code that participates in the same transaction will see the changes as the database is
     * already aware of them then. But the drawbacks are:
     *
     * <ul>
     *   <li>additional communication roundtrips with the database, instead of a single batch at
     *       transaction commit;
     *   <li>the fact that an actual database rollback is needed if the Hibernate transaction rolls
     *       back (due to already submitted SQL statements).
     * </ul>
     *
     * <p>In case of an existing Session, FLUSH_EAGER will turn the flush mode to AUTO for the scope
     * of the current operation and issue a flush at the end, resetting the previous flush mode
     * afterwards.
     *
     * @see #setFlushMode
     */
    public static final int FLUSH_EAGER = 2;
    /**
     * Flushing at commit only is intended for units of work where no intermediate flushing is
     * desired, not even for find operations that might involve already modified instances.
     *
     * <p>In case of an existing Session, FLUSH_COMMIT will turn the flush mode to COMMIT for the
     * scope of the current operation, resetting the previous flush mode afterwards. The only
     * exception is an existing flush mode NEVER, which will not be modified through this setting.
     *
     * @see #setFlushMode
     */
    public static final int FLUSH_COMMIT = 3;
    /**
     * Flushing before every query statement is rarely necessary. It is only available for special
     * needs.
     *
     * <p>In case of an existing Session, FLUSH_ALWAYS will turn the flush mode to ALWAYS for the
     * scope of the current operation, resetting the previous flush mode afterwards.
     *
     * @see #setFlushMode
     */
    public static final int FLUSH_ALWAYS = 4;

    private static final Logger LOG = LoggerFactory.getLogger(GrailsHibernateTemplate.class);
    protected boolean exposeNativeSession = true;
    protected boolean cacheQueries = false;
    protected SessionFactory sessionFactory;
    protected DataSource dataSource = null;
    protected SQLExceptionTranslator jdbcExceptionTranslator;
    protected int flushMode = FLUSH_AUTO;
    private boolean osivReadOnly;
    private boolean passReadOnlyToHibernate = false;
    private boolean applyFlushModeOnlyToNonExistingTransactions = false;
    private boolean lazyConnection = false;
    protected TransactionResources txResources = new DefaultTransactionResources();

    protected GrailsHibernateTemplate() {
        // for testing
    }

    public GrailsHibernateTemplate(SessionFactory sessionFactory) {
        Assert.notNull(sessionFactory, "Property 'sessionFactory' is required");
        this.sessionFactory = sessionFactory;

        ConnectionProvider connectionProvider = ((SessionFactoryImplementor) sessionFactory)
                .getServiceRegistry()
                .getService(ConnectionProvider.class);
        DataSource ds = connectionProvider != null ? connectionProvider.unwrap(DataSource.class) : null;
        if (ds != null) {
            if (ds instanceof TransactionAwareDataSourceProxy transactionAwareProxy) {
                DataSource target = transactionAwareProxy.getTargetDataSource();
                if (target instanceof org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy) {
                    this.lazyConnection = true;
                }
                if (target != null) {
                    this.dataSource = target;
                }
            } else {
                if (ds instanceof org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy) {
                    this.lazyConnection = true;
                }
                this.dataSource = ds;
            }
            jdbcExceptionTranslator = new SQLErrorCodeSQLExceptionTranslator(this.dataSource);
        } else {
            // must be in unit test mode, setup default translator
            SQLErrorCodeSQLExceptionTranslator sqlErrorCodeSQLExceptionTranslator =
                    new SQLErrorCodeSQLExceptionTranslator();
            sqlErrorCodeSQLExceptionTranslator.setDatabaseProductName("H2");
            jdbcExceptionTranslator = sqlErrorCodeSQLExceptionTranslator;
        }
    }

    public GrailsHibernateTemplate(SessionFactory sessionFactory, HibernateDatastore datastore) {
        this(sessionFactory);
        if (datastore != null) {
            cacheQueries = datastore.isCacheQueries();
            this.osivReadOnly = datastore.isOsivReadOnly();
            this.passReadOnlyToHibernate = datastore.isPassReadOnlyToHibernate();
            this.flushMode = hibernateFlushModeToConstant(datastore.getDefaultFlushMode());
        }
    }

    public GrailsHibernateTemplate(SessionFactory sessionFactory, HibernateDatastore datastore, int defaultFlushMode) {
        this(sessionFactory);
        if (datastore != null) {
            cacheQueries = datastore.isCacheQueries();
            this.osivReadOnly = datastore.isOsivReadOnly();
            this.passReadOnlyToHibernate = datastore.isPassReadOnlyToHibernate();
        }
        this.flushMode = defaultFlushMode;
    }

    /** Maps a Hibernate {@link FlushMode} to one of the {@code FLUSH_*} constants of this class. */
    static int hibernateFlushModeToConstant(FlushMode mode) {
        return switch (mode) {
            case MANUAL -> FLUSH_NEVER;
            case COMMIT -> FLUSH_COMMIT;
            case ALWAYS -> FLUSH_ALWAYS;
            default -> FLUSH_AUTO;
        };
    }

    @Override
    public <T> T execute(Closure<T> callable) {
        @SuppressWarnings("unchecked")
        HibernateCallback<T> hibernateCallback =
                (HibernateCallback<T>) DefaultGroovyMethods.asType(callable, HibernateCallback.class);
        return execute(hibernateCallback);
    }

    @SuppressWarnings("PMD.DataflowAnomalyAnalysis")
    @Override
    public <T> T executeWithNewSession(final Closure<T> callable) {
        SessionHolder sessionHolder = (SessionHolder) txResources.getResource(sessionFactory);
        OuterSessionLifecycleStrategy strategy = OuterSessionLifecycleStrategy.from(
                sessionHolder, sessionFactory, dataSource, txResources, lazyConnection);

        Session newSession = null;
        try {
            strategy.prepare();
            strategy.suspendAndUnbind();

            newSession = sessionFactory.openSession();
            applyFlushMode(newSession, false);
            sessionHolder = new SessionHolder(newSession);
            txResources.bindResource(sessionFactory, sessionHolder);

            final Session scopedSession = newSession;
            return doExecute(callable::call, false, scopedSession, true);
        } finally {
            boolean cleaned = false;
            try {
                cleanupNewSession(newSession);
                cleaned = true;
            } finally {
                if (!cleaned) {
                    // the cleanup failed part-way: what it left bound for the new session would make binding the
                    // outer one fail, and the outer session goes back whether or not the new one could be cleaned up
                    txResources.unbindResourceIfPossible(sessionFactory);
                    if (dataSource != null) {
                        txResources.unbindResourceIfPossible(dataSource);
                    }
                }
                strategy.restore();
            }
        }
    }

    private void cleanupNewSession(Session newSession) {
        if (txResources.isSynchronizationActive()) {
            txResources.clearSynchronization();
        }
        txResources.unbindResourceIfPossible(sessionFactory);
        ConnectionHolder connectionHolder = dataSource != null ?
                (ConnectionHolder) txResources.unbindResourceIfPossible(dataSource) : null;
        try {
            if (connectionHolder != null && dataSource != null &&
                    !(dataSource instanceof org.grails.datastore.gorm.jdbc.MultiTenantDataSource) &&
                    !connectionHolder.getConnection().isClosed()) {
                Connection conn = connectionHolder.getConnection();
                DataSourceUtils.releaseConnection(conn, dataSource);
            }
        } catch (SQLException e) {
            if (LOG.isDebugEnabled()) {
                LOG.debug(
                        "Could not close opened JDBC connection. Did the application close the connection manually?: " +
                                e.getMessage());
            }
        }

        if (newSession != null) {
            SessionFactoryUtils.closeSession(newSession);
        }
    }

    @Override
    public <T1> T1 executeWithExistingOrCreateNewSession(SessionFactory sessionFactory, Closure<T1> callable) {
        SessionHolder sessionHolder = (SessionHolder) txResources.getResource(sessionFactory);
        if (sessionHolder == null) {
            return executeWithNewSession(callable);
        } else {
            return callable.call(sessionHolder.getSession());
        }
    }

    @Override
    public SessionFactory getSessionFactory() {
        return sessionFactory;
    }

    @Override
    public void applySettings(org.hibernate.query.Query<?> query) {
        if (exposeNativeSession) {
            prepareQuery(query);
        }
    }

    public boolean isCacheQueries() {
        return cacheQueries;
    }

    public void setCacheQueries(boolean cacheQueries) {
        this.cacheQueries = cacheQueries;
    }

    @SuppressWarnings("PMD.PreserveStackTrace")
    public <T> T execute(HibernateCallback<T> action) throws DataAccessException {
        return doExecute(action, false);
    }

    public List<?> executeFind(HibernateCallback<?> action) throws DataAccessException {
        Object result = doExecute(action, false);
        if (result != null && !(result instanceof List)) {
            throw new InvalidDataAccessApiUsageException(
                    "Result object returned from HibernateCallback isn't a List: [" + result + "]");
        }
        return (List<?>) result;
    }

    protected boolean shouldPassReadOnlyToHibernate() {
        if ((passReadOnlyToHibernate || osivReadOnly) &&
                txResources.hasResource(getSessionFactory())) {
            if (txResources.isActualTransactionActive()) {
                return passReadOnlyToHibernate && txResources.isCurrentTransactionReadOnly();
            } else {
                return osivReadOnly;
            }
        } else {
            return false;
        }
    }

    public boolean isOsivReadOnly() {
        return osivReadOnly;
    }

    public void setOsivReadOnly(boolean osivReadOnly) {
        this.osivReadOnly = osivReadOnly;
    }

    /**
     * Execute the action specified by the given action object within a Session.
     *
     * @param action callback object that specifies the Hibernate action
     * @param enforceNativeSession whether to enforce exposure of the native Hibernate Session to
     *     callback code
     * @return a result object returned by the action, or <code>null</code>
     * @throws org.springframework.dao.DataAccessException in case of Hibernate errors
     */
    @SuppressWarnings("PMD.PreserveStackTrace")
    protected <T> T doExecute(HibernateCallback<T> action, boolean enforceNativeSession) throws DataAccessException {

        Assert.notNull(action, "Callback object must not be null");

        return doExecute(action, enforceNativeSession, getSession(), false);
    }

    /**
     * Runs the callback against the given session. {@link #getSession()} is not called for a session the caller
     * has just bound itself: it would register the holder with the surrounding synchronization, and a transaction
     * manager that begins inside the callback would then open a second session instead of using this one.
     *
     * @param newSessionScope true when the session was opened by {@code withNewSession}: the closure may begin and
     *        commit its own write transaction on it, so the session is not marked read-only, and it is flushed
     *        after the callback only while a transaction is still active on it
     */
    private <T> T doExecute(HibernateCallback<T> action, boolean enforceNativeSession, Session session,
            boolean newSessionScope) throws DataAccessException {
        boolean existingTransaction = isSessionTransactional(session);
        if (existingTransaction) {
            LOG.debug("Found thread-bound Session for HibernateTemplate");
        }

        FlushMode previousFlushMode = null;
        try {
            previousFlushMode = applyFlushMode(session, existingTransaction);
            if (!newSessionScope && shouldPassReadOnlyToHibernate()) {
                session.setDefaultReadOnly(true);
            }
            Session sessionToExpose =
                    (enforceNativeSession || exposeNativeSession ? session : createSessionProxy(session));
            T result = action.doInHibernate(sessionToExpose);
            if (!newSessionScope || hasActiveTransaction(session)) {
                flushIfNecessary(session, existingTransaction);
            }
            return result;
        } catch (HibernateException ex) {
            throw convertHibernateAccessException(ex);
        } catch (PersistenceException ex) {
            if (ex.getCause() instanceof HibernateException hibernateException) {
                throw SessionFactoryUtils.convertHibernateAccessException(hibernateException);
            }
            throw ex;
        } catch (SQLException ex) {
            String task = "Hibernate-related JDBC operation";
            DataAccessException translated = jdbcExceptionTranslator.translate(task, null, ex);
            throw translated != null ? translated : new UncategorizedSQLException(task, null, ex);
        } finally {
            if (existingTransaction) {
                LOG.debug("Not closing pre-bound Hibernate Session after HibernateTemplate");
                if (previousFlushMode != null) {
                    session.setHibernateFlushMode(previousFlushMode);
                }
            } else {
                SessionFactoryUtils.closeSession(session);
            }
        }
    }

    private static boolean hasActiveTransaction(Session session) {
        // not getTransaction(): a session that Hibernate does not let its transaction be asked for throws there
        // with hibernate.transaction.auto_close_session, ending a transaction has closed the session
        return session.isOpen() && session.isJoinedToTransaction();
    }

    protected boolean isSessionTransactional(Session session) {
        SessionHolder sessionHolder = (SessionHolder) txResources.getResource(sessionFactory);
        return sessionHolder != null && sessionHolder.getSession() == session;
    }

    public Session getSession() {
        try {
            return sessionFactory.getCurrentSession();
        } catch (HibernateException ex) {
            throw new DataAccessResourceFailureException("Could not obtain current Hibernate Session", ex);
        }
    }

    /**
     * Create a close-suppressing proxy for the given Hibernate Session. The proxy also prepares
     * returned Query and Criteria objects.
     *
     * @param session the Hibernate Session to create a proxy for
     * @return the Session proxy
     * @see org.hibernate.Session#close()
     * @see #prepareQuery
     * @see #prepareCriteria
     */
    protected Session createSessionProxy(Session session) {
        Class<?>[] sessionIfcs;
        Class<?> mainIfc = Session.class;
        if (session instanceof EventSource) {
            sessionIfcs = new Class[] {mainIfc, EventSource.class};
        } else if (session instanceof SessionImplementor) {
            sessionIfcs = new Class[] {mainIfc, SessionImplementor.class};
        } else {
            sessionIfcs = new Class[] {mainIfc};
        }
        return (Session) Proxy.newProxyInstance(
                Thread.currentThread().getContextClassLoader(),
                sessionIfcs,
                new CloseSuppressingInvocationHandler(session, this));
    }

    @Override
    public <T> T get(final Class<T> entityClass, final Serializable id) throws DataAccessException {
        return doExecute(session -> session.find(entityClass, id), true);
    }

    @Override
    public <T> T get(final Class<T> entityClass, final Serializable id, final LockMode mode) {
        return lock(entityClass, id, mode);
    }

    @Override
    public void remove(final Object entity) throws DataAccessException {
        doExecute(
                session -> {
                    session.remove(entity);
                    return null;
                },
                true);
    }

    @Override
    public <T> T load(final Class<T> entityClass, final Serializable id) throws DataAccessException {
        return doExecute(session -> session.getReference(entityClass, id), true);
    }

    public <T> T lock(final Class<T> entityClass, final Serializable id, final LockMode lockMode)
            throws DataAccessException {
        return doExecute(session -> session.find(entityClass, id, lockMode), true);
    }

    public <T> List<T> loadAll(final Class<T> entityClass) throws DataAccessException {
        return doExecute(
                session -> {
                    final CriteriaBuilder criteriaBuilder = session.getCriteriaBuilder();
                    final CriteriaQuery<T> query = criteriaBuilder.createQuery(entityClass);
                    query.from(entityClass);
                    final Query<T> jpaQuery = session.createQuery(query);
                    prepareCriteria(jpaQuery);
                    return jpaQuery.getResultList();
                },
                true);
    }

    @Override
    public boolean contains(final Object entity) throws DataAccessException {
        return doExecute(session -> session.contains(entity), true);
    }

    @Override
    public void evict(final Object entity) throws DataAccessException {
        doExecute(
                session -> {
                    session.evict(entity);
                    return null;
                },
                true);
    }

    @Override
    public void lock(final Object entity, final LockMode lockMode) throws DataAccessException {
        doExecute(
                session -> {
                    session.lock(entity, lockMode);
                    return null;
                },
                true);
    }

    @Override
    public void refresh(final Object entity) throws DataAccessException {
        refresh(entity, null);
    }

    public void refresh(final Object entity, final LockMode lockMode) throws DataAccessException {
        doExecute(
                session -> {
                    if (lockMode == null) {
                        session.refresh(entity);
                    } else {
                        session.refresh(entity, lockMode);
                    }
                    return null;
                },
                true);
    }

    public boolean isExposeNativeSession() {
        return exposeNativeSession;
    }

    public void setExposeNativeSession(boolean exposeNativeSession) {
        this.exposeNativeSession = exposeNativeSession;
    }

    /**
     * Prepare the given Query object, applying cache settings and/or a transaction timeout.
     *
     * @param query the Query object to prepare
     */
    void prepareQuery(org.hibernate.query.Query<?> query) {
        internalQuery(query);
    }

    private void internalQuery(Query<?> query) {
        if (cacheQueries) {
            query.setCacheable(true);
        }
        if (shouldPassReadOnlyToHibernate()) {
            query.setReadOnly(true);
        }
        SessionHolder sessionHolder = (SessionHolder) txResources.getResource(sessionFactory);
        if (sessionHolder != null && sessionHolder.hasTimeout()) {
            query.setTimeout(sessionHolder.getTimeToLiveInSeconds());
        }
    }

    /**
     * Prepare the given Query object, applying cache settings and/or a transaction timeout.
     *
     * @param jpaQuery the Query object to prepare
     */
    <T> void prepareCriteria(Query<T> jpaQuery) {
        internalQuery(jpaQuery);
    }

    /** Return if a flush should be forced after executing the callback code. */
    @Override
    public int getFlushMode() {
        return flushMode;
    }

    /**
     * Set the flush behavior to one of the constants in this class. Default is FLUSH_AUTO.
     *
     * @see #FLUSH_AUTO
     */
    @Override
    public void setFlushMode(int flushMode) {
        this.flushMode = flushMode;
    }

    /**
     * Apply the flush mode that's been specified for this accessor to the given Session.
     *
     * @param session the current Hibernate Session
     * @param existingTransaction if executing within an existing transaction
     * @return the previous flush mode to restore after the operation, or <code>null</code> if none
     * @see #setFlushMode
     * @see org.hibernate.Session#setFlushMode
     */
    protected FlushMode applyFlushMode(Session session, boolean existingTransaction) {
        if (isApplyFlushModeOnlyToNonExistingTransactions() && existingTransaction) {
            return null;
        }

        if (getFlushMode() == FLUSH_NEVER) {
            if (existingTransaction) {
                FlushMode previousFlushMode = session.getHibernateFlushMode();
                if (!previousFlushMode.lessThan(FlushMode.COMMIT)) {
                    session.setHibernateFlushMode(FlushMode.MANUAL);
                    return previousFlushMode;
                }
            } else {
                session.setHibernateFlushMode(FlushMode.MANUAL);
            }
        } else if (getFlushMode() == FLUSH_EAGER) {
            //noinspection StatementWithEmptyBody
            if (existingTransaction) {
                FlushMode previousFlushMode = session.getHibernateFlushMode();
                if (!previousFlushMode.equals(FlushMode.AUTO)) {
                    session.setHibernateFlushMode(FlushMode.AUTO);
                    return previousFlushMode;
                }
            } else {
                // rely on default FlushMode.AUTO
            }
        } else if (getFlushMode() == FLUSH_COMMIT) {
            if (existingTransaction) {
                FlushMode previousFlushMode = session.getHibernateFlushMode();
                if (previousFlushMode.equals(FlushMode.AUTO) || previousFlushMode.equals(FlushMode.ALWAYS)) {
                    session.setHibernateFlushMode(FlushMode.COMMIT);
                    return previousFlushMode;
                }
            } else {
                session.setHibernateFlushMode(FlushMode.COMMIT);
            }
        } else if (getFlushMode() == FLUSH_ALWAYS) {
            if (existingTransaction) {
                FlushMode previousFlushMode = session.getHibernateFlushMode();
                if (!previousFlushMode.equals(FlushMode.ALWAYS)) {
                    session.setHibernateFlushMode(FlushMode.ALWAYS);
                    return previousFlushMode;
                }
            } else {
                session.setHibernateFlushMode(FlushMode.ALWAYS);
            }
        }
        return null;
    }

    protected void flushIfNecessary(Session session, boolean existingTransaction) throws HibernateException {
        if (getFlushMode() == FLUSH_EAGER || (!existingTransaction && getFlushMode() != FLUSH_NEVER)) {
            LOG.debug("Eagerly flushing Hibernate session");
            session.flush();
        }
    }

    @SuppressWarnings("ConstantConditions")
    protected DataAccessException convertHibernateAccessException(HibernateException ex) {
        if (ex instanceof JDBCException) {
            DataAccessException dae = convertJdbcAccessException((JDBCException) ex, jdbcExceptionTranslator);
            return dae != null ? dae : SessionFactoryUtils.convertHibernateAccessException(ex);
        }
        return SessionFactoryUtils.convertHibernateAccessException(ex);
    }

    @SuppressWarnings("SqlDialectInspection")
    protected DataAccessException convertJdbcAccessException(JDBCException ex, SQLExceptionTranslator translator) {
        String msg = ex.getMessage();
        String sql = ex.getSQL();
        SQLException sqlException = ex.getSQLException();
        return translator.translate("Hibernate operation: " + msg, sql, sqlException);
    }

    @Override
    public void persist(final Object entity) throws DataAccessException {
        doExecute(
                session -> {
                    session.persist(entity);
                    return null;
                },
                true);
    }

    @Override
    public Object merge(final Object entity) throws DataAccessException {
        return doExecute(session -> session.merge(entity), true);
    }

    @Override
    public void flush() throws DataAccessException {
        doExecute(
                session -> {
                    session.flush();
                    return null;
                },
                true);
    }

    @Override
    public void clear() throws DataAccessException {
        doExecute(
                session -> {
                    session.clear();
                    return null;
                },
                true);
    }

    @Override
    public void deleteAll(final Collection<?> objects) {
        execute((HibernateCallback<Void>) session -> {
            for (Object entity : getIterableAsCollection(objects)) {
                session.remove(entity);
            }
            return null;
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    protected Collection getIterableAsCollection(Iterable objects) {
        Collection list;
        if (objects instanceof Collection) {
            list = (Collection) objects;
        } else {
            list = new ArrayList();
            for (Object object : objects) {
                list.add(object);
            }
        }
        return list;
    }

    public boolean isApplyFlushModeOnlyToNonExistingTransactions() {
        return applyFlushModeOnlyToNonExistingTransactions;
    }

    public void setApplyFlushModeOnlyToNonExistingTransactions(boolean applyFlushModeOnlyToNonExistingTransactions) {
        this.applyFlushModeOnlyToNonExistingTransactions = applyFlushModeOnlyToNonExistingTransactions;
    }

    public interface HibernateCallback<T> {

        T doInHibernate(Session session) throws HibernateException, SQLException;
    }
}

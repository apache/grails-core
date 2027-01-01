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
package org.grails.orm.hibernate.cfg;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;

import groovy.lang.Closure;
import groovy.lang.GroovyObject;
import groovy.lang.GroovySystem;
import groovy.lang.MetaClass;

import org.hibernate.FlushMode;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.engine.spi.EntityEntry;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.engine.spi.Status;
import org.hibernate.internal.util.StringHelper;
import org.hibernate.metamodel.mapping.Association;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.ForeignKeyDescriptor;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.query.QueryFlushMode;
import org.hibernate.type.CollectionType;
import org.hibernate.type.ComponentType;
import org.hibernate.type.EntityType;
import org.hibernate.type.ManyToOneType;
import org.hibernate.type.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import grails.gorm.annotation.Entity;
import org.grails.datastore.gorm.GormEnhancer;
import org.grails.datastore.gorm.GormEntity;
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.config.GormProperties;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.proxy.HibernateProxyHandler;
import org.grails.orm.hibernate.query.HibernateQueryArgument;
import org.grails.orm.hibernate.support.HibernateRuntimeUtils;

/**
 * Utility methods for configuring Hibernate inside Grails.
 *
 * @author Graeme Rocher
 * @since 0.4
 */
public class GrailsHibernateUtil extends HibernateRuntimeUtils {

    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#FETCH_SIZE} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_FETCH_SIZE = HibernateQueryArgument.FETCH_SIZE.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#TIMEOUT} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_TIMEOUT = HibernateQueryArgument.TIMEOUT.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#READ_ONLY} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_READ_ONLY = HibernateQueryArgument.READ_ONLY.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#FLUSH_MODE} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_FLUSH_MODE = HibernateQueryArgument.FLUSH_MODE.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#MAX} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_MAX = HibernateQueryArgument.MAX.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#OFFSET} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_OFFSET = HibernateQueryArgument.OFFSET.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#ORDER} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_ORDER = HibernateQueryArgument.ORDER.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#SORT} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_SORT = HibernateQueryArgument.SORT.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#ORDER_DESC} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ORDER_DESC = HibernateQueryArgument.ORDER_DESC.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#ORDER_ASC} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ORDER_ASC = HibernateQueryArgument.ORDER_ASC.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#FETCH} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_FETCH = HibernateQueryArgument.FETCH.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#IGNORE_CASE} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_IGNORE_CASE = HibernateQueryArgument.IGNORE_CASE.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#CACHE} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_CACHE = HibernateQueryArgument.CACHE.value();
    /** @deprecated Use {@link org.grails.orm.hibernate.query.HibernateQueryArgument#LOCK} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String ARGUMENT_LOCK = HibernateQueryArgument.LOCK.value();

    protected static final Logger LOG = LoggerFactory.getLogger(GrailsHibernateUtil.class);

    private static final HibernateProxyHandler DEFAULT_PROXY_HANDLER = new HibernateProxyHandler();

    /**
     * Sets the target object to read-only using the given SessionFactory instance. This avoids
     * Hibernate performing any dirty checking on the object
     *
     * @see #setObjectToReadWrite(Object, org.hibernate.SessionFactory)
     * @param target The target object
     * @param sessionFactory The SessionFactory instance
     */
    @SuppressWarnings("PMD.CloseResource")
    public static void setObjectToReadyOnly(Object target, SessionFactory sessionFactory) {
        Object resource = TransactionSynchronizationManager.getResource(sessionFactory);
        if (resource != null) {
            Session session = sessionFactory.getCurrentSession();
            if (canModifyReadWriteState(session, target)) {
                Object targetToUse = target;
                if (targetToUse instanceof HibernateProxy) {
                    targetToUse = ((HibernateProxy) targetToUse)
                            .getHibernateLazyInitializer()
                            .getImplementation();
                }
                session.setReadOnly(targetToUse, true);
                session.setHibernateFlushMode(FlushMode.MANUAL);
            }
        }
    }

    private static boolean canModifyReadWriteState(Session session, Object target) {
        return session.contains(target) && Hibernate.isInitialized(target);
    }

    /**
     * Sets the target object to read-write, allowing Hibernate to dirty check it and auto-flush
     * changes.
     * <p>
     * Because read-only loads intentionally omit per-entity load-time snapshots, promotion restores
     * Hibernate's {@code loadedState} baseline from the current database snapshot before dirty
     * checking. Versioned entities still detect concurrent modifications through optimistic locking,
     * whereas {@code version false} entities using {@code dynamicUpdate true} that must preserve
     * concurrent non-overlapping column updates should be loaded or refreshed in a writable
     * transaction rather than promoted from a read-only load.
     *
     * @see #setObjectToReadyOnly(Object, org.hibernate.SessionFactory)
     * @param target The target object
     * @param sessionFactory The SessionFactory instance
     */
    @SuppressWarnings({"PMD.CloseResource", "PMD.DataflowAnomalyAnalysis"})
    public static void setObjectToReadWrite(final Object target, SessionFactory sessionFactory) {
        Session session = sessionFactory.getCurrentSession();
        if (!canModifyReadWriteState(session, target)) {
            return;
        }

        Object actualTarget = target;
        if (target instanceof HibernateProxy proxy) {
            actualTarget = proxy.getHibernateLazyInitializer().getImplementation();
        }

        SessionImplementor sessionImpl = (SessionImplementor) session;
        EntityEntry ee = sessionImpl.getPersistenceContextInternal().getEntry(actualTarget);

        if (ee == null) {
            return;
        }

        boolean wasReadOnly = ee.getStatus() == Status.READ_ONLY;
        boolean untrackedManaged = ee.getStatus() == Status.MANAGED && isUntrackedDirtyCheckable(actualTarget);
        if (!wasReadOnly && !untrackedManaged) {
            return;
        }

        EntityPersister persister = ee.getPersister();
        Object id = ee.getId();
        Object[] dbSnapshot = null;
        if (id != null && persister.isMutable()) {
            dbSnapshot = persister.getDatabaseSnapshot(id, sessionImpl);
        }

        if (wasReadOnly) {
            session.setReadOnly(actualTarget, false);
            session.setHibernateFlushMode(FlushMode.AUTO);
        }

        Object[] loadedState = ee.getLoadedState();
        if (dbSnapshot != null && loadedState != null && dbSnapshot.length == loadedState.length) {
            restoreLoadedStateFromDatabaseSnapshot(
                    persister, actualTarget, dbSnapshot, loadedState, sessionImpl);
        } else if (wasReadOnly) {
            incrementVersion(actualTarget);
        }
    }

    private static boolean isUntrackedDirtyCheckable(Object entity) {
        if (!(entity instanceof DirtyCheckable)) {
            return false;
        }
        try {
            PersistentEntity persistentEntity = GormEnhancer.findEntity(Hibernate.getClass(entity));
            if (persistentEntity == null) {
                return false;
            }
            return persistentEntity.getReflector().getDirtyCheckingState(entity) == null;
        } catch (IllegalStateException e) {
            if (LOG.isDebugEnabled()) {
                LOG.debug(e.getMessage(), e);
            }
            return false;
        }
    }

    private static void restoreLoadedStateFromDatabaseSnapshot(
            EntityPersister persister,
            Object entity,
            Object[] dbSnapshot,
            Object[] loadedState,
            SessionImplementor sessionImpl) {
        Object[] currentValues = persister.getValues(entity);
        Type[] propertyTypes = persister.getPropertyTypes();
        SessionFactoryImplementor factory = sessionImpl.getFactory();

        int[] modifiedIndices = persister.findModified(dbSnapshot, currentValues, entity, sessionImpl);
        if (modifiedIndices != null) {
            for (int index : modifiedIndices) {
                Type type = propertyTypes[index];
                if (type instanceof CollectionType || type instanceof ComponentType) {
                    continue;
                }
                loadedState[index] = resolveSnapshotValue(type, dbSnapshot[index], factory, sessionImpl);
            }
        }

        // ManyToOneType.isModified compares identifiers, so when the DB FK is null and the entity now
        // references a transient association (id == null), ensure loadedState preserves the null baseline.
        // Restrict to updatable FK-owning associations so inverse hasOne/OneToOne associations (whose
        // Hibernate 7 database snapshot slot is always null) are not overwritten with null.
        String[] propertyNames = persister.getPropertyNames();
        boolean[] updateability = persister.getPropertyUpdateability();
        for (int i = 0; i < propertyTypes.length; i++) {
            Type type = propertyTypes[i];
            if (isUpdatableForeignKeyAssociation(persister, type, propertyNames[i], updateability, i)) {
                if (dbSnapshot[i] == null && currentValues[i] != null) {
                    loadedState[i] = null;
                } else if (dbSnapshot[i] != null && currentValues[i] == null && loadedState[i] == null) {
                    loadedState[i] = resolveSnapshotValue(type, dbSnapshot[i], factory, sessionImpl);
                }
            }
        }

        // DatabaseSnapshotExecutor skips embeddable sub-fetches in Hibernate 7, so load
        // ComponentType attributes via a NO_FLUSH projection query and compare them directly.
        List<Integer> componentIndices = null;
        for (int i = 0; i < propertyTypes.length; i++) {
            if (propertyTypes[i] instanceof ComponentType) {
                if (componentIndices == null) {
                    componentIndices = new ArrayList<>(2);
                }
                componentIndices.add(i);
            }
        }
        if (componentIndices != null) {
            restoreComponentLoadedState(
                    persister, entity, currentValues, loadedState, propertyTypes, componentIndices, factory, sessionImpl);
        }
    }

    private static boolean isUpdatableForeignKeyAssociation(
            EntityPersister persister,
            Type type,
            String propertyName,
            boolean[] updateability,
            int index) {
        if (!(type instanceof ManyToOneType)) {
            return false;
        }
        if (updateability != null && index < updateability.length && !updateability[index]) {
            return false;
        }
        AttributeMapping attributeMapping = persister.findAttributeMapping(propertyName);
        if (attributeMapping instanceof Association association) {
            return association.getSideNature() == ForeignKeyDescriptor.Nature.KEY;
        }
        return true;
    }

    private static void restoreComponentLoadedState(
            EntityPersister persister,
            Object entity,
            Object[] currentValues,
            Object[] loadedState,
            Type[] propertyTypes,
            List<Integer> componentIndices,
            SessionFactoryImplementor factory,
            SessionImplementor sessionImpl) {
        String[] propertyNames = persister.getPropertyNames();
        StringBuilder hql = new StringBuilder("select ");
        for (int i = 0; i < componentIndices.size(); i++) {
            if (i > 0) {
                hql.append(", ");
            }
            hql.append("e.").append(propertyNames[componentIndices.get(i)]);
        }
        hql.append(" from ").append(persister.getEntityName()).append(" e where e = :entity");

        if (componentIndices.size() == 1) {
            List<Object> results = sessionImpl.createSelectionQuery(hql.toString(), Object.class)
                    .setParameter("entity", entity)
                    .setQueryFlushMode(QueryFlushMode.NO_FLUSH)
                    .getResultList();
            if (!results.isEmpty()) {
                int index = componentIndices.get(0);
                Object dbValue = results.get(0);
                Type type = propertyTypes[index];
                if (type.isDirty(dbValue, currentValues[index], sessionImpl)) {
                    loadedState[index] = dbValue != null ? type.deepCopy(dbValue, factory) : null;
                }
            }
        } else {
            List<Object[]> results = sessionImpl.createSelectionQuery(hql.toString(), Object[].class)
                    .setParameter("entity", entity)
                    .setQueryFlushMode(QueryFlushMode.NO_FLUSH)
                    .getResultList();
            if (!results.isEmpty()) {
                Object[] row = results.get(0);
                for (int i = 0; i < componentIndices.size(); i++) {
                    int index = componentIndices.get(i);
                    Object dbValue = row[i];
                    Type type = propertyTypes[index];
                    if (type.isDirty(dbValue, currentValues[index], sessionImpl)) {
                        loadedState[index] = dbValue != null ? type.deepCopy(dbValue, factory) : null;
                    }
                }
            }
        }
    }

    private static Object resolveSnapshotValue(
            Type type,
            Object dbValue,
            SessionFactoryImplementor factory,
            SessionImplementor sessionImpl) {
        if (dbValue == null) {
            return null;
        }
        if (type instanceof EntityType entityType) {
            if (entityType.isReferenceToPrimaryKey()) {
                return sessionImpl.internalLoad(
                        entityType.getAssociatedEntityName(), dbValue, false, true);
            }
            return entityType.loadByUniqueKey(
                    entityType.getAssociatedEntityName(),
                    entityType.getRHSUniqueKeyPropertyName(),
                    dbValue,
                    sessionImpl);
        }
        return type.deepCopy(dbValue, factory);
    }

    /**
     * Increments the entities version number in order to force an update
     *
     * @param target The target entity
     */
    public static void incrementVersion(Object target) {
        MetaClass metaClass = GroovySystem.getMetaClassRegistry().getMetaClass(target.getClass());
        if (metaClass.hasProperty(target, GormProperties.VERSION) != null) {
            Object version = metaClass.getProperty(target, GormProperties.VERSION);
            if (version instanceof Long) {
                Long newVersion = (Long) version + 1;
                metaClass.setProperty(target, GormProperties.VERSION, newVersion);
            }
        }
    }

    /**
     * Ensures the meta class is correct for a given class
     *
     * @param target The GroovyObject
     * @param persistentClass The persistent class
     */
    public static void ensureCorrectGroovyMetaClass(Object target, Class<?> persistentClass) {
        if (target instanceof GroovyObject go) {
            if (!go.getMetaClass().getTheClass().equals(persistentClass)) {
                go.setMetaClass(GroovySystem.getMetaClassRegistry().getMetaClass(persistentClass));
            }
        }
    }

    /**
     * Unwraps and initializes a HibernateProxy.
     *
     * @param proxy The proxy
     * @return the unproxied instance
     */
    public static Object unwrapProxy(HibernateProxy proxy) {
        return unwrapProxy(proxy, DEFAULT_PROXY_HANDLER);
    }

    public static Object unwrapProxy(HibernateProxy proxy, HibernateProxyHandler handler) {
        return handler.unwrap(proxy);
    }

    /**
     * Returns the proxy for a given association or null if it is not proxied
     *
     * @param obj The object
     * @param associationName The named assoication
     * @return A proxy
     */
    public static HibernateProxy getAssociationProxy(Object obj, String associationName) {
        return getAssociationProxy(obj, associationName, DEFAULT_PROXY_HANDLER);
    }

    public static HibernateProxy getAssociationProxy(Object obj, String associationName, HibernateProxyHandler handler) {
        return handler.getAssociationProxy(obj, associationName);
    }

    /**
     * Checks whether an associated property is initialized and returns true if it is
     *
     * @param obj The name of the object
     * @param associationName The name of the association
     * @return true if is initialized
     */
    public static boolean isInitialized(Object obj, String associationName) {
        return isInitialized(obj, associationName, DEFAULT_PROXY_HANDLER);
    }

    public static boolean isInitialized(Object obj, String associationName, HibernateProxyHandler handler) {
        return handler.isInitialized(obj, associationName);
    }

    /**
     * Unproxies a HibernateProxy. If the proxy is uninitialized, it automatically triggers an
     * initialization. In case the supplied object is null or not a proxy, the object will be returned
     * as-is.
     */
    public static Object unwrapIfProxy(Object instance) {
        return unwrapIfProxy(instance, DEFAULT_PROXY_HANDLER);
    }

    public static Object unwrapIfProxy(Object instance, HibernateProxyHandler handler) {
        return handler.unwrap(instance);
    }

    public static boolean isMappedWithHibernate(PersistentEntity domainClass) {
        return domainClass instanceof GrailsHibernatePersistentEntity;
    }

    public static String qualify(final String prefix, final String name) {
        return StringHelper.qualify(prefix, name);
    }

    public static boolean isNotEmpty(final String string) {
        return StringHelper.isNotEmpty(string);
    }

    public static String unqualify(final String qualifiedName) {
        return StringHelper.unqualify(qualifiedName);
    }

    public static boolean isDomainClass(Class<?> clazz) {
        if (GormEntity.class.isAssignableFrom(clazz)) {
            return true;
        }

        // it's not a closure
        if (Closure.class.isAssignableFrom(clazz)) {
            return false;
        }

        if (clazz.isEnum()) return false;

        Annotation[] allAnnotations = clazz.getAnnotations();
        for (Annotation annotation : allAnnotations) {
            Class<? extends Annotation> type = annotation.annotationType();
            String annName = type.getName();
            if ("grails.persistence.Entity".equals(annName)) {
                return true;
            }
            if (Entity.class.equals(type)) {
                return true;
            }
        }

        Class<?> testClass = clazz;
        while (testClass != null && !GroovyObject.class.equals(testClass) && !Object.class.equals(testClass)) {
            try {
                // make sure the identify and version field exist
                testClass.getDeclaredField(GormProperties.IDENTITY);
                testClass.getDeclaredField(GormProperties.VERSION);

                // passes all conditions return true
                return true;
            } catch (SecurityException e) {
                if (LOG.isTraceEnabled()) {
                    LOG.trace("Security exception checking for GORM fields: {}", e.getMessage());
                }
            } catch (NoSuchFieldException e) {
                if (LOG.isTraceEnabled()) {
                    LOG.trace("Field not found checking for GORM fields: {}", e.getMessage());
                }
            }
            testClass = testClass.getSuperclass();
        }

        return false;
    }
}

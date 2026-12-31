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
package org.grails.datastore.gorm

import grails.gorm.MultiTenant
import grails.gorm.multitenancy.CurrentTenantHolder
import grails.gorm.multitenancy.Tenants
import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import groovy.util.logging.Slf4j
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.MultipleConnectionSourceCapableDatastore
import org.grails.datastore.mapping.multitenancy.MultiTenantCapableDatastore
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.reflect.NameUtils
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * Instance-based resolver for GORM APIs and datastores.
 *
 * @since 8.0.0
 */
@CompileStatic
class GormApiResolver {

    private final GormRegistry registry
    private final GormEnhancerRegistry stateRegistry = GormEnhancerRegistry.getInstance()
    private final PreferredDatastoreSelector preferredDatastoreSelector
    private final QualifiedDatastoreSelector qualifiedDatastoreSelector
    private final ActiveSessionDatastoreSelector activeSessionDatastoreSelector
    private final DefaultDatastoreSelector defaultDatastoreSelector

    GormApiResolver(GormRegistry registry) {
        this.registry = registry
        this.preferredDatastoreSelector = new PreferredDatastoreSelector()
        this.qualifiedDatastoreSelector = new QualifiedDatastoreSelector()
        this.activeSessionDatastoreSelector = new ActiveSessionDatastoreSelector()
        this.defaultDatastoreSelector = new DefaultDatastoreSelector()
    }

    Datastore findDatastore(Class entity, String qualifier = null) {
        int depth = stateRegistry.getResolvingDatastoreDepth()
        if (depth > 5) {
            return registry.datastoresByQualifier.get(ConnectionSource.DEFAULT)
        }

        boolean defaultQualifier = qualifier == null || ConnectionSource.DEFAULT.equals(qualifier)
        Datastore selected
        if (defaultQualifier && entity != null && stateRegistry.getPreferredDatastore() == null) {
            selected = findOnlyDatastore(entity)
            if (selected != null) {
                return selected
            }
        }

        String className = entity != null ? NameUtils.getClassName(entity) : null

        selected = preferredDatastoreSelector.select(registry, stateRegistry, entity, qualifier, className, depth, this)
        if (selected != null) {
            return selected
        }

        if (!defaultQualifier) {
            return qualifiedDatastoreSelector.select(registry, stateRegistry, className, qualifier, depth)
        }

        // Not while a connection block is running: the session it opened belongs to the entity the block names, and
        // an entity the block does not name keeps its own connection rather than following that session.
        if (!GormRegistry.insideConnectionScope()) {
            selected = activeSessionDatastoreSelector.select(registry, className)
            if (selected != null) {
                return selected
            }
        }

        Datastore defaultDs = defaultDatastoreSelector.select(registry, stateRegistry, entity, className, depth, this)

        if (defaultDs == null) {
            defaultDs = registry.getDatastore((Class) null, ConnectionSource.DEFAULT)
        }
        if (defaultDs == null && entity != null) {
            throw stateException(entity)
        }
        return defaultDs
    }

    /**
     * The datastore of an entity that has only one, whatever session is active and whatever tenant is bound: the
     * entity is mapped to no other datastore, so an active session of another is never one of its own, and it does not
     * follow the tenant. This answers the lookups of a typical entity without looking at the resources bound to the
     * thread. It holds inside a connection scope too, as {@link #findDatastore} is given the connection explicitly.
     *
     * @return the datastore, or {@code null} if the entity has to go through the selectors
     */
    private Datastore findOnlyDatastore(Class entity) {
        Datastore datastore = registry.findOnlyDatastore(registry.normalizeEntityKey(entity))
        if (datastore instanceof MultiTenantCapableDatastore && PreferredDatastoreSelector.followsTenant(entity)) {
            return null
        }
        return datastore
    }

    Datastore findDatastoreByType(Class<? extends Datastore> datastoreType) {
        Datastore datastore = registry.datastoresByType.get(datastoreType)
        if (datastore == null) {
            for (entry in registry.datastoresByType.entrySet()) {
                if (datastoreType.isAssignableFrom(entry.key)) {
                    datastore = entry.value
                    break
                }
            }
        }
        if (datastore == null) {
            throw new IllegalStateException("No GORM implementation configured for type [$datastoreType]. Ensure GORM has been initialized correctly")
        }
        return datastore
    }

    /**
     * The datastore of the default connection, the one that {@link grails.gorm.multitenancy.Tenants} and
     * {@code @CurrentTenant} bind the tenant for. It is never a datastore of another connection or, in DATABASE mode,
     * of a tenant, even inside {@link grails.gorm.multitenancy.Tenants#withId(Serializable, Closure)} or while a
     * session of one is bound: such a datastore knows only its own connection, and no tenant is bound for it.
     *
     * @return The datastore
     * @throws IllegalStateException if no datastore is registered for a connection, and no or more than one GORM
     *         implementation is configured
     */
    Datastore findSingleDatastore() {
        Datastore defaultDs = registry.datastoresByQualifier.get(ConnectionSource.DEFAULT)
        if (defaultDs != null) {
            return defaultDs
        }

        if (registry.datastoresByQualifier.size() > 1) {
            return findDatastore(null, null)
        }

        if (registry.datastoresByQualifier.size() == 1) {
            return registry.datastoresByQualifier.values().first()
        }

        Collection<Datastore> allDatastores = registry.datastoresByType.values()
        if (allDatastores.isEmpty()) {
            throw new IllegalStateException('No GORM implementations configured. Ensure GORM has been initialized correctly')
        }
        if (allDatastores.size() > 1) {
            throw new IllegalStateException("More than one GORM implementation is configured. Registered by type: ${allDatastores*.getClass()*.name}. Registered by qualifier: ${registry.datastoresByQualifier.keySet()}")
        }
        return allDatastores.first()
    }

    /**
     * Resolves the datastore for a tenant-management service lookup (e.g. the {@code @CurrentTenant}
     * {@link grails.gorm.multitenancy.TenantService}) and the datastore that
     * {@link grails.gorm.multitenancy.Tenants#withId(Class, Serializable, Closure)} binds the tenant for. Unlike
     * {@link #findDatastore}, this never
     * resolves the current tenant: it returns the entity's primary (DEFAULT) datastore — the tenant
     * MANAGER, where runtime schemas (e.g. {@code addTenantForSchema}) are registered — rather than a
     * per-tenant child datastore. Falls back to the single configured datastore when the entity is
     * not mapped to a specific datastore.
     */
    Datastore findServiceDatastore(Class entity) {
        String className = entity != null ? NameUtils.getClassName(entity) : null
        if (className != null) {
            Datastore ds = registry.getDatastoreByString(className, ConnectionSource.DEFAULT)
            if (ds != null) {
                return ds
            }
        }
        return findSingleDatastore()
    }

    PersistentEntity findEntity(Class entity, String qualifier = null) {
        String resolvedQualifier = qualifier != null && !qualifier.isEmpty() ? qualifier : findTenantId(entity)
        // The mapping context knows the entity by its class name, which is not the key of a registry that overrides it.
        String className = entity != null ? NameUtils.getClassName(entity) : null
        return findDatastore(entity, resolvedQualifier)?.mappingContext?.getPersistentEntity(className)
    }

    private String findTenantId(Class entity) {
        if (entity != null && MultiTenant.isAssignableFrom(entity)) {
            Datastore defaultDatastore = registry.getDatastore(entity, ConnectionSource.DEFAULT)
            if (defaultDatastore instanceof MultiTenantCapableDatastore) {
                MultiTenantCapableDatastore multiTenantCapableDatastore = (MultiTenantCapableDatastore) defaultDatastore
                try {
                    Serializable tid = Tenants.currentId(multiTenantCapableDatastore)
                    return tid?.toString() ?: ConnectionSource.DEFAULT
                } catch (Throwable e) {
                    return ConnectionSource.DEFAULT
                }
            }
        }
        return ConnectionSource.DEFAULT
    }

    private IllegalStateException stateException(Class entity) {
        return new IllegalStateException("No GORM implementation configured for class [${entity.name}]. Ensure GORM has been initialized correctly")
    }

}

@CompileStatic
@Slf4j
class PreferredDatastoreSelector {

    /**
     * @return whether a lookup for the entity follows the tenant bound on the thread: a multi-tenant entity does, and
     * so does a lookup that names no entity; any other entity keeps its own datastore inside a tenant block
     */
    @PackageScope
    static boolean followsTenant(Class entity) {
        return entity == null || MultiTenant.isAssignableFrom(entity)
    }

    Datastore select(GormRegistry registry, GormEnhancerRegistry stateRegistry, Class entity, String qualifier, String className, int depth, GormApiResolver resolver) {
        Datastore preferred = stateRegistry.getPreferredDatastore()
        if (preferred == null) {
            return null
        }
        if (className != null) {
            if (!DynamicDatastoreCalls.mapsEntity(preferred, className)) {
                return null
            }
            Datastore defaultDs = registry.getDatastore(className, ConnectionSource.DEFAULT)
            if (defaultDs != null && defaultDs != preferred && !registry.isDatastoreRegisteredForEntity(className, preferred)) {
                return null
            }
        }

        boolean isDefaultQualifier = qualifier == null || ConnectionSource.DEFAULT.equals(qualifier)
        if (isDefaultQualifier) {
            if (preferred instanceof MultiTenantCapableDatastore && followsTenant(entity)) {
                MultiTenantCapableDatastore mtds = (MultiTenantCapableDatastore) preferred
                try {
                    Serializable tid = CurrentTenantHolder.get((Datastore) mtds)
                    if (tid == null && entity != null) {
                        tid = DynamicDatastoreCalls.resolveTenantIdentifier(mtds)
                    }
                    if (tid != null && !ConnectionSource.DEFAULT.equals(tid.toString())) {
                        stateRegistry.setResolvingDatastoreDepth(depth + 1)
                        try {
                            return resolver.findDatastore(entity, tid.toString())
                        } finally {
                            stateRegistry.setResolvingDatastoreDepth(depth)
                        }
                    }
                } catch (Throwable e) {
                    if (entity != null && e instanceof TenantNotFoundException) {
                        throw e
                    }
                }
            }
            return preferred
        }

        if (preferred instanceof MultipleConnectionSourceCapableDatastore) {
            try {
                Datastore ds = DynamicDatastoreCalls.getDatastoreForConnection((MultipleConnectionSourceCapableDatastore) preferred, qualifier)
                if (ds != null) {
                    return ds
                }
            } catch (Throwable e) {
                log.debug('Ignoring failure resolving connection {} on the preferred datastore: {}', qualifier, e.message)
            }
        }
        return null
    }
}

@CompileStatic
@Slf4j
class QualifiedDatastoreSelector {

    Datastore select(GormRegistry registry, GormEnhancerRegistry stateRegistry, String className, String qualifier, int depth) {
        Object resource = TransactionSynchronizationManager.getResource(qualifier)
        if (resource instanceof Datastore) {
            return (Datastore) resource
        }

        // Check the entity-specific datastore map first. For SCHEMA mode, tenant IDs ARE connection
        // names (each tenant has its own child datastore registered here). For DISCRIMINATOR mode
        // with an explicit datasource mapping (e.g. datasource 'analytics'), the analytics child is
        // also registered here and must be returned directly.
        Datastore ds = registry.getDatastoreByString(className, qualifier)
        if (ds != null) {
            return ds
        }

        Datastore defaultDs = registry.getDatastoreByString(className, ConnectionSource.DEFAULT)
        // For DISCRIMINATOR mode: the qualifier is a logical tenant ID, not a datasource connection
        // name. Discriminator switching happens at the Hibernate session/filter level, so the parent
        // datastore must be returned. (SCHEMA tenants are already handled above via the entity map.)
        if (defaultDs instanceof MultiTenantCapableDatastore) {
            MultiTenancySettings.MultiTenancyMode mode = DynamicDatastoreCalls.getMultiTenancyMode((MultiTenantCapableDatastore) defaultDs)
            if (mode == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
                return defaultDs
            }
        }

        if (defaultDs instanceof MultipleConnectionSourceCapableDatastore) {
            try {
                stateRegistry.setResolvingDatastoreDepth(depth + 1)
                ds = DynamicDatastoreCalls.getDatastoreForConnection((MultipleConnectionSourceCapableDatastore) defaultDs, qualifier)
                if (ds != null && ds != defaultDs) {
                    return ds
                }
            } catch (Throwable e) {
                log.debug('Ignoring failure resolving connection {}: {}', qualifier, e.message)
            } finally {
                stateRegistry.setResolvingDatastoreDepth(depth)
            }
        }
        if (defaultDs instanceof MultiTenantCapableDatastore) {
            try {
                stateRegistry.setResolvingDatastoreDepth(depth + 1)
                ds = DynamicDatastoreCalls.getDatastoreForTenantId((MultiTenantCapableDatastore) defaultDs, qualifier)
                if (ds != null && ds != defaultDs) {
                    return ds
                }
            } catch (Throwable e) {
                log.debug('Ignoring failure resolving tenant {}: {}', qualifier, e.message)
            } finally {
                stateRegistry.setResolvingDatastoreDepth(depth)
            }
        }
        return defaultDs
    }
}

@CompileStatic
class ActiveSessionDatastoreSelector {

    /**
     * The number of registered datastores up to which each of them is asked for a current session.
     */
    private static final int MAX_SCANNED_DATASTORES = 10

    Datastore select(GormRegistry registry, String className) {
        Datastore defaultDs = null
        if (className != null) {
            Datastore onlyDs = registry.findOnlyDatastore(registry.normalizeEntityKey(className))
            if (onlyDs != null) {
                // No other datastore can be selected, so there is no need to go through the bound resources.
                return isActive(registry, onlyDs) && !shouldSkipActiveDatastore(onlyDs, className, onlyDs) ? onlyDs : null
            }
            defaultDs = registry.getDatastore(className, ConnectionSource.DEFAULT)
        }

        // Optimization: Use TransactionSynchronizationManager.getResourceMap() to only check datastores with active sessions in the current thread.
        // This avoids O(M) iteration over all registered datastores (which can be thousands in multi-tenancy).
        for (Object key : TransactionSynchronizationManager.getResourceMap().keySet()) {
            if (key instanceof Datastore) {
                Datastore ds = (Datastore) key
                if (DynamicDatastoreCalls.hasCurrentSession(ds) && isCandidate(registry, ds, className, defaultDs) &&
                        !shouldSkipActiveDatastore(ds, className, defaultDs)) {
                    return ds
                }
            }
        }

        // Fallback: If no datastore found in TransactionSynchronizationManager,
        // we might still have a non-transactional session bound for one of the registered datastores.
        // This scan is the only path that discovers sessions bound under non-Datastore TSM keys
        // (e.g. HibernateDatastore keys its holders by SessionFactory), and it is deliberately
        // bounded: beyond 10 registered datastores the cost of an O(datastores) scan on every
        // unresolved lookup outweighs the benefit, and routing falls back to the entity's DEFAULT
        // datastore instead. Deployments with more than 10 datastores should bind sessions
        // explicitly (transactions or Tenants.withId) rather than rely on this discovery.
        Set<Datastore> allDatastores = registry.allDatastores
        int registered = allDatastores.size()
        // a lookup that names no entity follows the session of a registered datastore only when there is no other
        if (className != null ? registered <= MAX_SCANNED_DATASTORES : registered == 1) {
            for (Datastore ds : allDatastores) {
                if (DynamicDatastoreCalls.hasCurrentSession(ds) && isCandidate(registry, ds, className, defaultDs) &&
                        !shouldSkipActiveDatastore(ds, className, defaultDs)) {
                    return ds
                }
            }
        }
        return null
    }

    /**
     * Whether the scans of {@link #select} would find the session of the datastore: it has one, and either the
     * datastore itself is bound to the thread or it is one of few enough registered datastores to be asked.
     */
    private static boolean isActive(GormRegistry registry, Datastore ds) {
        if (!DynamicDatastoreCalls.hasCurrentSession(ds)) {
            return false
        }
        Set<Datastore> allDatastores = registry.allDatastores
        return (allDatastores.size() <= MAX_SCANNED_DATASTORES && allDatastores.contains(ds)) ||
                TransactionSynchronizationManager.hasResource(ds)
    }

    /**
     * Whether the datastore is one the entity is mapped to. Any datastore is for a lookup that names no entity.
     */
    private static boolean isCandidate(GormRegistry registry, Datastore ds, String className, Datastore defaultDs) {
        return className == null || defaultDs == ds || registry.isDatastoreRegisteredForEntity(className, ds)
    }

    private boolean shouldSkipActiveDatastore(Datastore ds, String className, Datastore defaultDs) {
        if (ds instanceof MultiTenantCapableDatastore) {
            MultiTenancySettings.MultiTenancyMode mode = ((MultiTenantCapableDatastore) ds).getMultiTenancyMode()
            if (mode == MultiTenancySettings.MultiTenancyMode.DATABASE || mode == MultiTenancySettings.MultiTenancyMode.SCHEMA) {
                if (className != null) {
                    PersistentEntity entity = ds.getMappingContext().getPersistentEntity(className)
                    if (entity != null && entity.isMultiTenant()) {
                        Serializable resolvedTenantId = null
                        try {
                            resolvedTenantId = CurrentTenantHolder.get(ds)
                            if (resolvedTenantId == null) {
                                resolvedTenantId = ((MultiTenantCapableDatastore) ds).getTenantResolver().resolveTenantIdentifier()
                            }
                        } catch (TenantNotFoundException e) {
                            return true
                        }
                        if (resolvedTenantId == null) {
                            return true
                        }
                        String activeConnectionName = ds.getConnectionSources().getDefaultConnectionSource().getName()
                        if (ConnectionSource.DEFAULT.equals(activeConnectionName)) {
                            return true
                        }
                        if (!activeConnectionName.equals(resolvedTenantId.toString())) {
                            return true
                        }
                    }
                } else {
                    if (ConnectionSource.DEFAULT.equals(ds.getConnectionSources().getDefaultConnectionSource().getName())) {
                        return true
                    }
                }
            }
        }
        return false
    }
}

@CompileStatic
class DefaultDatastoreSelector {

    Datastore select(GormRegistry registry, GormEnhancerRegistry stateRegistry, Class entity, String className, int depth, GormApiResolver resolver) {
        Datastore defaultDs = registry.getDatastoreByString(className, ConnectionSource.DEFAULT)
        if (defaultDs instanceof MultiTenantCapableDatastore && PreferredDatastoreSelector.followsTenant(entity)) {
            MultiTenantCapableDatastore multiTenantCapableDatastore = (MultiTenantCapableDatastore) defaultDs
            boolean isDatabaseMode = DynamicDatastoreCalls.getMultiTenancyMode(multiTenantCapableDatastore) ==
                    MultiTenancySettings.MultiTenancyMode.DATABASE
            try {
                Serializable currentTenantId = CurrentTenantHolder.get(defaultDs)
                if (currentTenantId == null && entity != null) {
                    currentTenantId = DynamicDatastoreCalls.resolveTenantIdentifier(multiTenantCapableDatastore)
                }

                if (ConnectionSource.DEFAULT.equals(currentTenantId)) {
                    return defaultDs
                }

                if (currentTenantId != null && !ConnectionSource.DEFAULT.equals(currentTenantId.toString())) {
                    stateRegistry.setResolvingDatastoreDepth(depth + 1)
                    try {
                        return resolver.findDatastore(entity, currentTenantId.toString())
                    } finally {
                        stateRegistry.setResolvingDatastoreDepth(depth)
                    }
                }
            } catch (Throwable e) {
                if (entity != null && e instanceof TenantNotFoundException) {
                    if (isDatabaseMode || DynamicDatastoreCalls.getMultiTenancyMode(multiTenantCapableDatastore) == MultiTenancySettings.MultiTenancyMode.SCHEMA) {
                        throw e
                    }
                }
            }
        }
        return defaultDs
    }
}

/**
 * The calls that the selectors make on a datastore and on its tenant resolver through the meta class, so that a method
 * set on the meta class of an instance or a class, a category in use on the thread and a {@link GroovyInterceptable}
 * are honored. A plain meta class does not tell that none of them applies, so there is no static shortcut.
 */
@CompileDynamic
@PackageScope
final class DynamicDatastoreCalls {

    private DynamicDatastoreCalls() {
    }

    static boolean mapsEntity(Datastore datastore, String className) {
        return datastore.mappingContext?.getPersistentEntity(className) != null
    }

    static boolean hasCurrentSession(Datastore datastore) {
        return datastore.hasCurrentSession()
    }

    static MultiTenancySettings.MultiTenancyMode getMultiTenancyMode(MultiTenantCapableDatastore datastore) {
        return datastore.getMultiTenancyMode()
    }

    static Serializable resolveTenantIdentifier(MultiTenantCapableDatastore datastore) {
        return datastore.tenantResolver.resolveTenantIdentifier()
    }

    static Datastore getDatastoreForConnection(MultipleConnectionSourceCapableDatastore datastore, String connectionName) {
        return datastore.getDatastoreForConnection(connectionName)
    }

    /**
     * A datastore may also add an overload for a {@code String} to the method for a {@code Serializable} of the
     * interface, which is the only one a static call can select.
     */
    static Datastore getDatastoreForTenantId(MultiTenantCapableDatastore datastore, String tenantId) {
        return datastore.getDatastoreForTenantId(tenantId)
    }
}

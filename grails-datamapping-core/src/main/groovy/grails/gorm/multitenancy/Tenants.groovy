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

package grails.gorm.multitenancy

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.grails.datastore.gorm.GormEnhancer
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSources
import org.grails.datastore.mapping.multitenancy.AllTenantsResolver
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.MultiTenantCapableDatastore
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException

/**
 * Helper methods for working with multi tenancy
 *
 * @author Graeme Rocher
 * @since 6.0
 */
@CompileStatic
@Slf4j
class Tenants {

    /**
     * Execute the given closure for each tenant.
     *
     * @param callable The closure
     * @return The result of the closure
     */
    static void eachTenant(Closure callable) {
        Datastore datastore = GormEnhancer.findSingleDatastore()
        eachTenantInternal(datastore, callable)
    }

    /**
     * Execute the given closure for each tenant.
     *
     * @param callable The closure
     * @return The result of the closure
     */
    static void eachTenant(Class<? extends Datastore> datastoreClass, Closure callable) {
        eachTenantInternal(GormEnhancer.findDatastoreByType(datastoreClass), callable)
    }

    /**
     * @return The current tenant id
     *
     * @throws org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException if no current tenant is found
     */
    static Serializable currentId() {
        Datastore datastore = GormEnhancer.findSingleDatastore()
        if (datastore instanceof MultiTenantCapableDatastore) {
            MultiTenantCapableDatastore multiTenantCapableDatastore = (MultiTenantCapableDatastore) datastore
            return currentId(multiTenantCapableDatastore)
        }
        else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }

    /**
     * The current id for the given datastore. Inside {@link #withoutId(Closure)} it is
     * {@link ConnectionSource#DEFAULT}.
     *
     * @param multiTenantCapableDatastore The multi tenant capable datastore
     * @return The current id
     * @throws TenantNotFoundException if no current tenant is found, including when the tenant resolver returns
     * {@code null}
     */
    static Serializable currentId(MultiTenantCapableDatastore multiTenantCapableDatastore) {
        def tenantId = CurrentTenant.get()
        if (tenantId != null) {
            log.debug('Found tenant id [{}] bound to thread local', tenantId)
            return tenantId
        } else {
            TenantResolver tenantResolver = multiTenantCapableDatastore.getTenantResolver()
            Serializable tenantIdentifier = tenantResolver.resolveTenantIdentifier()
            log.debug('Resolved tenant id [{}] from resolver [{}]', tenantIdentifier, tenantResolver.getClass().simpleName)
            if (tenantIdentifier == null) {
                throw new TenantNotFoundException("Tenant resolver [${tenantResolver.getClass().name}] resolved no tenant id")
            }
            return tenantIdentifier
        }
    }

    /**
     * @return The current tenant id for the given datastore type
     *
     * @throws org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException if no current tenant is found
     */
    static Serializable currentId(Class<? extends Datastore> datastoreClass) {
        Datastore datastore = GormEnhancer.findDatastoreByType(datastoreClass)
        if (datastore instanceof MultiTenantCapableDatastore) {
            return currentId((MultiTenantCapableDatastore) datastore)
        }
        else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }

    /**
     * Whether the current thread runs without a tenant id, as it does inside {@link #withoutId(Closure)} and in a
     * method annotated with {@link WithoutTenant}. A tenant id that a {@link TenantResolver} returns or that is
     * passed to {@link #withId(Serializable, Closure)} never counts, even if it is the name of the default connection
     * source, {@link ConnectionSource#DEFAULT}.
     *
     * @return Whether the current thread runs without a tenant id
     * @since 7.0.18
     */
    static boolean isWithoutId() {
        CurrentTenant.isWithoutTenant()
    }

    /**
     * Whether the current thread runs without a tenant id for the given datastore, as it does inside
     * {@link #withoutId(MultiTenantCapableDatastore, Closure)}. A tenant id that a {@link TenantResolver} returns or
     * that is passed to {@code withId} never counts, even if it is the name of the default connection source,
     * {@link ConnectionSource#DEFAULT}.
     *
     * @param datastore The datastore
     * @return Whether the current thread runs without a tenant id for the datastore
     * @since 7.0.18
     */
    static boolean isWithoutId(Datastore datastore) {
        CurrentTenant.isWithoutTenant()
    }

    /**
     * Execute the given closure without any tenant id. In Multi tenancy mode SINGLE this will execute against the default data source. If multi tenancy mode
     * MULTI this will execute without including the "tenantId" on any query. Use with caution.
     *
     * @param callable The closure
     * @return The result of the closure
     */
    static <T> T withoutId(Closure<T> callable) {
        Datastore datastore = GormEnhancer.findSingleDatastore()
        if (datastore instanceof MultiTenantCapableDatastore) {
            MultiTenantCapableDatastore multiTenantCapableDatastore = (MultiTenantCapableDatastore) datastore
            return withoutId(multiTenantCapableDatastore, callable)
        } else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }

    /**
     * Execute the given closure with the current tenant
     *
     * @param callable The closure
     * @return The result of the closure
     */
    static <T> T withCurrent(Closure<T> callable) {
        Datastore datastore = GormEnhancer.findSingleDatastore()
        if (datastore instanceof MultiTenantCapableDatastore) {
            return withCurrent((MultiTenantCapableDatastore) datastore, callable)
        }
        else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }

    /**
     * Execute the given closure with the current tenant
     *
     * @param datastoreClass The datastore class
     * @param callable The closure
     * @return The result of the closure
     */
    static <T> T withCurrent(Class<? extends Datastore> datastoreClass, Closure<T> callable) {
        Datastore datastore = GormEnhancer.findDatastoreByType(datastoreClass)
        if (datastore instanceof MultiTenantCapableDatastore) {
            return withCurrent((MultiTenantCapableDatastore) datastore, callable)
        }
        else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }

    /**
     * Execute the given closure with the current tenant for the given datastore. Inside
     * {@link #withoutId(MultiTenantCapableDatastore, Closure)} it runs without a tenant id, and a closure that takes
     * the tenant id gets {@link ConnectionSource#DEFAULT}.
     *
     * @param multiTenantCapableDatastore The multi tenant capable datastore
     * @param callable The closure
     * @return The result of the closure
     * @since 7.0.18
     */
    static <T> T withCurrent(MultiTenantCapableDatastore multiTenantCapableDatastore, Closure<T> callable) {
        if (isWithoutId(multiTenantCapableDatastore)) {
            return CurrentTenant.withoutTenant {
                callWithTenantId(multiTenantCapableDatastore, ConnectionSource.DEFAULT, callable)
            } as T
        }
        return withId(multiTenantCapableDatastore, currentId(multiTenantCapableDatastore), callable)
    }

    /**
     * Execute the given closure with given tenant id
     * @param tenantId The tenant id
     * @param callable The closure
     * @return The result of the closure
     */
    static <T> T withId(Serializable tenantId, Closure<T> callable) {
        Datastore datastore = GormEnhancer.findSingleDatastore()
        if (datastore instanceof MultiTenantCapableDatastore) {
            MultiTenantCapableDatastore multiTenantCapableDatastore = (MultiTenantCapableDatastore) datastore
            return withId(multiTenantCapableDatastore, tenantId, callable)
        }
        else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }
    /**
     * Execute the given closure with given tenant id
     * @param tenantId The tenant id
     * @param callable The closure
     * @return The result of the closure
     */
    static <T> T withId(Class<? extends Datastore> datastoreClass, Serializable tenantId, Closure<T> callable) {
        Datastore datastore = GormEnhancer.findDatastoreByType(datastoreClass)
        if (datastore instanceof MultiTenantCapableDatastore) {
            MultiTenantCapableDatastore multiTenantCapableDatastore = (MultiTenantCapableDatastore) datastore
            return withId(multiTenantCapableDatastore, tenantId, callable)
        }
        else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }

    /**
     * Execute the given closure without tenant id for the given datastore. This method will create a new datastore session for the scope of the call and hence is designed to be used to manage the connection life cycle
     * @param callable The closure
     * @return The result of the closure
     */
    static <T> T withoutId(MultiTenantCapableDatastore multiTenantCapableDatastore, Closure<T> callable) {
        return CurrentTenant.withoutTenant {
            if (multiTenantCapableDatastore.getMultiTenancyMode().isSharedConnection()) {
                def i = callable.parameterTypes.length
                if (i == 0) {
                    return callable.call()
                } else {
                    return multiTenantCapableDatastore.withSession { session ->
                        return callable.call(session)
                    }
                }
            } else {
                return multiTenantCapableDatastore.withNewSession(ConnectionSource.DEFAULT) { session ->
                    def i = callable.parameterTypes.length
                    switch (i) {
                        case 0:
                            return callable.call()
                            break
                        case 1:
                            return callable.call(ConnectionSource.DEFAULT)
                            break
                        case 2:
                            return callable.call(ConnectionSource.DEFAULT, session)
                        default:
                            throw new IllegalArgumentException('Provided closure accepts too many arguments')
                    }

                }
            }
        } as T
    }

    /**
     * Execute the given closure with given tenant id for the given datastore. This method will create a new datastore session for the scope of the call and hence is designed to be used to manage the connection life cycle
     * @param tenantId The tenant id
     * @param callable The closure
     * @return The result of the closure
     */
    static <T> T withId(MultiTenantCapableDatastore multiTenantCapableDatastore, Serializable tenantId, Closure<T> callable) {
        return CurrentTenant.withTenant(tenantId) {
            callWithTenantId(multiTenantCapableDatastore, tenantId, callable)
        } as T
    }

    private static Object callWithTenantId(MultiTenantCapableDatastore multiTenantCapableDatastore, Serializable tenantId, Closure callable) {
        if (multiTenantCapableDatastore.getMultiTenancyMode().isSharedConnection()) {
            def i = callable.parameterTypes.length
            if (i == 2) {
                return multiTenantCapableDatastore.withSession { session ->
                    return callable.call(tenantId, session)
                }
            }
            else {
                switch (i) {
                    case 0:
                        return callable.call()
                        break
                    case 1:
                        return callable.call(tenantId)
                        break
                    default:
                        throw new IllegalArgumentException('Provided closure accepts too many arguments')
                }
            }
        }
        else {
            return multiTenantCapableDatastore.withNewSession(tenantId) { session ->
                def i = callable.parameterTypes.length
                switch (i) {
                    case 0:
                        return callable.call()
                        break
                    case 1:
                        return callable.call(tenantId)
                        break
                    case 2:
                        return callable.call(tenantId, session)
                    default:
                        throw new IllegalArgumentException('Provided closure accepts too many arguments')
                }

            }
        }
    }

    /**
     * Execute the given closure for each tenant for the given datastore. This method will create a new datastore session for the scope of the call and hence is designed to be used to manage the connection life cycle
     * @param callable The closure
     * @return The result of the closure
     */
    static void eachTenant(MultiTenantCapableDatastore multiTenantCapableDatastore, Closure callable) {
        MultiTenancySettings.MultiTenancyMode multiTenancyMode = multiTenantCapableDatastore.multiTenancyMode
        if (multiTenancyMode == MultiTenancySettings.MultiTenancyMode.DATABASE) {
            if (multiTenantCapableDatastore.tenantResolver instanceof AllTenantsResolver) {
                def tenantIds = ((AllTenantsResolver) multiTenantCapableDatastore.tenantResolver).resolveTenantIds()
                for (tenantId in tenantIds) {
                    withId(multiTenantCapableDatastore, tenantId, callable)
                }
            } else {
                ConnectionSources connectionSources = multiTenantCapableDatastore.connectionSources
                for (ConnectionSource connectionSource in connectionSources.allConnectionSources) {
                    def tenantId = connectionSource.name
                    if (tenantId != ConnectionSource.DEFAULT) {
                        withId(multiTenantCapableDatastore, tenantId, callable)
                    }
                }
            }
        } else if (multiTenancyMode.isSharedConnection()) {
            TenantResolver tenantResolver = multiTenantCapableDatastore.tenantResolver
            if (tenantResolver instanceof AllTenantsResolver) {
                for (tenantId in ((AllTenantsResolver) tenantResolver).resolveTenantIds()) {
                    withId(multiTenantCapableDatastore, tenantId, callable)
                }
            } else {
                throw new UnsupportedOperationException("Multi tenancy mode $multiTenancyMode is configured, but the configured TenantResolver does not implement the [org.grails.datastore.mapping.multitenancy.AllTenantsResolver] interface")
            }
        } else {
            throw new UnsupportedOperationException("Method not supported in multi tenancy mode $multiTenancyMode")
        }
    }

    private static void eachTenantInternal(Datastore datastore, Closure callable) {
        if (datastore instanceof MultiTenantCapableDatastore) {
            MultiTenantCapableDatastore multiTenantCapableDatastore = (MultiTenantCapableDatastore) datastore
            eachTenant(multiTenantCapableDatastore, callable)
        } else {
            throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
        }
    }

    @CompileStatic
    protected static class CurrentTenant  {

        private static final ThreadLocal<Serializable> currentTenantThreadLocal = new ThreadLocal<>()

        /**
         * The tenant id bound by {@link #withoutTenant(Closure)}. It is an instance of its own, so that running
         * without a tenant id can be told apart from a tenant id that only equals {@link ConnectionSource#DEFAULT}.
         * A tenant resolver can return such a tenant id from request input, for example
         * {@code SubDomainTenantResolver} for the host {@code DEFAULT.example.com}, and it has to restrict GORM to that
         * tenant rather than turn tenant isolation off. It never leaves this class: {@link #get()} returns
         * {@link ConnectionSource#DEFAULT} in its place.
         */
        private static final String WITHOUT_TENANT = new String(ConnectionSource.DEFAULT)

        /**
         * @return Obtain the current tenant, {@link ConnectionSource#DEFAULT} inside {@link #withoutTenant(Closure)}
         */
        static Serializable get() {
            Serializable tenantId = currentTenantThreadLocal.get()
            tenantId.is(WITHOUT_TENANT) ? ConnectionSource.DEFAULT : tenantId
        }

        /**
         * @return Whether the current thread runs inside {@link #withoutTenant(Closure)}
         */
        static boolean isWithoutTenant() {
            currentTenantThreadLocal.get().is(WITHOUT_TENANT)
        }

        /**
         * Set the current tenant
         *
         * @param tenantId The tenant id
         */
        private static void set(Serializable tenantId) {
            currentTenantThreadLocal.set(tenantId)
        }

        private static void remove() {
            currentTenantThreadLocal.remove()
        }

        /**
         * Execute with the current tenant
         *
         * @param callable The closure
         * @return The result of the closure
         */
        static <T> T withTenant(Serializable tenantId, Closure<T> callable) {
            def previous = currentTenantThreadLocal.get()
            try {
                set(tenantId)
                callable.call(tenantId)
            } finally {
                if (previous == null) {
                    remove()
                }
                else {
                    set(previous)
                }
            }
        }

        /**
         * Execute without current tenant
         *
         * @param callable The closure
         * @return The result of the closure
         */
        static <T> T withoutTenant(Closure<T> callable) {
            def previous = currentTenantThreadLocal.get()
            try {
                set(WITHOUT_TENANT)
                callable.call()
            } finally {
                if (previous == null) {
                    remove()
                } else {
                    set(previous)
                }
            }
        }
    }

}

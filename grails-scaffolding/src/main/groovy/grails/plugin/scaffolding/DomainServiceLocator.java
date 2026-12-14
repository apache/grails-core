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

package grails.plugin.scaffolding;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.context.ApplicationContext;

import grails.util.Environment;
import grails.util.Holders;
import org.grails.datastore.gorm.GormEntity;

/**
 * Resolves the appropriate service bean for a given domain class by:
 *   - Scanning only beans of type GormService
 *   - Matching via: domainClass.isAssignableFrom(service.getResource())
 *
 * A domain class that no service bean matches gets a plain {@link GormService} for it, read-write and autowired by
 * name as Grails wires its own services, so a {@code RestfulServiceController} or a {@code Domain.get(id)} that goes
 * through the locator works for a domain class with no service of its own, in an application and in a unit test
 * alike. That service is not registered as a bean. Two matching beans are refused.
 *
 * Outside development mode the result is cached for the application's main context. The cache belongs to the
 * context it was filled from: once the main context is a different one (each unit test spec builds its own, and
 * an application context can be refreshed), the next lookup starts a new cache for that context, so a service of a
 * closed context is never returned. The cache holds the context it belongs to only weakly.
 */
public final class DomainServiceLocator {

    private static volatile ContextCache cache = new ContextCache(null);

    private DomainServiceLocator() {}

    /** Resolve (and cache) a service bean for the given domain class in the application's main context. */
    public static <T extends GormEntity<T>> GormService<T> resolve(Class<T> domainClass) {
        ApplicationContext ctx = Holders.getGrailsApplication().getMainContext();
        if (Environment.isDevelopmentMode()) {
            return findService(ctx, domainClass);
        }

        ContextCache current = cache;
        if (!current.belongsTo(ctx)) {
            current = new ContextCache(ctx);
            cache = current;
        }
        @SuppressWarnings("unchecked")
        GormService<T> cached = (GormService<T>) current.services.get(domainClass);
        if (cached != null) {
            return cached;
        }

        GormService<T> found = findService(ctx, domainClass);
        current.services.put(domainClass, found);
        return found;
    }

    /** Clear the cache, so the next lookup scans the main context again. */
    public static void clear() {
        cache = new ContextCache(null);
    }

    private static <T extends GormEntity<T>> GormService<T> findService(ApplicationContext ctx, Class<T> domainClass) {
        String[] names = ctx.getBeanNamesForType(GormService.class);
        GormService<T> match = null;
        List<String> matchingBeanNames = new ArrayList<>();

        for (String name : names) {
            GormService<?> gs = (GormService<?>) ctx.getBean(name);
            Class<?> resourceClass = gs.getResource();
            if (resourceClass != null && domainClass.isAssignableFrom(resourceClass)) {
                matchingBeanNames.add(name);
                if (match != null) {
                    throw new IllegalStateException(
                        "Multiple GormService beans match domain " + domainClass.getName() +
                        ": " + matchingBeanNames
                    );
                }
                @SuppressWarnings("unchecked")
                GormService<T> svc = (GormService<T>) gs;
                match = svc;
            }
        }

        return match != null ? match : unregisteredService(ctx, domainClass);
    }

    /** A plain service for a domain class that no bean matches, wired by name as Grails wires its services. */
    private static <T extends GormEntity<T>> GormService<T> unregisteredService(ApplicationContext ctx, Class<T> domainClass) {
        GormService<T> service = new GormService<>(domainClass, false);
        ctx.getAutowireCapableBeanFactory()
                .autowireBeanProperties(service, AutowireCapableBeanFactory.AUTOWIRE_BY_NAME, false);
        return service;
    }

    /** The services found in one application context, keyed by domain class. */
    private static final class ContextCache {

        private final WeakReference<ApplicationContext> context;
        private final ConcurrentMap<Class<?>, GormService<?>> services = new ConcurrentHashMap<>();

        private ContextCache(ApplicationContext context) {
            this.context = new WeakReference<>(context);
        }

        private boolean belongsTo(ApplicationContext ctx) {
            return ctx != null && context.get() == ctx;
        }
    }
}

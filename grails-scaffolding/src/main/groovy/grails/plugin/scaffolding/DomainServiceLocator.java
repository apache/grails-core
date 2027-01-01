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
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.springframework.context.ApplicationContext;

import grails.util.Environment;
import grails.util.Holders;
import org.grails.datastore.gorm.GormEntity;

/**
 * Resolves the appropriate service bean for a given domain class by:
 *   - Scanning only beans of type GormService
 *   - Matching via: domainClass.isAssignableFrom(service.getResource())
 *
 * Outside development mode the result is cached for the application's main context by context object identity.
 * Replacing the main context with a different instance (as each unit test spec does) starts a new cache for
 * that context, so a service from a previous context instance is never returned. If a refresh recreates
 * services within the same context instance, call {@link #clear()} before the next lookup. The cache holds
 * the context, domain class keys, and cached service instances only weakly, so neither a service referencing
 * its application context nor a domain class pins an old context or class loader in memory.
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
        WeakReference<GormService<?>> cachedRef = current.services.get(domainClass);
        @SuppressWarnings("unchecked")
        GormService<T> cached = cachedRef != null ? (GormService<T>) cachedRef.get() : null;
        if (cached != null) {
            return cached;
        }

        GormService<T> found = findService(ctx, domainClass);
        current.services.put(domainClass, new WeakReference<>(found));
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

        if (match == null) {
            throw new IllegalStateException(
                "No GormService bean found for domain " + domainClass.getName() +
                ". Scanned " + names.length + " GormService beans."
            );
        }

        return match;
    }

    /** The services found in one application context, weakly keyed by domain class. */
    private static final class ContextCache {

        private final WeakReference<ApplicationContext> context;
        private final Map<Class<?>, WeakReference<GormService<?>>> services =
                Collections.synchronizedMap(new WeakHashMap<>());

        private ContextCache(ApplicationContext context) {
            this.context = new WeakReference<>(context);
        }

        private boolean belongsTo(ApplicationContext ctx) {
            return ctx != null && context.get() == ctx;
        }
    }
}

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
package org.grails.orm.hibernate.proxy;

import java.lang.reflect.Method;

import groovy.lang.GroovyObject;
import groovy.lang.MetaClass;

import net.bytebuddy.ByteBuddy;
import net.bytebuddy.TypeCache;
import net.bytebuddy.dynamic.scaffold.subclass.ConstructorStrategy;
import net.bytebuddy.implementation.MethodCall;
import org.hibernate.HibernateException;
import org.hibernate.proxy.ProxyConfiguration;
import org.hibernate.proxy.pojo.bytebuddy.ByteBuddyProxyHelper;

import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.returns;
import static org.hibernate.bytecode.spi.ClassLoadingStrategyHelper.resolveClassLoadingStrategy;

/**
 * Builds the proxy class Hibernate instantiates for an entity.
 *
 * <p>The class is the stock Hibernate proxy class. For a Groovy entity it is wrapped in a subclass that
 * answers {@code getMetaClass()} through {@link GroovyProxyMetaClassDispatcher} while the interceptor has
 * not been assigned yet, which Groovy trait initializers running in the proxy constructor depend on.
 *
 * <p>Hibernate 5.6 gives no access to the {@code ByteBuddyState} that loads its proxy classes, and it names
 * every generated proxy class randomly while Grails creates a new provider for each SessionFactory, so the
 * stock class never repeats. The wrapper is therefore cached by entity and interfaces in a static
 * {@link TypeCache}, which keeps it at one class per entity and class loader - the same outcome the
 * Hibernate 7 implementation gets from its {@code ByteBuddyState}.
 *
 * <p>Everything that can fail about generating the class fails here, when the proxy factory is
 * instantiated, rather than on the first lazy load. The wrapper keeps nothing in a static field, so
 * loading it initializes neither it nor the classes it extends: like Hibernate's own proxy classes,
 * they are initialized when the first proxy of the entity is created. Mirrors the Hibernate 7
 * implementation in grails-data-hibernate7.
 *
 * @since 8.0.1
 */
public final class GroovyProxyClassBuilder {

    /**
     * The wrappers, by entity and interfaces. Weak values and weak class loader keys keep a discarded
     * loader collectable, and inline expunction drops its entries: Hibernate 5.6 offers no session factory
     * lifecycle to clear a static cache from.
     */
    private static final TypeCache<TypeCache.SimpleKey> PROXY_WRAPPER_CACHE =
            new TypeCache.WithInlineExpunction<>(TypeCache.Sort.WEAK);

    private static final Method META_CLASS_OR_PERSISTENT_CLASS = metaClassOrPersistentClass();

    private final ByteBuddyProxyHelper proxyHelper;

    public GroovyProxyClassBuilder(ByteBuddyProxyHelper proxyHelper) {
        this.proxyHelper = proxyHelper;
    }

    /**
     * @param entityName the name of the entity, used to say which entity a failure is about
     * @param persistentClass the entity class
     * @param interfaces the interfaces the proxy has to implement
     * @return the proxy class, which implements {@link ProxyConfiguration} so an interceptor can be assigned
     * @throws HibernateException when the proxy class cannot be generated or cannot take an interceptor
     */
    public Class<?> build(String entityName, Class<?> persistentClass, Class<?>[] interfaces) throws HibernateException {
        final Class<?> proxyClass = proxyClassFor(entityName, persistentClass, interfaces);
        if (!ProxyConfiguration.class.isAssignableFrom(proxyClass)) {
            throw new HibernateException("Generated proxy class for " + entityName +
                    " does not implement ProxyConfiguration, so no interceptor can be installed: " + proxyClass.getName());
        }
        return proxyClass;
    }

    private Class<?> proxyClassFor(String entityName, Class<?> persistentClass, Class<?>[] interfaces) {
        if (!GroovyObject.class.isAssignableFrom(persistentClass)) {
            return proxyHelper.buildProxy(persistentClass, interfaces);
        }

        try {
            return PROXY_WRAPPER_CACHE.findOrInsert(
                    persistentClass.getClassLoader(),
                    new TypeCache.SimpleKey(persistentClass, interfaces),
                    () -> wrap(persistentClass, proxyHelper.buildProxy(persistentClass, interfaces)),
                    PROXY_WRAPPER_CACHE);
        }
        catch (RuntimeException e) {
            throw new HibernateException("Unable to generate Groovy proxy for " + entityName, e);
        }
    }

    private static Method metaClassOrPersistentClass() {
        try {
            return GroovyProxyMetaClassDispatcher.class.getMethod("metaClassOr", MetaClass.class, Class.class);
        }
        catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Class<?> wrap(Class<?> persistentClass, Class<?> hibernateProxyClass) {
        return new ByteBuddy()
                .subclass(hibernateProxyClass, ConstructorStrategy.Default.IMITATE_SUPER_CLASS_OPENING)
                // declared again so Class#getInterfaces() still shows HibernateProxy on the wrapper
                .implement(hibernateProxyClass.getInterfaces())
                .method(named("getMetaClass").and(returns(MetaClass.class)))
                // a call with the entity class as a constant: a dispatcher instance would be kept in a
                // static field of the wrapper, and assigning it initializes the wrapper and the stock
                // proxy class it extends as soon as they are loaded, for every entity, used or not
                .intercept(MethodCall.invoke(META_CLASS_OR_PERSISTENT_CLASS)
                        .withMethodCall(MethodCall.invokeSuper())
                        .with(persistentClass))
                .make()
                .load(hibernateProxyClass.getClassLoader(), resolveClassLoadingStrategy(persistentClass))
                .getLoaded();
    }
}

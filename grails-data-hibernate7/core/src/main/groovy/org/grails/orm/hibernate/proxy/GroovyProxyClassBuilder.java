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
import java.lang.reflect.Modifier;

import groovy.lang.GroovyObject;
import groovy.lang.MetaClass;

import net.bytebuddy.TypeCache;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.description.modifier.Visibility;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.scaffold.MethodGraph;
import net.bytebuddy.dynamic.scaffold.subclass.ConstructorStrategy;
import net.bytebuddy.implementation.Implementation;
import net.bytebuddy.implementation.MethodDelegation;
import net.bytebuddy.implementation.bytecode.constant.ClassConstant;
import net.bytebuddy.implementation.bytecode.member.MethodInvocation;
import net.bytebuddy.implementation.bytecode.member.MethodReturn;
import net.bytebuddy.implementation.bytecode.member.MethodVariableAccess;
import org.hibernate.HibernateException;
import org.hibernate.bytecode.internal.bytebuddy.ByteBuddyState;
import org.hibernate.proxy.ProxyConfiguration;
import org.hibernate.proxy.pojo.bytebuddy.ByteBuddyProxyHelper;

import org.springframework.util.ClassUtils;

import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.returns;

/**
 * Builds the proxy class Hibernate instantiates for an entity.
 *
 * <p>The class is the stock Hibernate proxy class. For a Groovy entity it is wrapped in a subclass that
 * answers {@code getMetaClass()} through {@link GroovyProxyMetaClassDispatcher} while the interceptor has
 * not been assigned yet, which Groovy trait initializers running in the proxy constructor depend on.
 * The wrapper is loaded through the {@link ByteBuddyState} that loaded the stock proxy class, so both are
 * cached and tracked together.
 *
 * <p>Everything that can fail about the generated class fails here, when the proxy factory is
 * instantiated, rather than on the first lazy load.
 *
 * @since 8.0.1
 */
public final class GroovyProxyClassBuilder {

    private final ByteBuddyProxyHelper proxyHelper;
    private final ByteBuddyState byteBuddyState;

    public GroovyProxyClassBuilder(ByteBuddyProxyHelper proxyHelper, ByteBuddyState byteBuddyState) {
        this.proxyHelper = proxyHelper;
        this.byteBuddyState = byteBuddyState;
    }

    /**
     * @param entityName the name of the entity, used to say which entity a failure is about
     * @param persistentClass the entity class
     * @param interfaces the interfaces the proxy has to implement
     * @return the proxy class, which implements {@link ProxyConfiguration} so an interceptor can be assigned
     * @throws HibernateException when the proxy class cannot be generated or cannot take an interceptor
     */
    public Class<?> build(String entityName, Class<?> persistentClass, Class<?>[] interfaces) throws HibernateException {
        final Class<?> hibernateProxyClass = proxyHelper.buildProxy(persistentClass, interfaces);
        final boolean groovyEntity = GroovyObject.class.isAssignableFrom(persistentClass);
        final Class<?> proxyClass = groovyEntity ? wrap(entityName, persistentClass, hibernateProxyClass) : hibernateProxyClass;
        if (!ProxyConfiguration.class.isAssignableFrom(proxyClass)) {
            throw new HibernateException("Generated proxy class for " + entityName +
                    " does not implement ProxyConfiguration, so no interceptor can be installed: " + proxyClass.getName());
        }
        return proxyClass;
    }

    private Class<?> wrap(String entityName, Class<?> persistentClass, Class<?> hibernateProxyClass) {
        try {
            return byteBuddyState.loadProxy(
                    persistentClass,
                    new TypeCache.SimpleKey(hibernateProxyClass, GroovyProxyMetaClassDispatcher.class),
                    byteBuddy -> {
                        if (hasMetaClassOverload(hibernateProxyClass)) {
                            // Every overload needs the fallback, whatever its signature
                            return byteBuddy.subclass(hibernateProxyClass, ConstructorStrategy.Default.IMITATE_SUPER_CLASS_OPENING)
                                    .implement(hibernateProxyClass.getInterfaces())
                                    .method(named("getMetaClass").and(returns(MetaClass.class)))
                                    .intercept(MethodDelegation.to(new GroovyProxyMetaClassDispatcher(persistentClass)));
                        }
                        var wrapper = byteBuddy.with(MethodGraph.Compiler.ForDeclaredMethods.INSTANCE)
                                .subclass(hibernateProxyClass, ConstructorStrategy.Default.IMITATE_SUPER_CLASS_OPENING)
                                // declared again so Class#getInterfaces() still shows HibernateProxy on the wrapper
                                .implement(hibernateProxyClass.getInterfaces());
                        // An interface-only Hibernate proxy need not extend the Groovy entity.
                        Method getter = ClassUtils.getMethodIfAvailable(hibernateProxyClass, "getMetaClass");
                        if (getter == null || getter.getReturnType() != MetaClass.class || Modifier.isFinal(getter.getModifiers())) {
                            return wrapper;
                        }
                        return wrapper.defineMethod("getMetaClass", MetaClass.class, Visibility.PUBLIC)
                                .intercept(metaClassOverride(persistentClass, hibernateProxyClass, getter));
                    });
        }
        catch (RuntimeException e) {
            throw new HibernateException("Unable to generate Groovy proxy for " + entityName, e);
        }
    }

    private static boolean hasMetaClassOverload(Class<?> proxyClass) {
        for (Class<?> type = proxyClass; type != null && type != Object.class; type = type.getSuperclass()) {
            if (declaresMetaClassOverload(type.getDeclaredMethods())) {
                return true;
            }
        }
        // the default methods of interfaces
        return declaresMetaClassOverload(proxyClass.getMethods());
    }

    private static boolean declaresMetaClassOverload(Method[] methods) {
        for (Method method : methods) {
            if ("getMetaClass".equals(method.getName()) && method.getParameterCount() > 0 && method.getReturnType() == MetaClass.class &&
                    (method.getModifiers() & (Modifier.STATIC | Modifier.FINAL | Modifier.PRIVATE)) == 0) {
                return true;
            }
        }
        return false;
    }

    // Emit resolve(super.getMetaClass(), Entity.class) directly. Neither the inherited method
    // graph nor a generated @SuperCall helper class is needed for this one known signature.
    private static Implementation metaClassOverride(Class<?> persistentClass, Class<?> proxyClass, Method getter) {
        try {
            var resolve = new MethodDescription.ForLoadedMethod(
                    GroovyProxyMetaClassDispatcher.class.getMethod("resolve", MetaClass.class, Class.class));
            return new Implementation.Simple(
                    MethodVariableAccess.loadThis(),
                    MethodInvocation.invoke(new MethodDescription.ForLoadedMethod(getter)).special(TypeDescription.ForLoadedType.of(proxyClass)),
                    ClassConstant.of(TypeDescription.ForLoadedType.of(persistentClass)),
                    MethodInvocation.invoke(resolve),
                    MethodReturn.REFERENCE);
        }
        catch (NoSuchMethodException e) {
            throw new HibernateException("Missing Groovy proxy method for " + persistentClass.getName(), e);
        }
    }
}

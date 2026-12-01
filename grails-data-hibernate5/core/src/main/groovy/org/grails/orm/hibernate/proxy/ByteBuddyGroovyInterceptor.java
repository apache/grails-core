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

import java.io.Serializable;
import java.lang.reflect.Method;

import groovy.lang.GroovyObject;
import groovy.lang.MetaClass;

import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.proxy.pojo.bytebuddy.ByteBuddyInterceptor;
import org.hibernate.type.CompositeType;

/**
 * A ByteBuddy interceptor that avoids initializing the proxy for Groovy-specific methods.
 * Mirrors the Hibernate 7 implementation in grails-data-hibernate7.
 *
 * @since 8.0
 */
public class ByteBuddyGroovyInterceptor extends ByteBuddyInterceptor {

    private final Class<?>[] interfaces;
    private final boolean lazyToString;

    /**
     * The metaclass the proxy was given, or {@code null} while it has the metaclass of its persistent class or, once
     * it is initialized, that of the entity.
     */
    private transient MetaClass metaClass;

    /**
     * The metaclass last answered for the entity behind the initialized proxy, while the proxy has no metaclass of
     * its own.
     */
    private transient MetaClass entityMetaClass;

    @SuppressWarnings({ "unchecked", "rawtypes" })
    public ByteBuddyGroovyInterceptor(
            String entityName,
            Class<?> persistentClass,
            Class<?>[] interfaces,
            Serializable id,
            Method getIdentifierMethod,
            Method setIdentifierMethod,
            CompositeType componentIdType,
            SharedSessionContractImplementor session,
            boolean overridesEquals,
            boolean lazyToString) {
        super(
                entityName,
                (Class) persistentClass,
                (Class[]) interfaces,
                id,
                getIdentifierMethod,
                setIdentifierMethod,
                componentIdType,
                session,
                overridesEquals);
        this.interfaces = interfaces;
        this.lazyToString = lazyToString;
    }

    @Override
    public Object intercept(Object proxy, Method method, Object[] args) throws Throwable {
        String methodName = method.getName();

        // Only the mapped getter can return the identifier without invoking the entity.
        if (getIdentifierMethod != null && getIdentifierMethod.equals(method)) {
            return getIdentifier();
        }

        if (proxy instanceof GroovyObject groovyProxy) {
            Object answer = metaClassAnswer(groovyProxy, methodName, args);
            if (answer != GroovyProxyInterceptorLogic.INVOKE_IMPLEMENTATION) { // NOPMD: sentinel comparison
                return answer;
            }
        }

        if (isUninitialized()) {
            // Hibernate's getIdentifier() loads the entity when hibernate.jpa.compliance.proxy is enabled, so it only
            // answers the calls that read the identifier. Any other call, such as the one Hibernate makes to reach
            // the lazy initializer, reads it without loading the entity.
            Object identifier = GroovyProxyInterceptorLogic.isIdentifierRequest(methodName, args) ?
                    getIdentifier() : getInternalIdentifier();
            GroovyProxyInterceptorLogic.InterceptorState state = new GroovyProxyInterceptorLogic.InterceptorState(
                    getEntityName(), persistentClass, identifier, lazyToString);
            Object result = GroovyProxyInterceptorLogic.handleUninitialized(state, methodName, args);
            if (result != GroovyProxyInterceptorLogic.INVOKE_IMPLEMENTATION) { // NOPMD: sentinel comparison
                return result;
            }
        }

        return super.intercept(proxy, method, args);
    }

    /**
     * Answers a call that reads or sets the metaclass of the proxy. The proxy keeps a metaclass it is given,
     * initialized or not, and reads and writes its properties and takes {@code invokeMethod()} through it. Without
     * one, it answers the metaclass of its persistent class until it is initialized, and then that of the entity,
     * through a metaclass that makes on the entity the calls the proxy cannot take.
     *
     * @return the answer, or {@link GroovyProxyInterceptorLogic#INVOKE_IMPLEMENTATION} for any other call
     */
    private Object metaClassAnswer(GroovyObject proxy, String methodName, Object[] args) {
        if (GroovyProxyInterceptorLogic.isMetaClassAssignment(methodName, args)) {
            metaClass = GroovyProxyInterceptorLogic.assignedMetaClass(args);
            return null;
        }
        if (metaClass != null) {
            Object answer = GroovyProxyInterceptorLogic.handleMetaClass(proxy, persistentClass, metaClass, methodName, args);
            if (answer != GroovyProxyInterceptorLogic.INVOKE_IMPLEMENTATION) { // NOPMD: sentinel comparison
                return answer;
            }
            return GroovyProxyInterceptorLogic.invokeThroughMetaClass(metaClass, proxy, methodName, args);
        }
        if (isUninitialized()) {
            return GroovyProxyInterceptorLogic.handleMetaClass(proxy, persistentClass, null, methodName, args);
        }
        if (GroovyProxyInterceptorLogic.isGetMetaClass(methodName, args)) {
            entityMetaClass = GroovyProxyInterceptorLogic.entityMetaClass(proxy, getImplementation(), entityMetaClass);
            return entityMetaClass;
        }
        // The metaClass property of the initialized proxy is that of the entity
        return GroovyProxyInterceptorLogic.INVOKE_IMPLEMENTATION;
    }

    /**
     * Writes the proxy as a {@link SerializableGroovyProxy}, which reads back through
     * {@link ByteBuddyGroovyProxyFactory} as the same Groovy-aware proxy. Hibernate's own serialized form
     * only rebuilds stock proxies, through the global bytecode provider.
     */
    @Override
    protected Object serializableProxy() {
        return new SerializableGroovyProxy(
                getEntityName(),
                persistentClass,
                interfaces,
                getInternalIdentifier(),
                isReadOnlySettingAvailable() ? Boolean.valueOf(isReadOnly()) : isReadOnlyBeforeAttachedToSession(),
                getSessionFactoryUuid(),
                isAllowLoadOutsideTransaction(),
                getIdentifierMethod,
                setIdentifierMethod,
                componentIdType,
                lazyToString);
    }
}

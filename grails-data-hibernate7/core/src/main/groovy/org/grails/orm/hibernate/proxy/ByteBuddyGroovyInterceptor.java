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

import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.proxy.pojo.bytebuddy.ByteBuddyInterceptor;
import org.hibernate.type.CompositeType;

/**
 * A ByteBuddy interceptor that avoids initializing the proxy for Groovy-specific methods.
 *
 * @since 8.0
 */
public class ByteBuddyGroovyInterceptor extends ByteBuddyInterceptor {

    protected final Method getIdentifierMethod;

    private final Class<?>[] interfaces;
    private final boolean lazyToString;

    /**
     * The metaclass the proxy was given, or {@code null} while it has the metaclass of its persistent class.
     */
    private transient MetaClass metaClass;

    public ByteBuddyGroovyInterceptor(
            String entityName,
            Class<?> persistentClass,
            Class<?>[] interfaces,
            Object id,
            Method getIdentifierMethod,
            Method setIdentifierMethod,
            CompositeType componentIdType,
            SharedSessionContractImplementor session,
            boolean overridesEquals,
            boolean lazyToString) {
        super(
                entityName,
                persistentClass,
                interfaces,
                id,
                getIdentifierMethod,
                setIdentifierMethod,
                componentIdType,
                session,
                overridesEquals);
        this.getIdentifierMethod = getIdentifierMethod;
        this.interfaces = interfaces;
        this.lazyToString = lazyToString;
    }

    @Override
    public Object intercept(Object proxy, Method method, Object[] args) throws Throwable {
        String methodName = method.getName();

        // Reading the identifier never initializes the proxy. The identifier is therefore always read with
        // getInternalIdentifier(), never with Hibernate's getIdentifier(), which loads the entity when
        // hibernate.jpa.compliance.proxy is enabled.
        if (getIdentifierMethod != null && getIdentifierMethod.equals(method)) {
            return getInternalIdentifier();
        }

        // The proxy reads and keeps its own metaclass, initialized or not, and never the entity's
        if (proxy instanceof GroovyObject groovyProxy) {
            if (GroovyProxyInterceptorLogic.isMetaClassAssignment(methodName, args)) {
                metaClass = GroovyProxyInterceptorLogic.assignedMetaClass(args);
                return null;
            }
            Object answer = GroovyProxyInterceptorLogic.handleMetaClass(
                    groovyProxy, getPersistentClass(), metaClass, methodName, args);
            if (answer != GroovyProxyInterceptorLogic.INVOKE_IMPLEMENTATION) { // NOPMD: sentinel comparison
                return answer;
            }
        }

        GroovyProxyInterceptorLogic.InterceptorState state = new GroovyProxyInterceptorLogic.InterceptorState(
                getEntityName(), getPersistentClass(), getInternalIdentifier(), lazyToString);

        if (isUninitialized()) {
            Object result = GroovyProxyInterceptorLogic.handleUninitialized(state, methodName, args);
            if (result != GroovyProxyInterceptorLogic.INVOKE_IMPLEMENTATION) { // NOPMD: sentinel comparison
                return result;
            }
        }

        return this.invoke(method, args, proxy);
    }

    /**
     * Writes the proxy as a {@link SerializableGroovyProxy}, which reads back through
     * {@link ByteBuddyGroovyProxyFactory} as the same Groovy-aware proxy. Hibernate's own serialized form
     * only rebuilds stock proxies, and rejects {@link GrailsBytecodeProvider}.
     */
    @Override
    protected Object serializableProxy() {
        return new SerializableGroovyProxy(
                getEntityName(),
                getPersistentClass(),
                interfaces,
                getInternalIdentifier(),
                isReadOnlySettingAvailable() ? Boolean.valueOf(isReadOnly()) : isReadOnlyBeforeAttachedToSession(),
                getSessionFactoryUuid(),
                getSessionFactoryName(),
                isAllowLoadOutsideTransaction(),
                getIdentifierMethod,
                setIdentifierMethod,
                componentIdType,
                lazyToString);
    }
}

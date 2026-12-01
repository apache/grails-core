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

import groovy.lang.ExpandoMetaClass;
import groovy.lang.GroovyObject;
import groovy.lang.MetaClass;
import groovy.lang.MetaMethod;
import org.codehaus.groovy.runtime.HandleMetaClass;
import org.codehaus.groovy.runtime.InvokerHelper;

import org.grails.datastore.gorm.proxy.ProxyInstanceMetaClass;

/**
 * Pure logic for Groovy proxy interception and handling, decoupled from Hibernate.
 *
 * @since 8.0
 */
public class GroovyProxyInterceptorLogic {

    public static final Object INVOKE_IMPLEMENTATION = new Object();

    /**
     * Setting that controls {@code toString()} on an uninitialized proxy. When {@code false}
     * (the default, matching Grails 7 and earlier), {@code toString()} initializes the proxy
     * and delegates to the entity's own implementation. When {@code true}, the proxy answers
     * {@code entityName:id} without initializing.
     */
    public static final String PROPERTY_LAZY_TO_STRING = "hibernate.grails.proxy.lazy_to_string";

    private static final String GET_META_CLASS = "getMetaClass";
    private static final String SET_META_CLASS = "setMetaClass";
    private static final String META_CLASS_PROPERTY = "metaClass";
    private static final String GET_PROPERTY = "getProperty";
    private static final String SET_PROPERTY = "setProperty";
    private static final String ID_PROPERTY = "id";
    private static final String IDENT_METHOD = "ident";
    private static final String IS_DIRTY = "isDirty";
    private static final String HAS_CHANGED = "hasChanged";
    private static final String TO_STRING = "toString";

    /**
     * Answers a call that reads the metaclass of a Groovy proxy, initialized or not, as a Groovy object answers it
     * for itself: the metaclass the proxy was given, or else that of the persistent class the proxy extends.
     * Forwarding the call to the entity behind an initialized proxy would answer the metaclass of the entity's
     * own class, which is a subclass of the persistent class when the association is typed as the root of a
     * hierarchy, and Groovy would then invoke that subclass's methods on the proxy, which is not an instance of it.
     *
     * @param proxy the proxy
     * @param persistentClass the persistent class the proxy extends
     * @param ownMetaClass the metaclass the proxy was given, or {@code null}
     * @return the metaclass, or {@link #INVOKE_IMPLEMENTATION} when the call does not read it
     */
    static Object handleMetaClass(GroovyObject proxy, Class<?> persistentClass, MetaClass ownMetaClass,
            String methodName, Object... args) {
        int argumentCount = args == null ? 0 : args.length;
        if (argumentCount == 0 && GET_META_CLASS.equals(methodName)) {
            return ownMetaClass != null ? ownMetaClass : InvokerHelper.getMetaClass(persistentClass);
        }
        if (argumentCount == 0 && methodName.endsWith("getStaticMetaClass")) {
            return InvokerHelper.getMetaClass(persistentClass);
        }
        if (argumentCount == 1 && GET_PROPERTY.equals(methodName) && META_CLASS_PROPERTY.equals(args[0])) {
            return metaClassProperty(proxy, persistentClass, ownMetaClass);
        }
        return INVOKE_IMPLEMENTATION;
    }

    /**
     * Whether the call gives a Groovy proxy a metaclass of its own, with {@code setMetaClass} or by setting its
     * {@code metaClass} property. The proxy keeps that metaclass, initialized or not, as a Groovy object does.
     */
    static boolean isMetaClassAssignment(String methodName, Object... args) {
        int argumentCount = args == null ? 0 : args.length;
        return argumentCount == 1 && SET_META_CLASS.equals(methodName) ||
                argumentCount == 2 && SET_PROPERTY.equals(methodName) && META_CLASS_PROPERTY.equals(args[0]);
    }

    /**
     * The metaclass that a call for which {@link #isMetaClassAssignment} holds gives the proxy, without the
     * {@link HandleMetaClass} that Groovy may have wrapped it in.
     */
    static MetaClass assignedMetaClass(Object... args) {
        Object metaClass = args[args.length - 1];
        return metaClass instanceof HandleMetaClass handle ? handle.getAdaptee() : (MetaClass) metaClass;
    }

    /**
     * The {@code metaClass} property of a proxy. Groovy answers this property with a {@link HandleMetaClass}, and
     * the first change made through it gives the object a metaclass of its own. A {@code HandleMetaClass} made
     * for a proxy that still has its persistent class's metaclass would take that metaclass for one the proxy was
     * given, as it is not the metaclass of the proxy class, and would make the change to the persistent class's
     * metaclass, for every instance.
     */
    private static MetaClass metaClassProperty(GroovyObject proxy, Class<?> persistentClass, MetaClass ownMetaClass) {
        MetaClass persistentClassMetaClass = InvokerHelper.getMetaClass(persistentClass);
        if (ownMetaClass == null || ownMetaClass == persistentClassMetaClass) { // NOPMD: identity comparison
            return new ProxyMetaClassHandle(persistentClassMetaClass, proxy);
        }
        return new HandleMetaClass(ownMetaClass, proxy);
    }

    public static Object handleUninitialized(InterceptorState state, String methodName, Object... args) {
        if ((GET_META_CLASS.equals(methodName) || methodName.endsWith("getStaticMetaClass")) &&
                (args == null || args.length == 0)) {
            return InvokerHelper.getMetaClass(state.persistentClass());
        }
        if (GET_PROPERTY.equals(methodName) && args.length == 1) {
            if (ID_PROPERTY.equals(args[0])) {
                return state.identifier();
            }
            if (META_CLASS_PROPERTY.equals(args[0])) {
                return InvokerHelper.getMetaClass(state.persistentClass());
            }
        }
        if (IDENT_METHOD.equals(methodName) && (args == null || args.length == 0)) {
            return state.identifier();
        }
        if ((IS_DIRTY.equals(methodName) || HAS_CHANGED.equals(methodName)) && (args == null || args.length == 0)) {
            return false;
        }
        if (state.lazyToString() && TO_STRING.equals(methodName) && (args == null || args.length == 0)) {
            return state.entityName() + ":" + state.identifier();
        }
        return INVOKE_IMPLEMENTATION;
    }

    public static boolean isGroovyMethod(String methodName) {
        return "getMetaClass".equals(methodName) ||
                "setMetaClass".equals(methodName) ||
                "getProperty".equals(methodName) ||
                "setProperty".equals(methodName) ||
                "invokeMethod".equals(methodName);
    }

    public static ProxyInstanceMetaClass getProxyInstanceMetaClass(Object o) {
        if (o instanceof GroovyObject go) {
            MetaClass mc = go.getMetaClass();
            if (mc instanceof HandleMetaClass hmc) {
                mc = hmc.getAdaptee();
            }
            if (mc instanceof ProxyInstanceMetaClass pmc) {
                return pmc;
            }
        }
        return null;
    }

    public static Object unwrap(Object object) {
        ProxyInstanceMetaClass proxyMc = getProxyInstanceMetaClass(object);
        if (proxyMc != null) {
            return proxyMc.getProxyTarget();
        }
        return null;
    }

    public static Serializable getIdentifier(Object o) {
        ProxyInstanceMetaClass proxyMc = getProxyInstanceMetaClass(o);
        if (proxyMc != null) {
            return proxyMc.getKey();
        }
        return null;
    }

    /**
     * Check if a Groovy proxy is initialized.
     * @return {@code true} if initialized, {@code false} if not initialized, or {@code null} if the object is not a Groovy proxy
     */
    public static Boolean isInitialized(Object o) {
        ProxyInstanceMetaClass proxyMc = getProxyInstanceMetaClass(o);
        if (proxyMc != null) {
            return proxyMc.isProxyInitiated();
        }
        return null;
    }

    public record InterceptorState(String entityName, Class<?> persistentClass, Object identifier, boolean lazyToString) {

        public InterceptorState(String entityName, Class<?> persistentClass, Object identifier) {
            this(entityName, persistentClass, identifier, false);
        }
    }

    /**
     * The {@code metaClass} property of a proxy that has its persistent class's metaclass. As {@link HandleMetaClass}
     * does for an object that has the metaclass of its class, the first change made through it gives the proxy a
     * metaclass of its own, with the methods added to the persistent class's metaclass, and makes the change there.
     */
    private static final class ProxyMetaClassHandle extends HandleMetaClass {

        private final GroovyObject proxy;
        private boolean ownMetaClassGiven;

        ProxyMetaClassHandle(MetaClass persistentClassMetaClass, GroovyObject proxy) {
            super(persistentClassMetaClass);
            this.proxy = proxy;
        }

        @Override
        public GroovyObject replaceDelegate() {
            if (!ownMetaClassGiven) {
                ExpandoMetaClass ownMetaClass = new ExpandoMetaClass(delegate.getTheClass(), false, true);
                if (delegate instanceof ExpandoMetaClass persistentClassMetaClass) {
                    for (MetaMethod method : persistentClassMetaClass.getExpandoMethods()) {
                        ownMetaClass.registerInstanceMethod(method);
                    }
                }
                ownMetaClass.initialize();
                delegate = ownMetaClass;
                ownMetaClassGiven = true;
                proxy.setMetaClass(ownMetaClass);
            }
            return (GroovyObject) delegate;
        }
    }
}

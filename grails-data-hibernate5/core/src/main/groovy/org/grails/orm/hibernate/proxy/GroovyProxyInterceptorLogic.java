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
import java.lang.reflect.Field;
import java.util.List;

import groovy.lang.DelegatingMetaClass;
import groovy.lang.ExpandoMetaClass;
import groovy.lang.GroovyObject;
import groovy.lang.MetaClass;
import groovy.lang.MetaMethod;
import groovy.lang.MetaProperty;
import groovy.lang.Tuple;
import org.codehaus.groovy.runtime.HandleMetaClass;
import org.codehaus.groovy.runtime.InvokerHelper;
import org.codehaus.groovy.runtime.MetaClassHelper;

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
    private static final String INVOKE_METHOD = "invokeMethod";
    private static final String ID_PROPERTY = "id";
    private static final String IDENT_METHOD = "ident";
    private static final String IS_DIRTY = "isDirty";
    private static final String HAS_CHANGED = "hasChanged";
    private static final String TO_STRING = "toString";

    /**
     * Answers a call that reads the metaclass of a Groovy proxy that was given a metaclass of its own, initialized
     * or not, or that is not initialized: the metaclass the proxy was given, or else that of the persistent class
     * the proxy extends. An initialized proxy without a metaclass of its own answers {@link #entityMetaClass}.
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
     * Whether the call is {@code getMetaClass()}.
     */
    static boolean isGetMetaClass(String methodName, Object... args) {
        return (args == null || args.length == 0) && GET_META_CLASS.equals(methodName);
    }

    /**
     * The metaclass of an initialized Groovy proxy that was not given a metaclass of its own: that of the entity
     * behind it, which makes on the entity the calls that the proxy cannot take. The entity's class is a subclass
     * of the persistent class when the association is typed as the root of a hierarchy, and Groovy would otherwise
     * invoke what only that subclass declares or implements on the proxy, which is not an instance of it.
     *
     * @param proxy the initialized proxy
     * @param entity the entity behind the proxy
     * @param previous the metaclass this method last answered for the proxy, or {@code null}
     * @return {@code previous} while the entity and its metaclass are the same, so that Groovy's call sites keep
     * what they selected for the proxy, or else a new metaclass
     */
    static MetaClass entityMetaClass(GroovyObject proxy, Object entity, MetaClass previous) {
        MetaClass metaClass = InvokerHelper.getMetaClass(entity);
        if (previous instanceof EntityMetaClass entityMetaClass && entityMetaClass.entity == entity &&
                entityMetaClass.getAdaptee() == metaClass) { // NOPMD: identity comparison
            return previous;
        }
        return new EntityMetaClass(metaClass, proxy, entity);
    }

    /**
     * Makes a call to one of the {@link GroovyObject} methods that read or write a property or invoke a method by
     * name, {@code getProperty}, {@code setProperty} and {@code invokeMethod}, through the metaclass a Groovy proxy
     * was given, with the proxy as the receiver, as a Groovy object makes them through its metaclass.
     *
     * @param ownMetaClass the metaclass the proxy was given
     * @param proxy the proxy
     * @return the result, or {@link #INVOKE_IMPLEMENTATION} when the call is not one of them
     */
    static Object invokeThroughMetaClass(MetaClass ownMetaClass, Object proxy, String methodName, Object... args) {
        int argumentCount = args == null ? 0 : args.length;
        if (argumentCount == 1 && GET_PROPERTY.equals(methodName) && args[0] instanceof String property) {
            return ownMetaClass.getProperty(proxy, property);
        }
        if (argumentCount == 2 && SET_PROPERTY.equals(methodName) && args[0] instanceof String property) {
            ownMetaClass.setProperty(proxy, property, args[1]);
            return null;
        }
        if (argumentCount == 2 && INVOKE_METHOD.equals(methodName) && args[0] instanceof String name) {
            return ownMetaClass.invokeMethod(proxy, name, args[1]);
        }
        return INVOKE_IMPLEMENTATION;
    }

    /**
     * Whether the call reads the identifier through the {@code id} property or {@code ident()}. Hibernate loads the
     * entity to answer it when {@code hibernate.jpa.compliance.proxy} is enabled, as for the identifier getter.
     */
    static boolean isIdentifierRequest(String methodName, Object... args) {
        int argumentCount = args == null ? 0 : args.length;
        return argumentCount == 0 && IDENT_METHOD.equals(methodName) ||
                argumentCount == 1 && GET_PROPERTY.equals(methodName) && ID_PROPERTY.equals(args[0]);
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

    /**
     * The metaclass of an initialized proxy that was not given one of its own, as {@link #entityMetaClass}
     * describes. A method is selected as for the entity, from the entity's metaclass. It is invoked on the proxy
     * when the proxy is an instance of the class that declares it, as for any Groovy object, so that the proxy
     * still answers {@code getClass()}, {@code equals()}, {@code hashCode()} and Groovy's methods on
     * {@link Object} as itself. Otherwise it is invoked on the entity: it is declared or implemented by the
     * entity's class alone, or added to its metaclass. A field is read and written on the proxy when a class the
     * proxy is an instance of declares it, and otherwise on the entity. Properties are read and written on the
     * entity, as the proxy's {@code getProperty()} and {@code setProperty()} do. The proxy keeps a metaclass it is
     * given.
     */
    private static final class EntityMetaClass extends DelegatingMetaClass {

        private final GroovyObject proxy;
        private final Object entity;

        EntityMetaClass(MetaClass entityMetaClass, GroovyObject proxy, Object entity) {
            super(entityMetaClass);
            this.proxy = proxy;
            this.entity = entity;
        }

        private Object receiver(Object object) {
            return object == proxy ? entity : object; // NOPMD: identity comparison
        }

        /**
         * The object a method call on the proxy is made on: the proxy, when it is an instance of the class that
         * declares the method selected for the call, or else the entity.
         */
        private Object methodReceiver(Object object, String methodName, Object[] arguments) {
            if (object != proxy) { // NOPMD: identity comparison
                return object;
            }
            MetaMethod method;
            try {
                method = delegate.getMetaMethod(methodName, MetaClassHelper.convertToTypeArray(arguments));
            }
            catch (RuntimeException ignored) {
                method = null;
            }
            return method != null && method.getDeclaringClass().getTheClass().isInstance(proxy) ? proxy : entity;
        }

        /**
         * The object a field of the proxy is read or written on: the proxy, when a class it is an instance of
         * declares the field, or else the entity.
         */
        private Object fieldReceiver(Object object, String attribute) {
            if (object != proxy) { // NOPMD: identity comparison
                return object;
            }
            for (Class<?> type = proxy.getClass(); type != null; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (field.getName().equals(attribute)) {
                        return proxy;
                    }
                }
            }
            return entity;
        }

        private static boolean isSetMetaClass(String methodName, Object[] arguments) {
            return arguments != null && arguments.length == 1 && SET_META_CLASS.equals(methodName) &&
                    (arguments[0] == null || arguments[0] instanceof MetaClass);
        }

        private static boolean isMetaClassAssignment(String property, Object newValue) {
            return META_CLASS_PROPERTY.equals(property) && (newValue == null || newValue instanceof MetaClass);
        }

        @Override
        public Object invokeMethod(Object object, String methodName, Object[] arguments) {
            if (object == proxy && isSetMetaClass(methodName, arguments)) { // NOPMD: identity comparison
                proxy.setMetaClass((MetaClass) arguments[0]);
                return null;
            }
            return delegate.invokeMethod(methodReceiver(object, methodName, arguments), methodName, arguments);
        }

        @Override
        public Object invokeMethod(Object object, String methodName, Object arguments) {
            if (arguments == null) {
                return invokeMethod(object, methodName, MetaClassHelper.EMPTY_ARRAY);
            }
            if (arguments instanceof Tuple<?> tuple) {
                return invokeMethod(object, methodName, tuple.toArray());
            }
            if (arguments instanceof Object[] array) {
                return invokeMethod(object, methodName, array);
            }
            return invokeMethod(object, methodName, new Object[] { arguments });
        }

        @Override
        public Object invokeMethod(Class sender, Object receiver, String methodName, Object[] arguments,
                boolean isCallToSuper, boolean fromInsideClass) {
            if (receiver == proxy && isSetMetaClass(methodName, arguments)) { // NOPMD: identity comparison
                proxy.setMetaClass((MetaClass) arguments[0]);
                return null;
            }
            return delegate.invokeMethod(sender, methodReceiver(receiver, methodName, arguments), methodName,
                    arguments, isCallToSuper, fromInsideClass);
        }

        @Override
        public Object invokeMissingMethod(Object instance, String methodName, Object[] arguments) {
            return delegate.invokeMissingMethod(receiver(instance), methodName, arguments);
        }

        @Override
        public Object getProperty(Object object, String property) {
            return delegate.getProperty(receiver(object), property);
        }

        @Override
        public Object getProperty(Class sender, Object receiver, String property, boolean isCallToSuper,
                boolean fromInsideClass) {
            return delegate.getProperty(sender, receiver(receiver), property, isCallToSuper, fromInsideClass);
        }

        @Override
        public void setProperty(Object object, String property, Object newValue) {
            if (object == proxy && isMetaClassAssignment(property, newValue)) { // NOPMD: identity comparison
                proxy.setMetaClass((MetaClass) newValue);
                return;
            }
            delegate.setProperty(receiver(object), property, newValue);
        }

        @Override
        public void setProperty(Class sender, Object receiver, String property, Object newValue,
                boolean isCallToSuper, boolean fromInsideClass) {
            if (receiver == proxy && isMetaClassAssignment(property, newValue)) { // NOPMD: identity comparison
                proxy.setMetaClass((MetaClass) newValue);
                return;
            }
            delegate.setProperty(sender, receiver(receiver), property, newValue, isCallToSuper, fromInsideClass);
        }

        @Override
        public Object invokeMissingProperty(Object instance, String propertyName, Object optionalValue,
                boolean isGetter) {
            return delegate.invokeMissingProperty(receiver(instance), propertyName, optionalValue, isGetter);
        }

        @Override
        public Object getAttribute(Object object, String attribute) {
            return delegate.getAttribute(fieldReceiver(object, attribute), attribute);
        }

        @Override
        public Object getAttribute(Class sender, Object receiver, String attribute, boolean isCallToSuper) {
            return delegate.getAttribute(sender, fieldReceiver(receiver, attribute), attribute, isCallToSuper);
        }

        @Override
        public void setAttribute(Object object, String attribute, Object newValue) {
            delegate.setAttribute(fieldReceiver(object, attribute), attribute, newValue);
        }

        @Override
        public void setAttribute(Class sender, Object receiver, String attribute, Object newValue,
                boolean isCallToSuper, boolean fromInsideClass) {
            delegate.setAttribute(sender, fieldReceiver(receiver, attribute), attribute, newValue, isCallToSuper,
                    fromInsideClass);
        }

        @Override
        public MetaProperty hasProperty(Object object, String name) {
            return delegate.hasProperty(receiver(object), name);
        }

        @Override
        public List<MetaMethod> respondsTo(Object object, String name) {
            return delegate.respondsTo(receiver(object), name);
        }

        @Override
        public List<MetaMethod> respondsTo(Object object, String name, Object[] argTypes) {
            return delegate.respondsTo(receiver(object), name, argTypes);
        }
    }
}

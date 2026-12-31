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
package org.grails.orm.hibernate.proxy

import java.lang.reflect.Field
import java.util.function.Supplier

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import groovy.transform.RecordOptions
import groovy.transform.TupleConstructor
import org.codehaus.groovy.runtime.HandleMetaClass
import org.codehaus.groovy.runtime.InvokerHelper
import org.codehaus.groovy.runtime.MetaClassHelper

import org.grails.datastore.gorm.proxy.ProxyInstanceMetaClass

/**
 * Pure logic for Groovy proxy interception and handling, decoupled from Hibernate.
 *
 * @since 8.0
 */
@CompileStatic
class GroovyProxyInterceptorLogic {

    public static final Object INVOKE_IMPLEMENTATION = new Object()

    /**
     * Setting that controls {@code toString()} on an uninitialized proxy. When {@code false}
     * (the default, matching Grails 7 and earlier), {@code toString()} initializes the proxy
     * and delegates to the entity's own implementation. When {@code true}, the proxy answers
     * {@code entityName:id} without initializing.
     */
    public static final String PROPERTY_LAZY_TO_STRING = 'hibernate.grails.proxy.lazy_to_string'

    private static final String GET_META_CLASS = 'getMetaClass'
    private static final String SET_META_CLASS = 'setMetaClass'
    private static final String META_CLASS_PROPERTY = 'metaClass'
    private static final String GET_PROPERTY = 'getProperty'
    private static final String ID_PROPERTY = 'id'
    private static final String IDENT_METHOD = 'ident'
    private static final String IS_DIRTY = 'isDirty'
    private static final String HAS_CHANGED = 'hasChanged'
    private static final String TO_STRING = 'toString'

    /**
     * Answers a call that reads the metaclass of an uninitialized Groovy proxy: the metaclass of the persistent class
     * the proxy extends, without loading the entity. An initialized proxy answers {@link #entityMetaClass}.
     *
     * @param persistentClass the persistent class the proxy extends
     * @param entity loads the entity behind the proxy, when a change is made through its {@code metaClass} property
     * @return the metaclass, or {@link #INVOKE_IMPLEMENTATION} when the call does not read it
     */
    @PackageScope
    static Object handleMetaClass(Class<?> persistentClass, Supplier<Object> entity, String methodName,
            Object... args) {
        int argumentCount = args == null ? 0 : args.length
        if (argumentCount == 0 && (GET_META_CLASS == methodName || methodName.endsWith('getStaticMetaClass'))) {
            return InvokerHelper.getMetaClass(persistentClass)
        }
        if (argumentCount == 1 && GET_PROPERTY == methodName && META_CLASS_PROPERTY == args[0]) {
            return new ProxyMetaClassHandle(InvokerHelper.getMetaClass(persistentClass), entity)
        }
        return INVOKE_IMPLEMENTATION
    }

    /**
     * Whether the call is {@code getMetaClass()}.
     */
    @PackageScope
    static boolean isGetMetaClass(String methodName, Object... args) {
        return (args == null || args.length == 0) && GET_META_CLASS == methodName
    }

    /**
     * The metaclass of an initialized Groovy proxy: that of the entity behind it, which makes on the entity the
     * calls that the proxy cannot take. The entity's class is a subclass of the persistent class when the association
     * is typed as the root of a hierarchy, and Groovy would otherwise invoke what only that subclass declares or
     * implements on the proxy, which is not an instance of it.
     *
     * @param proxy the initialized proxy
     * @param entity the entity behind the proxy
     * @param previous the metaclass this method last answered for the proxy, or {@code null}
     * @return {@code previous} while the entity and its metaclass are the same, so that Groovy's call sites keep
     * what they selected for the proxy, or else a new metaclass
     */
    @PackageScope
    static MetaClass entityMetaClass(GroovyObject proxy, Object entity, MetaClass previous) {
        MetaClass metaClass = InvokerHelper.getMetaClass(entity)
        if (previous instanceof EntityMetaClass) {
            EntityMetaClass entityMetaClass = (EntityMetaClass) previous
            if (entityMetaClass.entity.is(entity) && entityMetaClass.adaptee.is(metaClass)) {
                return previous
            }
        }
        return new EntityMetaClass(metaClass, proxy, entity)
    }

    /**
     * Whether the call reads the identifier through the {@code id} property or {@code ident()}. Hibernate loads the
     * entity to answer it when {@code hibernate.jpa.compliance.proxy} is enabled, as for the identifier getter.
     */
    @PackageScope
    static boolean isIdentifierRequest(String methodName, Object... args) {
        int argumentCount = args == null ? 0 : args.length
        return argumentCount == 0 && IDENT_METHOD == methodName ||
                argumentCount == 1 && GET_PROPERTY == methodName && ID_PROPERTY == args[0]
    }

    static Object handleUninitialized(InterceptorState state, String methodName, Object... args) {
        if ((GET_META_CLASS == methodName || methodName.endsWith('getStaticMetaClass')) &&
                (args == null || args.length == 0)) {
            return InvokerHelper.getMetaClass(state.persistentClass())
        }
        if (GET_PROPERTY == methodName && args.length == 1) {
            if (ID_PROPERTY == args[0]) {
                return state.identifier()
            }
            if (META_CLASS_PROPERTY == args[0]) {
                return InvokerHelper.getMetaClass(state.persistentClass())
            }
        }
        if (IDENT_METHOD == methodName && (args == null || args.length == 0)) {
            return state.identifier()
        }
        if ((IS_DIRTY == methodName || HAS_CHANGED == methodName) && (args == null || args.length == 0)) {
            return false
        }
        if (state.lazyToString() && TO_STRING == methodName && (args == null || args.length == 0)) {
            return state.entityName() + ':' + state.identifier()
        }
        return INVOKE_IMPLEMENTATION
    }

    static boolean isGroovyMethod(String methodName) {
        return 'getMetaClass' == methodName ||
                'setMetaClass' == methodName ||
                'getProperty' == methodName ||
                'setProperty' == methodName ||
                'invokeMethod' == methodName
    }

    static ProxyInstanceMetaClass getProxyInstanceMetaClass(Object o) {
        if (o instanceof GroovyObject) {
            MetaClass mc = o.getMetaClass()
            if (mc instanceof HandleMetaClass) {
                mc = ((HandleMetaClass) mc).getAdaptee()
            }
            if (mc instanceof ProxyInstanceMetaClass) {
                return (ProxyInstanceMetaClass) mc
            }
        }
        return null
    }

    static Object unwrap(Object object) {
        ProxyInstanceMetaClass proxyMc = getProxyInstanceMetaClass(object)
        if (proxyMc != null) {
            return proxyMc.getProxyTarget()
        }
        return null
    }

    static Serializable getIdentifier(Object o) {
        ProxyInstanceMetaClass proxyMc = getProxyInstanceMetaClass(o)
        if (proxyMc != null) {
            return proxyMc.getKey()
        }
        return null
    }

    /**
     * Check if a Groovy proxy is initialized.
     * @return {@code true} if initialized, {@code false} if not initialized, or {@code null} if the object is not a Groovy proxy
     */
    static Boolean isInitialized(Object o) {
        ProxyInstanceMetaClass proxyMc = getProxyInstanceMetaClass(o)
        if (proxyMc != null) {
            return proxyMc.isProxyInitiated()
        }
        return null
    }

    // CodeNarc reads the components of an annotated nested record as fields and reports their indentation
    @SuppressWarnings('Indentation')
    @RecordOptions(getAt = false, toList = false, toMap = false, size = false)
    @TupleConstructor(defaults = false, namedVariant = false)
    record InterceptorState(String entityName, Class<?> persistentClass, Object identifier, boolean lazyToString) {

        InterceptorState(String entityName, Class<?> persistentClass, Object identifier) {
            this(entityName, persistentClass, identifier, false)
        }
    }

    /**
     * The {@code metaClass} property of an uninitialized proxy. Reading it does not load the entity. The first change
     * made through it loads the entity and makes the change to a metaclass of the entity's own, as Hibernate's own
     * proxies do and as on an initialized proxy, so that the change stays on that instance, and the initialized proxy
     * answers it with what the entity's metaclass already has.
     */
    private static final class ProxyMetaClassHandle extends HandleMetaClass {

        private final Supplier<Object> entity
        private boolean entityMetaClassGiven

        @PackageScope
        ProxyMetaClassHandle(MetaClass persistentClassMetaClass, Supplier<Object> entity) {
            super(persistentClassMetaClass)
            this.entity = entity
        }

        @Override
        GroovyObject replaceDelegate() {
            if (!entityMetaClassGiven) {
                Object loaded = entity.get()
                this.@delegate = (MetaClass) new HandleMetaClass(InvokerHelper.getMetaClass(loaded), loaded).replaceDelegate()
                entityMetaClassGiven = true
            }
            return (GroovyObject) this.@delegate
        }

    }

    /**
     * The metaclass of an initialized proxy, as {@link #entityMetaClass} describes. A method is selected as for the
     * entity, from the entity's metaclass. It is invoked on the proxy when the proxy is an instance of the class that
     * declares it, as for any Groovy object, so that the proxy still answers {@code getClass()}, {@code equals()},
     * {@code hashCode()} and Groovy's methods on {@link Object} as itself. Otherwise it is invoked on the entity: it
     * is declared or implemented by the entity's class alone, or added to its metaclass. A field is read and written
     * on the proxy when a class the proxy is an instance of declares it, and otherwise on the entity. Properties are
     * read and written on the entity, as the proxy's {@code getProperty()} and {@code setProperty()} do.
     */
    private static final class EntityMetaClass extends DelegatingMetaClass {

        private final GroovyObject proxy
        private final Object entity

        @PackageScope
        EntityMetaClass(MetaClass entityMetaClass, GroovyObject proxy, Object entity) {
            super(entityMetaClass)
            this.proxy = proxy
            this.entity = entity
        }

        private Object targetOf(Object object) {
            return object.is(proxy) ? entity : object
        }

        /**
         * The object a method call on the proxy is made on: the proxy, when it is an instance of the class that
         * declares the method selected for the call, or else the entity.
         */
        private Object methodReceiver(Object object, String methodName, Object[] arguments) {
            if (!object.is(proxy)) {
                return object
            }
            MetaMethod method
            try {
                method = this.@delegate.getMetaMethod(methodName, MetaClassHelper.convertToTypeArray(arguments))
            } catch (RuntimeException ignored) {
                method = null
            }
            return method != null && method.declaringClass.theClass.isInstance(proxy) ? proxy : entity
        }

        /**
         * The object a field of the proxy is read or written on: the proxy, when a class it is an instance of
         * declares the field, or else the entity.
         */
        private Object fieldReceiver(Object object, String attribute) {
            if (!object.is(proxy)) {
                return object
            }
            for (Class<?> type = proxy.getClass(); type != null; type = type.superclass) {
                for (Field field : type.declaredFields) {
                    if (field.name == attribute) {
                        return proxy
                    }
                }
            }
            return entity
        }

        @Override
        Object invokeMethod(Object object, String methodName, Object[] arguments) {
            return this.@delegate.invokeMethod(methodReceiver(object, methodName, arguments), methodName, arguments)
        }

        @Override
        Object invokeMethod(Object object, String methodName, Object arguments) {
            if (arguments == null) {
                return invokeMethod(object, methodName, MetaClassHelper.EMPTY_ARRAY)
            }
            if (arguments instanceof Tuple) {
                return invokeMethod(object, methodName, ((Tuple) arguments).toArray())
            }
            if (arguments instanceof Object[]) {
                return invokeMethod(object, methodName, (Object[]) arguments)
            }
            return invokeMethod(object, methodName, [arguments] as Object[])
        }

        @Override
        Object invokeMethod(Class sender, Object receiver, String methodName, Object[] arguments,
                boolean isCallToSuper, boolean fromInsideClass) {
            return this.@delegate.invokeMethod(sender, methodReceiver(receiver, methodName, arguments), methodName,
                    arguments, isCallToSuper, fromInsideClass)
        }

        @Override
        Object invokeMissingMethod(Object instance, String methodName, Object[] arguments) {
            return this.@delegate.invokeMissingMethod(targetOf(instance), methodName, arguments)
        }

        @Override
        Object getProperty(Object object, String property) {
            return this.@delegate.getProperty(targetOf(object), property)
        }

        @Override
        Object getProperty(Class sender, Object receiver, String property, boolean isCallToSuper,
                boolean fromInsideClass) {
            return this.@delegate.getProperty(sender, targetOf(receiver), property, isCallToSuper, fromInsideClass)
        }

        @Override
        void setProperty(Object object, String property, Object newValue) {
            this.@delegate.setProperty(targetOf(object), property, newValue)
        }

        @Override
        void setProperty(Class sender, Object receiver, String property, Object newValue,
                boolean isCallToSuper, boolean fromInsideClass) {
            this.@delegate.setProperty(sender, targetOf(receiver), property, newValue, isCallToSuper, fromInsideClass)
        }

        @Override
        Object invokeMissingProperty(Object instance, String propertyName, Object optionalValue,
                boolean isGetter) {
            return this.@delegate.invokeMissingProperty(targetOf(instance), propertyName, optionalValue, isGetter)
        }

        @Override
        Object getAttribute(Object object, String attribute) {
            return this.@delegate.getAttribute(fieldReceiver(object, attribute), attribute)
        }

        @Override
        Object getAttribute(Class sender, Object receiver, String attribute, boolean isCallToSuper) {
            return this.@delegate.getAttribute(sender, fieldReceiver(receiver, attribute), attribute, isCallToSuper)
        }

        @Override
        void setAttribute(Object object, String attribute, Object newValue) {
            this.@delegate.setAttribute(fieldReceiver(object, attribute), attribute, newValue)
        }

        @Override
        void setAttribute(Class sender, Object receiver, String attribute, Object newValue,
                boolean isCallToSuper, boolean fromInsideClass) {
            this.@delegate.setAttribute(sender, fieldReceiver(receiver, attribute), attribute, newValue, isCallToSuper,
                    fromInsideClass)
        }

        @Override
        MetaProperty hasProperty(Object object, String name) {
            return this.@delegate.hasProperty(targetOf(object), name)
        }

        @Override
        List<MetaMethod> respondsTo(Object object, String name) {
            return this.@delegate.respondsTo(targetOf(object), name)
        }

        @Override
        List<MetaMethod> respondsTo(Object object, String name, Object[] argTypes) {
            return this.@delegate.respondsTo(targetOf(object), name, argTypes)
        }

    }

}

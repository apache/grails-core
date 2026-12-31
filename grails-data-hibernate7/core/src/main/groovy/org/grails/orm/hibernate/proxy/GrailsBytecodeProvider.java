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

import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Map;

import org.hibernate.bytecode.enhance.spi.EnhancementContext;
import org.hibernate.bytecode.enhance.spi.Enhancer;
import org.hibernate.bytecode.internal.bytebuddy.ByteBuddyState;
import org.hibernate.bytecode.internal.bytebuddy.BytecodeProviderImpl;
import org.hibernate.bytecode.spi.BytecodeProvider;
import org.hibernate.bytecode.spi.ProxyFactoryFactory;
import org.hibernate.bytecode.spi.ReflectionOptimizer;
import org.hibernate.property.access.internal.PropertyAccessEmbeddedImpl;
import org.hibernate.property.access.spi.Getter;
import org.hibernate.property.access.spi.GetterFieldImpl;
import org.hibernate.property.access.spi.GetterMethodImpl;
import org.hibernate.property.access.spi.PropertyAccess;
import org.hibernate.property.access.spi.Setter;
import org.hibernate.property.access.spi.SetterFieldImpl;
import org.hibernate.property.access.spi.SetterMethodImpl;
import org.hibernate.proxy.pojo.bytebuddy.ByteBuddyProxyHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A {@link BytecodeProvider} implementation for Hibernate 7 that provides Groovy-aware proxies.
 *
 * <p>Entities are instantiated, and their properties read and written, through the classes Hibernate's own ByteBuddy
 * provider generates, and failures are reported as Hibernate reports them with reflection. Where no such class can be
 * generated, or it could not access a property, or a property has an accessor that is not one of Hibernate's own,
 * Hibernate uses reflection.
 *
 * @since 8.0
 */
public class GrailsBytecodeProvider implements BytecodeProvider, java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LoggerFactory.getLogger(GrailsBytecodeProvider.class);

    private final ByteBuddyState byteBuddyState;
    private final ByteBuddyProxyHelper proxyHelper;

    // Only generates the reflection optimizers; the proxies are loaded through the state above.
    private transient volatile BytecodeProviderImpl optimizerProvider;

    public GrailsBytecodeProvider() {
        this.byteBuddyState = new ByteBuddyState();
        this.proxyHelper = createProxyHelper();
    }

    protected ByteBuddyProxyHelper createProxyHelper() {
        return new ByteBuddyProxyHelper(byteBuddyState);
    }

    /** The state the proxy classes are loaded through, which the Groovy proxy wrapper is loaded through as well. */
    public ByteBuddyState getByteBuddyState() {
        return byteBuddyState;
    }

    public ByteBuddyProxyHelper getProxyHelper() {
        return proxyHelper;
    }

    @Override
    public ProxyFactoryFactory getProxyFactoryFactory() {
        return new GrailsProxyFactoryFactory(this);
    }

    /**
     * Hibernate 7 does not call this method. It is passed no property accesses, so whether the accessors are
     * Hibernate's own cannot be checked.
     */
    @Override
    @SuppressWarnings("removal")
    public ReflectionOptimizer getReflectionOptimizer(
            Class clazz, String[] getterNames, String[] setterNames, Class[] types) {
        return null;
    }

    @Override
    @SuppressWarnings("removal")
    public ReflectionOptimizer getReflectionOptimizer(Class<?> clazz, Map<String, PropertyAccess> propertyAccessMap) {
        try {
            Collection<PropertyAccess> accesses = propertyAccessMap.values();
            if (!accesses.stream().allMatch(access -> hasStandardAccessors(access) && isAccessibleTo(clazz, access))) {
                return null;
            }
            ReflectionOptimizer optimizer = optimizerProvider().getReflectionOptimizer(clazz, propertyAccessMap);
            return optimizer == null ? null : new ExceptionTranslatingReflectionOptimizer(clazz, accesses, optimizer);
        }
        catch (RuntimeException | LinkageError e) {
            LOG.warn("Unable to generate a reflection optimizer for [{}], reflection is used instead",
                    clazz.getName(), e);
            return null;
        }
    }

    /**
     * The generated class uses the method or the field behind an accessor, not the accessor itself. Hibernate generates
     * it for subclasses of its accessors as well, whose own behavior would then be lost.
     */
    private static boolean hasStandardAccessors(PropertyAccess access) {
        if (access.getClass() == PropertyAccessEmbeddedImpl.class) {
            return true;
        }
        Getter getter = access.getGetter();
        Setter setter = access.getSetter();
        return getter != null && setter != null &&
                (getter.getClass() == GetterMethodImpl.class || getter.getClass() == GetterFieldImpl.class) &&
                (setter.getClass() == SetterMethodImpl.class || setter.getClass() == SetterFieldImpl.class);
    }

    /**
     * The generated class is a class of its own in the package of the entity. It converts each value to the type of
     * the property and calls a public accessor on the class that declares it, so both have to be accessible in that
     * package, or it fails with an {@link IllegalAccessError} once it is used. Accessors that are not public need no
     * check, as Hibernate calls those of a superclass through a class it generates in the package of the superclass.
     */
    private static boolean isAccessibleTo(Class<?> entityType, PropertyAccess access) {
        if (access.getClass() == PropertyAccessEmbeddedImpl.class) {
            return true;
        }
        Getter getter = access.getGetter();
        Setter setter = access.getSetter();
        Member writer = setter instanceof SetterFieldImpl fieldSetter ? fieldSetter.getField() : setter.getMethod();
        Class<?> writtenType = writer instanceof Method method ?
                method.getParameterTypes()[0] : ((Field) writer).getType();
        return isAccessibleTo(entityType, getter.getReturnTypeClass()) && isAccessibleTo(entityType, writtenType) &&
                isOwnerAccessibleTo(entityType, getter.getMember()) && isOwnerAccessibleTo(entityType, writer);
    }

    private static boolean isOwnerAccessibleTo(Class<?> entityType, Member member) {
        return !Modifier.isPublic(member.getModifiers()) || isAccessibleTo(entityType, member.getDeclaringClass());
    }

    /**
     * Whether the JVM lets a class in the package of the entity use the type. Unlike the compiler, it does not look at
     * the classes a nested type is declared in.
     */
    private static boolean isAccessibleTo(Class<?> entityType, Class<?> type) {
        Class<?> elementType = type;
        while (elementType.isArray()) {
            elementType = elementType.getComponentType();
        }
        // Packages of the same name are different ones for the JVM if their classes have different class loaders
        return Modifier.isPublic(elementType.getModifiers()) ||
                elementType.getClassLoader() == entityType.getClassLoader() &&
                elementType.getPackageName().equals(entityType.getPackageName());
    }

    @Override
    public Enhancer getEnhancer(EnhancementContext enhancementContext) {
        return null;
    }

    @Override
    public void resetCaches() {
        BytecodeProviderImpl provider = this.optimizerProvider;
        if (provider != null) {
            provider.resetCaches();
        }
    }

    private BytecodeProviderImpl optimizerProvider() {
        BytecodeProviderImpl provider = this.optimizerProvider;
        if (provider == null) {
            provider = new BytecodeProviderImpl();
            this.optimizerProvider = provider;
        }
        return provider;
    }
}

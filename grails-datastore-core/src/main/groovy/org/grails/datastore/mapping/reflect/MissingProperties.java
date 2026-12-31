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
package org.grails.datastore.mapping.reflect;

import java.beans.BeanInfo;
import java.beans.Introspector;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import groovy.lang.ExpandoMetaClass;
import groovy.lang.ExpandoMetaClassCreationHandle;
import groovy.lang.GroovySystem;
import groovy.lang.MetaClass;
import groovy.lang.MetaClassImpl;
import groovy.lang.MetaClassRegistry;
import groovy.lang.MetaMethod;
import groovy.lang.MetaProperty;
import org.codehaus.groovy.reflection.CachedField;
import org.codehaus.groovy.reflection.ClassInfo;
import org.codehaus.groovy.runtime.metaclass.MetaClassRegistryImpl;
import org.codehaus.groovy.runtime.metaclass.MethodMetaProperty;
import org.codehaus.groovy.util.FastArray;

/**
 * Tells when a class cannot have a property, without creating a {@link MetaClass} for it.
 *
 * <p>Most conventions Grails looks up are absent from most classes, and asking a MetaClass that does not exist
 * yet introspects the whole type hierarchy only to answer {@code null}. The members a stock MetaClass builds its
 * properties from can be checked by name instead. The check is one-sided: {@code true} means that Groovy would
 * not find the property either, {@code false} only means that the MetaClass has to be asked.
 */
final class MissingProperties {

    private static final String[] ACCESSOR_PREFIXES = {"get", "is", "set"};

    /** The package the JDK searches for the BeanInfo of its own classes, unless told otherwise. */
    private static final String DEFAULT_BEAN_INFO_PACKAGE = "sun.beans.infos";

    /** The names of the fields and accessors one type declares itself, or null when they cannot be read. */
    private static final ClassValue<DeclaredNames> DECLARED_NAMES = new ClassValue<>() {
        @Override
        protected DeclaredNames computeValue(Class<?> type) {
            try {
                return DeclaredNames.of(type);
            }
            catch (LinkageError e) {
                return null;
            }
        }
    };

    /** Whether Groovy would find a MetaClass written for the type by its naming convention. */
    private static final ClassValue<Boolean> CUSTOM_META_CLASS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                Class.forName("groovy.runtime.metaclass." + type.getName() + "MetaClass", false, MetaClassRegistry.class.getClassLoader());
                return true;
            }
            catch (ClassNotFoundException e) {
                return false;
            }
            catch (LinkageError e) {
                return true;
            }
        }
    };

    /**
     * Whether the type comes with a BeanInfo, which can name properties after any method, as far as its own class
     * loader can tell. The context class loader differs between threads and over time, so it is never part of this.
     */
    private static final ClassValue<Boolean> EXPLICIT_BEAN_INFO = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return BeanInfo.class.isAssignableFrom(type) || isBeanInfoVisible(type, type.getClassLoader());
        }
    };

    private MissingProperties() {
    }

    /**
     * @return whether the class has, or would be given, a MetaClass that reflects nothing but its declared members
     * and the registered extension methods, none of which a BeanInfo describes differently. Changes to the MetaClass
     * of a superclass or an interface count, since Groovy looks for a property there too.
     */
    static boolean hasStockMetaClass(Class<?> clazz) {
        MetaClassRegistry.MetaClassCreationHandle handle = GroovySystem.getMetaClassRegistry().getMetaClassCreationHandler();
        if (handle.getClass() != MetaClassRegistry.MetaClassCreationHandle.class && handle.getClass() != ExpandoMetaClassCreationHandle.class) {
            return false;
        }
        for (String searched : Introspector.getBeanInfoSearchPath()) {
            if (!DEFAULT_BEAN_INFO_PACKAGE.equals(searched)) {
                return false;
            }
        }
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader == null) {
            // What the Introspector falls back to
            contextLoader = ClassLoader.getSystemClassLoader();
        }
        for (ClassInfo info : ClassInfo.getClassInfo(clazz).getCachedClass().getHierarchy()) {
            if (!isStock(info) || hasExplicitBeanInfo(info.getTheClass(), contextLoader)) {
                return false;
            }
        }
        return handle.isDisableCustomMetaClassLookup() || !CUSTOM_META_CLASS.get(clazz);
    }

    /** @return whether a class with a stock MetaClass certainly has no static property of the name */
    static boolean isStaticPropertyMissing(Class<?> clazz, String name) {
        return isMissing(clazz, name, true);
    }

    /** @return whether a class with a stock MetaClass certainly has no property of the name, static or not */
    static boolean isPropertyMissing(Class<?> clazz, String name) {
        return isMissing(clazz, name, false);
    }

    /**
     * @return whether any type of the hierarchy, or an extension module, may have an accessor of the property, as a type
     * whose members cannot be read may
     */
    static boolean hasAccessor(Class<?> clazz, String name) {
        String[] accessors = accessorNames(name);
        for (ClassInfo info : ClassInfo.getClassInfo(clazz).getCachedClass().getHierarchy()) {
            DeclaredNames declared = DECLARED_NAMES.get(info.getTheClass());
            if (declared == null || containsAny(declared.staticNames(), accessors) || containsAny(declared.competitors(), accessors)) {
                return true;
            }
        }
        return hasExtensionAccessor(clazz, accessors);
    }

    /**
     * Several accessors of one property compete, and which one a MetaClass picks depends on more than their names.
     *
     * @return whether the property may have any other accessor than one kind of static getter, <code>getFoo()</code>
     * or <code>isFoo()</code>, and the static setter that belongs to it, as a type whose members cannot be read may
     */
    static boolean hasCompetingAccessor(Class<?> clazz, String name) {
        String[] accessors = accessorNames(name);
        String capitalized = NameUtils.capitalize(name);
        boolean get = false;
        boolean is = false;
        for (ClassInfo info : ClassInfo.getClassInfo(clazz).getCachedClass().getHierarchy()) {
            DeclaredNames declared = DECLARED_NAMES.get(info.getTheClass());
            if (declared == null || containsAny(declared.competitors(), accessors)) {
                return true;
            }
            if (!capitalized.equals(name)) {
                for (String prefix : ACCESSOR_PREFIXES) {
                    if (declared.staticNames().contains(prefix + name)) {
                        return true;
                    }
                }
            }
            get |= declared.staticNames().contains("get" + capitalized);
            is |= declared.staticNames().contains("is" + capitalized);
        }
        return (get && is) || hasExtensionAccessor(clazz, accessors);
    }

    private static boolean hasExtensionAccessor(Class<?> clazz, String[] accessors) {
        return !(GroovySystem.getMetaClassRegistry() instanceof MetaClassRegistryImpl registry) ||
                hasExtension(registry.getStaticMethods(), clazz, accessors) ||
                hasExtension(registry.getInstanceMethods(), clazz, accessors);
    }

    // Groovy holds the MetaClass it created itself softly. One that was installed, or changed, is held strongly.
    private static boolean isStock(ClassInfo info) {
        if (info.getStrongMetaClass() != null) {
            return false;
        }
        MetaClass metaClass = info.getMetaClassForClass();
        return metaClass == null || metaClass.getClass() == MetaClassImpl.class ||
                (metaClass.getClass() == ExpandoMetaClass.class && !((ExpandoMetaClass) metaClass).isModified());
    }

    // Looks where the Introspector does, which a MetaClass takes its properties from
    private static boolean hasExplicitBeanInfo(Class<?> type, ClassLoader contextLoader) {
        return EXPLICIT_BEAN_INFO.get(type) ||
                (contextLoader != type.getClassLoader() && isBeanInfoVisible(type, contextLoader));
    }

    private static boolean isBeanInfoVisible(Class<?> type, ClassLoader loader) {
        String typeName = type.getName();
        if (typeName.startsWith("java.")) {
            return false;
        }
        try {
            return BeanInfo.class.isAssignableFrom(Class.forName(typeName + "BeanInfo", false, loader));
        }
        catch (ClassNotFoundException e) {
            return false;
        }
        catch (LinkageError e) {
            return true;
        }
    }

    /**
     * An existing MetaClass keeps the properties of a BeanInfo that was visible when it was created, even if the
     * search path of the {@link Introspector} or the context class loader has changed since. Only what the MetaClass
     * holds itself is looked at: {@link MetaClass#getMetaProperty(String)} would answer a miss by creating the
     * MetaClass of every supertype.
     *
     * @return whether the type has a MetaClass that may know the property
     */
    private static boolean isKnownToMetaClass(ClassInfo info, String name, boolean onlyStatic) {
        MetaClass existing = info.getMetaClassForClass();
        if (existing == null) {
            return false;
        }
        if (!(existing instanceof MetaClassImpl metaClass)) {
            return true;
        }
        Class<?> type = info.getTheClass();
        // With the class as the receiver, this finds static properties only, and wraps the getter of a bean property
        MetaProperty property = metaClass.getEffectiveGetMetaProperty(type, type, name, false);
        if (property instanceof CachedField || property instanceof MethodMetaProperty.GetBeanMethodMetaProperty) {
            return true;
        }
        if (!onlyStatic) {
            for (MetaProperty candidate : metaClass.getProperties()) {
                if (name.equals(candidate.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isMissing(Class<?> clazz, String name, boolean onlyStatic) {
        if (name == null || name.isEmpty() || clazz.isArray() ||
                !(GroovySystem.getMetaClassRegistry() instanceof MetaClassRegistryImpl registry)) {
            return false;
        }
        String[] accessors = accessorNames(name);
        for (ClassInfo info : ClassInfo.getClassInfo(clazz).getCachedClass().getHierarchy()) {
            DeclaredNames declared = DECLARED_NAMES.get(info.getTheClass());
            if (declared == null || declared.mayDeclare(name, accessors, onlyStatic) || isKnownToMetaClass(info, name, onlyStatic)) {
                return false;
            }
        }
        // Not cached: an extension module can be registered while the application runs
        return !hasExtension(registry.getStaticMethods(), clazz, accessors) &&
                (onlyStatic || !hasExtension(registry.getInstanceMethods(), clazz, accessors));
    }

    // Groovy derives the property foo from getfoo() as well as from getFoo()
    private static String[] accessorNames(String name) {
        String capitalized = NameUtils.capitalize(name);
        String[] names = new String[ACCESSOR_PREFIXES.length * 2];
        for (int i = 0; i < ACCESSOR_PREFIXES.length; i++) {
            names[2 * i] = ACCESSOR_PREFIXES[i] + capitalized;
            names[2 * i + 1] = ACCESSOR_PREFIXES[i] + name;
        }
        return names;
    }

    private static boolean hasExtension(FastArray methods, Class<?> clazz, String[] accessors) {
        int size = methods.size();
        Object[] elements = methods.getArray();
        for (int i = 0; i < size; i++) {
            MetaMethod method = (MetaMethod) elements[i];
            if (isAccessor(method.getName())) {
                for (String accessor : accessors) {
                    if (accessor.equals(method.getName()) && method.getDeclaringClass().getTheClass().isAssignableFrom(clazz)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean containsAny(Set<String> names, String[] candidates) {
        for (String candidate : candidates) {
            if (names.contains(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAccessor(String methodName) {
        for (String prefix : ACCESSOR_PREFIXES) {
            if (methodName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param competitors the accessors that can make a property non-static, change its type or replace the accessors a
     * superclass has for it: those of instances, and static setters without a static getter of the same type
     */
    private record DeclaredNames(Set<String> staticNames, Set<String> instanceNames, Set<String> competitors) {

        static DeclaredNames of(Class<?> type) {
            Set<String> staticNames = new HashSet<>();
            Set<String> instanceNames = new HashSet<>();
            Set<String> competitors = new HashSet<>();
            Map<String, Class<?>> getterTypes = new HashMap<>();
            for (Field field : type.getDeclaredFields()) {
                (Modifier.isStatic(field.getModifiers()) ? staticNames : instanceNames).add(field.getName());
            }
            Method[] methods = type.getDeclaredMethods();
            for (Method method : methods) {
                if (isAccessor(method.getName())) {
                    (Modifier.isStatic(method.getModifiers()) ? staticNames : instanceNames).add(method.getName());
                    if (Modifier.isStatic(method.getModifiers()) && method.getParameterCount() == 0) {
                        getterTypes.put(method.getName(), method.getReturnType());
                    }
                }
            }
            for (Method method : methods) {
                String methodName = method.getName();
                boolean setter = methodName.startsWith("set");
                // GroovyObject.getProperty(String), for one, is no accessor of a property named property
                if (!isAccessor(methodName) || method.getParameterCount() != (setter ? 1 : 0)) {
                    continue;
                }
                if (!Modifier.isStatic(method.getModifiers())) {
                    competitors.add(methodName);
                }
                else if (setter) {
                    String property = methodName.substring("set".length());
                    Class<?> getterType = getterTypes.getOrDefault("get" + property, getterTypes.get("is" + property));
                    if (method.getParameterTypes()[0] != getterType) {
                        competitors.add(methodName);
                    }
                }
            }
            return new DeclaredNames(Set.copyOf(staticNames), Set.copyOf(instanceNames), Set.copyOf(competitors));
        }

        boolean mayDeclare(String property, String[] accessors, boolean onlyStatic) {
            return contains(staticNames, property, accessors) || (!onlyStatic && contains(instanceNames, property, accessors));
        }

        private static boolean contains(Set<String> names, String property, String[] accessors) {
            return names.contains(property) || containsAny(names, accessors);
        }
    }
}

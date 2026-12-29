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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;

import groovy.lang.ExpandoMetaClass;
import groovy.lang.ExpandoMetaClassCreationHandle;
import groovy.lang.GroovySystem;
import groovy.lang.MetaClass;
import groovy.lang.MetaClassImpl;
import groovy.lang.MetaClassRegistry;
import groovy.lang.MetaMethod;
import org.codehaus.groovy.reflection.ClassInfo;
import org.codehaus.groovy.runtime.metaclass.MetaClassRegistryImpl;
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

    private MissingProperties() {
    }

    /**
     * @return whether the class has, or would be given, a MetaClass that reflects nothing but its declared members
     * and the registered extension methods. Changes to the MetaClass of a superclass or an interface count, since
     * Groovy looks for a property there too.
     */
    static boolean hasStockMetaClass(Class<?> clazz) {
        MetaClassRegistry.MetaClassCreationHandle handle = GroovySystem.getMetaClassRegistry().getMetaClassCreationHandler();
        if (handle.getClass() != MetaClassRegistry.MetaClassCreationHandle.class && handle.getClass() != ExpandoMetaClassCreationHandle.class) {
            return false;
        }
        for (ClassInfo info : ClassInfo.getClassInfo(clazz).getCachedClass().getHierarchy()) {
            if (!isStock(info)) {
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

    // Groovy holds the MetaClass it created itself softly. One that was installed, or changed, is held strongly.
    private static boolean isStock(ClassInfo info) {
        if (info.getStrongMetaClass() != null) {
            return false;
        }
        MetaClass metaClass = info.getMetaClassForClass();
        return metaClass == null || metaClass.getClass() == MetaClassImpl.class ||
                (metaClass.getClass() == ExpandoMetaClass.class && !((ExpandoMetaClass) metaClass).isModified());
    }

    private static boolean isMissing(Class<?> clazz, String name, boolean onlyStatic) {
        if (name == null || name.isEmpty() || clazz.isArray() ||
                !(GroovySystem.getMetaClassRegistry() instanceof MetaClassRegistryImpl registry)) {
            return false;
        }
        String[] accessors = accessorNames(name);
        for (ClassInfo info : ClassInfo.getClassInfo(clazz).getCachedClass().getHierarchy()) {
            DeclaredNames declared = DECLARED_NAMES.get(info.getTheClass());
            if (declared == null || declared.mayDeclare(name, accessors, onlyStatic)) {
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

    private static boolean isAccessor(String methodName) {
        for (String prefix : ACCESSOR_PREFIXES) {
            if (methodName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private record DeclaredNames(Set<String> staticNames, Set<String> instanceNames) {

        static DeclaredNames of(Class<?> type) {
            Set<String> staticNames = new HashSet<>();
            Set<String> instanceNames = new HashSet<>();
            for (Field field : type.getDeclaredFields()) {
                (Modifier.isStatic(field.getModifiers()) ? staticNames : instanceNames).add(field.getName());
            }
            for (Method method : type.getDeclaredMethods()) {
                if (isAccessor(method.getName())) {
                    (Modifier.isStatic(method.getModifiers()) ? staticNames : instanceNames).add(method.getName());
                }
            }
            return new DeclaredNames(Set.copyOf(staticNames), Set.copyOf(instanceNames));
        }

        boolean mayDeclare(String property, String[] accessors, boolean onlyStatic) {
            return contains(staticNames, property, accessors) || (!onlyStatic && contains(instanceNames, property, accessors));
        }

        private static boolean contains(Set<String> names, String property, String[] accessors) {
            if (names.contains(property)) {
                return true;
            }
            for (String accessor : accessors) {
                if (names.contains(accessor)) {
                    return true;
                }
            }
            return false;
        }
    }
}

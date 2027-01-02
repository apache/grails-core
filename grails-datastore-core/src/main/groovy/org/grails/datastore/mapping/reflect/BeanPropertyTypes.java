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
import java.net.URL;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.jspecify.annotations.Nullable;

import org.springframework.core.BridgeMethodResolver;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

/**
 * The JavaBeans properties of a class and their types, found as Spring's
 * {@link org.springframework.beans.BeanUtils#getPropertyDescriptors(Class)} finds them, without what
 * that costs for a domain class.
 *
 * <p>Spring also takes a public method without parameters for a property when its class declares a
 * field of the same name, and checks that with {@code Class.getDeclaredField}, which throws a
 * {@code NoSuchFieldException} for every such method that is not one: for a domain class, every
 * method of the GORM traits that takes no argument, such as {@code save()} or {@code validate()}.
 * Mapping the domain classes of a large application threw tens of thousands of them. This class
 * compares the method names with the names of the declared fields instead, and keeps only the name
 * and type of each property, which is what the mapping asks about.</p>
 *
 * <p>The properties are the same, in the same order, with the same types: a property read by a
 * getter, or an {@code is} getter returning {@code boolean}, has the type its getter returns, with the
 * type variables of the class's superclasses and interfaces resolved; a property only written has the
 * type of its setter's parameter, of the first setter when it has several; a static getter is not a
 * property, a static setter is; a read-only property of a type that is a {@code ClassLoader}, a
 * {@code ProtectionDomain} or, in a class that is not one, an {@code AutoCloseable} is left out. The
 * properties of the interfaces a class implements, default methods included, and a method named after
 * a field of the class that declares it, follow the rules Spring follows for them. Spring asks any
 * {@code BeanInfoFactory} registered in {@code META-INF/spring.factories} first; these are the
 * properties it finds when none is, as none is by default.</p>
 *
 * <p>The properties of a class are read once and kept with the class.</p>
 *
 * @since 10.0
 */
public final class BeanPropertyTypes {

    private static final ClassValue<Map<String, Class<?>>> PROPERTY_TYPES = new ClassValue<>() {
        @Override
        protected Map<String, Class<?>> computeValue(Class<?> type) {
            return Collections.unmodifiableMap(new Reader(type).read());
        }
    };

    private BeanPropertyTypes() {
    }

    /**
     * The properties of a class, by name, with their types.
     *
     * @param beanClass the class
     * @return the type of each property of the class, in the order Spring lists the properties
     */
    public static Map<String, Class<?>> of(Class<?> beanClass) {
        return PROPERTY_TYPES.get(beanClass);
    }

    /**
     * The type of a property of a class, found by name as
     * {@link org.springframework.beans.BeanUtils#getPropertyDescriptor(Class, String)} finds it: by the
     * name as given, then with its first letter in lower case, then in upper case.
     *
     * @param beanClass the class
     * @param propertyName the name of the property
     * @return the type of the property, or null when the class has no property of that name
     */
    public static @Nullable Class<?> getPropertyType(Class<?> beanClass, @Nullable String propertyName) {
        if (propertyName == null) {
            return null;
        }
        Map<String, Class<?>> properties = of(beanClass);
        Class<?> type = properties.get(propertyName);
        if (type == null && !propertyName.isEmpty()) {
            type = properties.get(StringUtils.uncapitalize(propertyName));
            if (type == null) {
                type = properties.get(StringUtils.capitalize(propertyName));
            }
        }
        return type;
    }

    /**
     * How many properties of a class could hold a value of the given type: those whose type is the
     * type or one of its supertypes, other than {@code Object}.
     *
     * @param beanClass the class
     * @param valueType the type of the value
     * @return the number of such properties
     */
    public static int countPropertiesAssignableFrom(Class<?> beanClass, Class<?> valueType) {
        int count = 0;
        for (Class<?> propertyType : of(beanClass).values()) {
            if (propertyType != Object.class && propertyType.isAssignableFrom(valueType)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Reads the properties of one class, in the three passes of Spring's {@code CachedIntrospectionResults}:
     * the properties of its public methods, those its interfaces add, and its plain accessors.
     */
    private static final class Reader {

        private final Class<?> beanClass;

        private final Map<String, Class<?>> types = new LinkedHashMap<>();

        private final Map<String, Method> readMethods = new HashMap<>();

        private final Set<String> readMethodNames = new HashSet<>();

        private final Map<Class<?>, Set<String>> declaredFieldNames = new HashMap<>();

        private Reader(Class<?> beanClass) {
            this.beanClass = beanClass;
        }

        private Map<String, Class<?>> read() {
            for (Map.Entry<String, Accessors> entry : basicProperties(this.beanClass).entrySet()) {
                String name = entry.getKey();
                Accessors accessors = entry.getValue();
                if (Class.class == this.beanClass && !("name".equals(name) ||
                        (name.endsWith("Name") && String.class == accessors.declaredType()))) {
                    continue;
                }
                if (URL.class == this.beanClass && "content".equals(name)) {
                    continue;
                }
                if (isInvalidReadOnlyPropertyType(accessors.declaredType(), this.beanClass) && accessors.writeMethod(this.beanClass) == null) {
                    continue;
                }
                Method readMethod = bridged(accessors.readMethod);
                Method writeMethod = readMethod == null ? bridged(accessors.writeMethod(this.beanClass)) : null;
                record(name, propertyType(this.beanClass, readMethod, writeMethod), readMethod);
            }
            for (Class<?> current = this.beanClass; current != null && current != Object.class; current = current.getSuperclass()) {
                readInterfaces(this.beanClass, current);
            }
            readPlainAccessors();
            return this.types;
        }

        private void readInterfaces(Class<?> resolvingClass, Class<?> current) {
            for (Class<?> ifc : current.getInterfaces()) {
                if (ClassUtils.isJavaLanguageInterface(ifc)) {
                    continue;
                }
                for (Map.Entry<String, Accessors> entry : basicProperties(ifc).entrySet()) {
                    String name = entry.getKey();
                    Accessors accessors = entry.getValue();
                    if (!this.types.containsKey(name) || (this.readMethods.get(name) == null && accessors.readMethod != null)) {
                        Method readMethod = bridged(accessors.readMethod);
                        Method writeMethod = bridged(accessors.writeMethod(ifc));
                        Class<?> type = propertyType(resolvingClass, readMethod, readMethod == null ? writeMethod : null);
                        if (isInvalidReadOnlyPropertyType(type, resolvingClass) && writeMethodToUse(resolvingClass, name, readMethod, writeMethod) == null) {
                            continue;
                        }
                        record(name, type, readMethod);
                    }
                }
                readInterfaces(ifc, ifc);
            }
        }

        private void readPlainAccessors() {
            for (Method method : this.beanClass.getMethods()) {
                String name = method.getName();
                if (!this.types.containsKey(name) && !this.readMethodNames.contains(name) && isPlainAccessor(method)) {
                    Method readMethod = bridged(method);
                    record(name, propertyType(this.beanClass, readMethod, null), readMethod);
                }
            }
        }

        private boolean isPlainAccessor(Method method) {
            Class<?> declaringClass = method.getDeclaringClass();
            if (Modifier.isStatic(method.getModifiers()) || declaringClass == Object.class || declaringClass == Class.class ||
                    method.getParameterCount() > 0 || method.getReturnType() == void.class ||
                    isInvalidReadOnlyPropertyType(method.getReturnType(), declaringClass)) {
                return false;
            }
            return this.declaredFieldNames.computeIfAbsent(declaringClass, Reader::fieldNames).contains(method.getName());
        }

        private void record(String name, Class<?> type, @Nullable Method readMethod) {
            this.types.put(name, type);
            this.readMethods.put(name, readMethod);
            if (readMethod != null) {
                this.readMethodNames.add(readMethod.getName());
            }
        }

        private static Set<String> fieldNames(Class<?> type) {
            Set<String> names = new HashSet<>();
            try {
                for (Field field : type.getDeclaredFields()) {
                    names.add(field.getName());
                }
            }
            catch (SecurityException ignored) {
                // a field that cannot be looked up is not a field of the same name
            }
            return names;
        }

        /**
         * The write method a property keeps when it has no setter of its own: a lone
         * {@code set<Name>} method of the class, which Spring falls back to for a getter whose
         * covariant return type hid the setter from the basic introspection. It only decides whether
         * a read-only property of a type Spring leaves out is kept, so it is looked for only then.
         */
        private static @Nullable Method writeMethodToUse(Class<?> resolvingClass, String name, @Nullable Method readMethod, @Nullable Method writeMethod) {
            if (writeMethod == null && readMethod != null) {
                Method candidate = ClassUtils.getMethodIfAvailable(resolvingClass, "set" + StringUtils.capitalize(name), (Class<?>[]) null);
                if (candidate != null && candidate.getParameterCount() == 1) {
                    return candidate;
                }
            }
            return writeMethod;
        }

        /**
         * The type of a property: what its getter returns, or else what its setter takes, with the
         * type variables of the class resolved. A type written without variables needs no resolving.
         */
        private static Class<?> propertyType(Class<?> resolvingClass, @Nullable Method readMethod, @Nullable Method writeMethod) {
            if (readMethod != null) {
                if (readMethod.getGenericReturnType() instanceof Class<?>) {
                    return readMethod.getReturnType();
                }
                return ResolvableType.forMethodReturnType(readMethod, resolvingClass).resolve(readMethod.getReturnType());
            }
            if (writeMethod == null) {
                throw new IllegalStateException("A property needs a read or a write method");
            }
            if (writeMethod.getGenericParameterTypes()[0] instanceof Class<?>) {
                return writeMethod.getParameterTypes()[0];
            }
            return new MethodParameter(writeMethod, 0).withContainingClass(resolvingClass).getParameterType();
        }

        private static @Nullable Method bridged(@Nullable Method method) {
            return method != null ? BridgeMethodResolver.findBridgedMethod(method) : null;
        }

        private static boolean isInvalidReadOnlyPropertyType(@Nullable Class<?> returnType, Class<?> beanClass) {
            return returnType != null && (ClassLoader.class.isAssignableFrom(returnType) ||
                    ProtectionDomain.class.isAssignableFrom(returnType) ||
                    (AutoCloseable.class.isAssignableFrom(returnType) && !AutoCloseable.class.isAssignableFrom(beanClass)));
        }

        /**
         * The properties of the public methods of a type, by name in alphabetical order: getters,
         * {@code is} getters returning {@code boolean} and setters, as Spring's basic introspection
         * finds them.
         */
        private static Map<String, Accessors> basicProperties(Class<?> type) {
            Map<String, Accessors> properties = new TreeMap<>();
            for (Method method : type.getMethods()) {
                String methodName = method.getName();
                boolean setter;
                int nameIndex;
                if (methodName.startsWith("set") && method.getParameterCount() == 1) {
                    setter = true;
                    nameIndex = 3;
                }
                else if (methodName.startsWith("get") && method.getParameterCount() == 0 &&
                        method.getReturnType() != void.class && !Modifier.isStatic(method.getModifiers())) {
                    setter = false;
                    nameIndex = 3;
                }
                else if (methodName.startsWith("is") && method.getParameterCount() == 0 &&
                        method.getReturnType() == boolean.class && !Modifier.isStatic(method.getModifiers())) {
                    setter = false;
                    nameIndex = 2;
                }
                else {
                    continue;
                }
                String propertyName = StringUtils.uncapitalizeAsProperty(methodName.substring(nameIndex));
                if (propertyName.isEmpty()) {
                    continue;
                }
                Accessors accessors = properties.get(propertyName);
                if (accessors == null) {
                    properties.put(propertyName, new Accessors(setter ? null : method, setter ? method : null));
                }
                else if (setter) {
                    accessors.writeMethods.add(method);
                }
                else if (accessors.readMethod == null || accessors.readMethod.getReturnType().isAssignableFrom(method.getReturnType())) {
                    accessors.readMethod = method;
                }
            }
            return properties;
        }
    }

    /**
     * The getter and setters found for one property name.
     */
    private static final class Accessors {

        private @Nullable Method readMethod;

        private final List<Method> writeMethods = new ArrayList<>(1);

        private Accessors(@Nullable Method readMethod, @Nullable Method writeMethod) {
            this.readMethod = readMethod;
            if (writeMethod != null) {
                this.writeMethods.add(writeMethod);
            }
        }

        /**
         * The type the property is declared with by its own methods, before type variables are
         * resolved: what Spring checks a read-only property's type against.
         */
        private @Nullable Class<?> declaredType() {
            return this.readMethod != null ? this.readMethod.getReturnType() : null;
        }

        /**
         * The setter of the property, chosen as Spring chooses it: its only setter, or the first of
         * several when it has no getter. With a getter and several setters, the one whose parameter
         * has the getter's type once the type variables of the class are resolved, or else the most
         * specific one the getter's type can be assigned from, or none.
         */
        private @Nullable Method writeMethod(Class<?> resolvingClass) {
            if (this.writeMethods.isEmpty()) {
                return null;
            }
            if (this.readMethod == null || this.writeMethods.size() == 1) {
                return this.writeMethods.get(0);
            }
            Class<?> resolvedReadType = ResolvableType.forMethodReturnType(this.readMethod, resolvingClass).toClass();
            Method chosen = null;
            for (Method method : this.writeMethods) {
                if (resolvedReadType.equals(ResolvableType.forMethodParameter(method, 0, resolvingClass).toClass())) {
                    return method;
                }
                Class<?> parameterType = method.getParameterTypes()[0];
                if (this.readMethod.getReturnType().isAssignableFrom(parameterType) &&
                        (chosen == null || chosen.getParameterTypes()[0].isAssignableFrom(parameterType))) {
                    chosen = method;
                }
            }
            return chosen;
        }
    }
}

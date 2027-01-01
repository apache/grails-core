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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collection;

import org.hibernate.InstantiationException;
import org.hibernate.PropertyAccessException;
import org.hibernate.bytecode.enhance.spi.LazyPropertyInitializer;
import org.hibernate.bytecode.spi.ReflectionOptimizer;
import org.hibernate.engine.spi.Managed;
import org.hibernate.property.access.spi.Getter;
import org.hibernate.property.access.spi.GetterMethodImpl;
import org.hibernate.property.access.spi.PropertyAccess;
import org.hibernate.property.access.spi.Setter;
import org.hibernate.property.access.spi.SetterFieldImpl;
import org.hibernate.property.access.spi.SetterMethodImpl;

import org.springframework.util.ClassUtils;

/**
 * Runs the classes Hibernate generates to instantiate an entity and to access its properties, and reports their
 * failures the way Hibernate reports them when it uses reflection.
 *
 * <p>The generated classes let every exception through as it was thrown, and Hibernate gives some of them a meaning:
 * {@code Session.find} takes an {@code EntityNotFoundException} from a setter as a row that does not exist.
 *
 * @since 10.0
 */
@SuppressWarnings("removal")
final class ExceptionTranslatingReflectionOptimizer implements ReflectionOptimizer {

    private final InstantiationOptimizer instantiationOptimizer;
    private final AccessOptimizer accessOptimizer;

    /**
     * @param type The class the optimizer was generated for
     * @param accesses The accesses it was generated from, in the same order, all with accessors of Hibernate's own
     * @param optimizer The generated optimizer
     */
    ExceptionTranslatingReflectionOptimizer(
            Class<?> type, Collection<PropertyAccess> accesses, ReflectionOptimizer optimizer) {
        InstantiationOptimizer instantiation = optimizer.getInstantiationOptimizer();
        this.instantiationOptimizer = instantiation == null ? null : new TranslatingInstantiation(type, instantiation);
        this.accessOptimizer = new TranslatingAccess(type, accesses, optimizer.getAccessOptimizer());
    }

    @Override
    public InstantiationOptimizer getInstantiationOptimizer() {
        return instantiationOptimizer;
    }

    @Override
    public AccessOptimizer getAccessOptimizer() {
        return accessOptimizer;
    }

    private static final class TranslatingInstantiation implements InstantiationOptimizer {

        private final Class<?> type;
        private final InstantiationOptimizer generated;

        private TranslatingInstantiation(Class<?> type, InstantiationOptimizer generated) {
            this.type = type;
            this.generated = generated;
        }

        @Override
        public Object newInstance() {
            try {
                return generated.newInstance();
            }
            catch (Throwable e) {
                // Reflection wraps whatever a constructor throws, an Error included, and Hibernate wraps that
                throw new InstantiationException("Could not instantiate entity", type, new InvocationTargetException(e));
            }
        }
    }

    /**
     * An {@link Error} is not caught, as Hibernate does not wrap one that an accessor throws either.
     */
    private static final class TranslatingAccess implements AccessOptimizer {

        private static final int NOT_FOUND = -1;

        private final Class<?> type;
        private final AccessOptimizer generated;
        private final Getter[] getters;
        private final Setter[] setters;
        // The type a value needs for the generated class to pass it to the setter, boxed for a primitive property, and
        // null for a property that has no setter to call
        private final Class<?>[] valueTypes;
        private final boolean[] primitives;
        // Whether the generated class leaves out the properties of an enhanced class that have not been fetched
        private final boolean skipsUnfetched;

        private TranslatingAccess(Class<?> type, Collection<PropertyAccess> accesses, AccessOptimizer generated) {
            this.type = type;
            this.generated = generated;
            this.getters = accesses.stream().map(PropertyAccess::getGetter).toArray(Getter[]::new);
            this.setters = accesses.stream().map(PropertyAccess::getSetter).toArray(Setter[]::new);
            this.valueTypes = new Class<?>[setters.length];
            this.primitives = new boolean[setters.length];
            for (int i = 0; i < setters.length; i++) {
                Class<?> propertyType = propertyType(setters[i]);
                if (propertyType != null) {
                    this.valueTypes[i] = ClassUtils.resolvePrimitiveIfNecessary(propertyType);
                    this.primitives[i] = propertyType.isPrimitive();
                }
            }
            this.skipsUnfetched = Managed.class.isAssignableFrom(type);
        }

        @Override
        public String[] getPropertyNames() {
            return generated.getPropertyNames();
        }

        @Override
        public Object[] getPropertyValues(Object object) {
            try {
                return generated.getPropertyValues(object);
            }
            catch (Exception e) {
                if (!type.isInstance(object)) {
                    return getReflectively(object);
                }
                throw accessorFailure(e, runningAccessor(e, getterNames()), false);
            }
        }

        /**
         * The generated class converts each value just before it calls the setter, and the exception of a failed
         * conversion cannot be told from one that a setter throws. It is therefore only called with values it can
         * convert, so that whatever it throws comes from a setter. Reflection reports the other values, or accepts
         * them, as an Integer for a property of type long.
         */
        @Override
        public void setPropertyValues(Object object, Object[] values) {
            if (!isConvertible(object, values)) {
                setReflectively(object, values);
                return;
            }
            try {
                generated.setPropertyValues(object, values);
            }
            catch (Exception e) {
                throw accessorFailure(e, runningAccessor(e, setterNames()), true);
            }
        }

        private Object[] getReflectively(Object object) {
            Object[] values = new Object[getters.length];
            for (int i = 0; i < getters.length; i++) {
                values[i] = getters[i].get(object);
            }
            return values;
        }

        private void setReflectively(Object object, Object[] values) {
            for (int i = 0; i < setters.length; i++) {
                if (!isSkipped(values[i])) {
                    setters[i].set(object, values[i]);
                }
            }
        }

        private boolean isSkipped(Object value) {
            return skipsUnfetched && value == LazyPropertyInitializer.UNFETCHED_PROPERTY;
        }

        /**
         * Runs for every loaded instance, so it must not allocate.
         */
        private boolean isConvertible(Object object, Object[] values) {
            if (!type.isInstance(object)) {
                return false;
            }
            for (int i = 0; i < valueTypes.length; i++) {
                Class<?> valueType = valueTypes[i];
                Object value = values[i];
                if (valueType == null || isSkipped(value)) {
                    continue;
                }
                if (value == null ? primitives[i] : !valueType.isInstance(value)) {
                    return false;
                }
            }
            return true;
        }

        private static Class<?> propertyType(Setter setter) {
            if (setter instanceof SetterMethodImpl) {
                Method method = setter.getMethod();
                return method.getParameterTypes()[0];
            }
            if (setter instanceof SetterFieldImpl fieldSetter) {
                Field field = fieldSetter.getField();
                return field.getType();
            }
            return null;
        }

        private String[] getterNames() {
            String[] names = new String[getters.length];
            for (int i = 0; i < names.length; i++) {
                names[i] = getters[i] instanceof GetterMethodImpl ? getters[i].getMethodName() : null;
            }
            return names;
        }

        private String[] setterNames() {
            String[] names = new String[setters.length];
            for (int i = 0; i < names.length; i++) {
                names[i] = setters[i] instanceof SetterMethodImpl ? setters[i].getMethodName() : null;
            }
            return names;
        }

        /**
         * Finds the accessor that was running when the exception was thrown. The generated class does not record it,
         * and calling the accessors again to find out would repeat their side effects, so the stack trace has to tell.
         *
         * @return The index of the property, or {@link #NOT_FOUND} if no accessor was running or the exception has no
         * stack trace
         */
        private int runningAccessor(Exception e, String[] accessorNames) {
            StackTraceElement[] thrown = e.getStackTrace();
            StackTraceElement[] current = new Throwable().getStackTrace();
            // Leave out the frames of the callers. The next frame of the generated class is then the one of this call,
            // also when the accessor loads other instances of the same class.
            int frame = thrown.length - 1;
            for (int i = current.length - 1; frame >= 0 && i >= 0 && thrown[frame].equals(current[i]); i--) {
                frame--;
            }
            String generatedName = generated.getClass().getName();
            while (frame >= 0 && !thrown[frame].getClassName().equals(generatedName)) {
                frame--;
            }
            if (frame <= 0) {
                return NOT_FOUND;
            }
            String called = thrown[frame - 1].getMethodName();
            for (int i = 0; i < accessorNames.length; i++) {
                String name = accessorNames[i];
                // An accessor that is not public in a superclass is called through a generated get_ or set_ method
                if (name != null && (called.equals(name) || called.equals("get_" + name) || called.equals("set_" + name))) {
                    return i;
                }
            }
            return NOT_FOUND;
        }

        private PropertyAccessException accessorFailure(Exception e, int index, boolean setter) {
            String property = index == NOT_FOUND ? "<unknown>" : generated.getPropertyNames()[index];
            return new PropertyAccessException(e, "Exception occurred inside", setter, type, property);
        }
    }
}

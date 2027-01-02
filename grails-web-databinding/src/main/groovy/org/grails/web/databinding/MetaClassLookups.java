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
package org.grails.web.databinding;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import groovy.lang.Closure;
import groovy.lang.ExpandoMetaClass;
import groovy.lang.GroovyObject;
import groovy.lang.GroovySystem;
import groovy.lang.MetaClass;
import groovy.lang.MetaClassImpl;
import groovy.lang.MetaMethod;
import groovy.lang.MetaProperty;
import groovy.lang.MutableMetaClass;
import groovy.transform.Generated;
import org.codehaus.groovy.reflection.CachedMethod;
import org.codehaus.groovy.reflection.ClassInfo;
import org.codehaus.groovy.runtime.GroovyCategorySupport;
import org.codehaus.groovy.runtime.metaclass.ClosureMetaMethod;
import org.codehaus.groovy.transform.trait.Traits;

/**
 * Reads a property or calls a method through the metaclass of a class, as {@link MetaClass#getProperty},
 * {@link MetaClass#invokeMethod} and their static forms do, without making the lookups whose only possible outcome is
 * a {@code MissingPropertyException} or a {@code MissingMethodException}.
 *
 * <p>A lookup is left out only where everything the metaclass would consult for it is known to have nothing of that
 * name: the metaclass of the class is a plain {@link MetaClassImpl} that knows no such property or method, no category
 * is in use on the calling thread, no metaclass changed at runtime on a class of the hierarchy (the one every Grails
 * application changes on {@code Object} to add the codec methods, for one) has a method or property of that name or a
 * closure that answers for any, and the class has no handler that answers a lookup it does not otherwise know: no
 * {@code get(String)} method, no {@code propertyMissing} or {@code methodMissing} method and no static form of them,
 * other than the handlers of a GORM entity where the caller needs a map, which those never answer with. Everywhere
 * else the lookup is made, exactly as the metaclass makes it, and a failure is reported as not found.</p>
 */
final class MetaClassLookups {

    /**
     * What a lookup answers where the metaclass finds nothing, or the lookup failed.
     */
    static final Object NOT_FOUND = new Object();

    private static final Object[] NO_ARGUMENTS = new Object[0];
    private static final String GORM_ENTITY = "org.grails.datastore.gorm.GormEntity";
    private static final String DYNAMIC_ATTRIBUTES = "org.grails.datastore.gorm.schemaless.DynamicAttributes";
    private static final String PROPERTY_MISSING = "propertyMissing";
    private static final String METHOD_MISSING = "methodMissing";
    private static final String STATIC_PROPERTY_MISSING = "$static_propertyMissing";
    private static final String STATIC_METHOD_MISSING = "$static_methodMissing";
    private static final String GENERIC_GETTER = "get";
    private static final String[] CLOSURE_HANDLERS = {
        "getProperty", "invokeMethod", PROPERTY_MISSING, METHOD_MISSING, STATIC_PROPERTY_MISSING, STATIC_METHOD_MISSING
    };

    private static final ClassValue<AtomicReference<Dispatch>> DISPATCH = new ClassValue<>() {
        @Override
        protected AtomicReference<Dispatch> computeValue(final Class<?> type) {
            return new AtomicReference<>();
        }
    };

    private MetaClassLookups() {
    }

    /**
     * Reads a property of an object through the metaclass of its class.
     *
     * @return the value, or {@link #NOT_FOUND}
     */
    static Object getProperty(final Object object, final String name) {
        return getProperty(object, name, false);
    }

    /**
     * Reads a property of an object through the metaclass of its class where only a map is of use to the caller.
     *
     * @return the value, or {@link #NOT_FOUND} where it is not found, or where it could not be a map
     */
    static Object getMapProperty(final Object object, final String name) {
        return getProperty(object, name, true);
    }

    /**
     * Calls a method of an object through the metaclass of its class.
     *
     * @param argumentTypes the types of the arguments
     * @return what the method returns, or {@link #NOT_FOUND}
     */
    static Object invokeMethod(final Object object, final String name, final Object[] arguments, final Class<?>... argumentTypes) {
        final Class<?> type = object.getClass();
        final MetaClass metaClass = metaClassOf(type);
        final Dispatch dispatch = dispatch(type, metaClass);
        if (dispatch != null && !dispatch.answersMissingMethod() && metaClass.respondsTo(object, name, argumentTypes).isEmpty() &&
                metaClass.hasProperty(object, name) == null && !hierarchyAnswers(type, name, false)) {
            return NOT_FOUND;
        }
        try {
            return metaClass.invokeMethod(object, name, arguments);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
    }

    /**
     * Reads a static property of a class through its metaclass, where only a map is of use to the caller.
     *
     * @return the value, or {@link #NOT_FOUND} where it is not found, or where it could not be a map
     */
    static Object getStaticMapProperty(final Class<?> type, final String name) {
        final MetaClass metaClass = metaClassOf(type);
        final Dispatch dispatch = dispatch(type, metaClass);
        if (dispatch != null && !dispatch.staticPropertyMissing && staticProperty(metaClass, type, name) == null &&
                !hierarchyAnswers(type, name, true)) {
            return NOT_FOUND;
        }
        try {
            return metaClass.getProperty(type, name);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
    }

    /**
     * Calls a static method without arguments of a class through its metaclass, where only a map is of use to the caller.
     * The metaclass also looks the method up on the superclasses and on the enclosing class, calls a closure a static
     * property of that name holds, and asks the class's {@code $static_propertyMissing} for one.
     *
     * @return what the method returns, or {@link #NOT_FOUND} where it is not found, or where it could not be a map
     */
    static Object invokeStaticMapMethod(final Class<?> type, final String name) {
        final MetaClass metaClass = metaClassOf(type);
        final Dispatch dispatch = dispatch(type, metaClass);
        if (dispatch != null && !dispatch.nested && !dispatch.staticMethodMissing && !dispatch.staticPropertyMissing &&
                metaClass.getStaticMetaMethod(name, NO_ARGUMENTS) == null && staticProperty(metaClass, type, name) == null &&
                !hierarchyAnswers(type, name, false) && !hierarchyAnswers(type, name, true)) {
            return NOT_FOUND;
        }
        try {
            return metaClass.invokeStaticMethod(type, name, NO_ARGUMENTS);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
    }

    /**
     * Whether a property of an object is one its class holds for all its instances: a static property that the
     * metaclass of the class, a plain one, reads.
     */
    static boolean isStaticProperty(final Object object, final String name) {
        final MetaClass metaClass = metaClassOf(object.getClass());
        if (dispatch(object.getClass(), metaClass) == null) {
            return false;
        }
        final MetaProperty property = metaClass.hasProperty(object, name);
        return property != null && Modifier.isStatic(property.getModifiers());
    }

    /**
     * Whether the static properties and methods of a class are read through a plain metaclass.
     */
    static boolean isPlain(final Class<?> type) {
        return dispatch(type, metaClassOf(type)) != null;
    }

    private static Object getProperty(final Object object, final String name, final boolean mapOnly) {
        final Class<?> type = object.getClass();
        final MetaClass metaClass = metaClassOf(type);
        final Dispatch dispatch = dispatch(type, metaClass);
        if (dispatch != null && !dispatch.answersMissingProperty(mapOnly) && metaClass.hasProperty(object, name) == null &&
                !hierarchyAnswers(type, name, true)) {
            return NOT_FOUND;
        }
        try {
            return metaClass.getProperty(object, name);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
    }

    private static MetaProperty staticProperty(final MetaClass metaClass, final Class<?> type, final String name) {
        final MetaProperty property = metaClass.hasProperty(type, name);
        return property != null && Modifier.isStatic(property.getModifiers()) ? property : null;
    }

    private static MetaClass metaClassOf(final Class<?> type) {
        return GroovySystem.getMetaClassRegistry().getMetaClass(type);
    }

    /**
     * What the metaclass of a class does with a lookup it does not otherwise know, or {@code null} where that cannot be
     * known and every lookup is made.
     */
    private static Dispatch dispatch(final Class<?> type, final MetaClass metaClass) {
        if (metaClass.getClass() != MetaClassImpl.class || GroovyCategorySupport.hasCategoryInCurrentThread()) {
            return null;
        }
        final AtomicReference<Dispatch> holder = DISPATCH.get(type);
        Dispatch dispatch = holder.get();
        if (dispatch == null || dispatch.metaClass.get() != metaClass) {
            dispatch = Dispatch.of(type, metaClass);
            holder.set(dispatch);
        }
        return dispatch;
    }

    /**
     * Whether a metaclass changed at runtime on a class of the hierarchy could answer for a name, where
     * {@link MetaClassImpl} looks for a property or a method it does not otherwise know: one that is not an
     * {@link ExpandoMetaClass}, or one that has a method or property of that name, or a closure that answers for any.
     *
     * @param property whether a property of the name, rather than a method, is looked for
     */
    private static boolean hierarchyAnswers(final Class<?> type, final String name, final boolean property) {
        for (ClassInfo info : ClassInfo.getClassInfo(type).getCachedClass().getHierarchy()) {
            final MetaClass strong = info.getStrongMetaClass();
            if (strong instanceof MutableMetaClass && ((MutableMetaClass) strong).isModified() &&
                    (!(strong instanceof ExpandoMetaClass) || expandoAnswers(strong, name, property))) {
                return true;
            }
        }
        return false;
    }

    private static boolean expandoAnswers(final MetaClass metaClass, final String name, final boolean property) {
        if (hasMethod(metaClass, name)) {
            return true;
        }
        if (property) {
            final String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            if (metaClass.getMetaProperty(name) != null || hasMethod(metaClass, "get" + suffix) || hasMethod(metaClass, "is" + suffix)) {
                return true;
            }
        }
        for (String handler : CLOSURE_HANDLERS) {
            for (MetaMethod method : metaClass.respondsTo(null, handler)) {
                if (method instanceof ClosureMetaMethod) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasMethod(final MetaClass metaClass, final String name) {
        final List<MetaMethod> methods = metaClass.respondsTo(null, name);
        for (MetaMethod method : methods) {
            if (method != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * The handlers of lookups a class does not otherwise know, read from its metaclass once.
     */
    private static final class Dispatch {

        private final WeakReference<MetaClass> metaClass;
        private final boolean readsItself;
        private final boolean nested;
        private final boolean genericGetter;
        private final boolean propertyMissing;
        private final boolean gormPropertyMissing;
        private final boolean methodMissing;
        private final boolean staticPropertyMissing;
        private final boolean staticMethodMissing;

        private Dispatch(final MetaClass metaClass, final boolean readsItself, final boolean nested, final boolean genericGetter,
                final boolean propertyMissing, final boolean gormPropertyMissing, final boolean methodMissing,
                final boolean staticPropertyMissing, final boolean staticMethodMissing) {
            this.metaClass = new WeakReference<>(metaClass);
            this.readsItself = readsItself;
            this.nested = nested;
            this.genericGetter = genericGetter;
            this.propertyMissing = propertyMissing;
            this.gormPropertyMissing = gormPropertyMissing;
            this.methodMissing = methodMissing;
            this.staticPropertyMissing = staticPropertyMissing;
            this.staticMethodMissing = staticMethodMissing;
        }

        private static Dispatch of(final Class<?> type, final MetaClass metaClass) {
            final boolean gormEntity = isAssignableTo(type, GORM_ENTITY);
            final boolean dynamicAttributes = isAssignableTo(type, DYNAMIC_ATTRIBUTES);
            boolean genericGetter = false;
            boolean propertyMissing = false;
            boolean gormPropertyMissing = false;
            boolean methodMissing = false;
            boolean staticPropertyMissing = false;
            boolean staticMethodMissing = false;
            for (MetaMethod method : metaClass.getMethods()) {
                final int parameterCount = method.getParameterTypes().length;
                switch (method.getName()) {
                    case GENERIC_GETTER:
                        genericGetter |= !method.isStatic() && parameterCount == 1 &&
                                method.getParameterTypes()[0].getTheClass().isAssignableFrom(String.class);
                        break;
                    case PROPERTY_MISSING:
                        if (!method.isStatic() && parameterCount == 1) {
                            if (gormEntity && !dynamicAttributes && isTraitBridge(method, GORM_ENTITY)) {
                                gormPropertyMissing = true;
                            } else {
                                propertyMissing = true;
                            }
                        }
                        break;
                    case METHOD_MISSING:
                        methodMissing |= !method.isStatic() && parameterCount == 2;
                        break;
                    case STATIC_PROPERTY_MISSING:
                        staticPropertyMissing |= method.isStatic() && parameterCount == 1 && !(gormEntity && isGenerated(method));
                        break;
                    case STATIC_METHOD_MISSING:
                        staticMethodMissing |= method.isStatic() && parameterCount == 2 && !(gormEntity && isGenerated(method));
                        break;
                    default:
                        break;
                }
            }
            final boolean readsItself = Map.class.isAssignableFrom(type) || Closure.class.isAssignableFrom(type);
            final boolean nested = type.getEnclosingClass() != null && GroovyObject.class.isAssignableFrom(type);
            return new Dispatch(metaClass, readsItself, nested, genericGetter, propertyMissing, gormPropertyMissing,
                    methodMissing, staticPropertyMissing, staticMethodMissing);
        }

        /**
         * Whether a property the metaclass does not know may still be answered: by a map or a closure, which read
         * themselves, by a {@code get(String)} method, or by a {@code propertyMissing} method, where a GORM entity's
         * answers only with the API of a data source or with a missing property exception, which is never a map.
         */
        private boolean answersMissingProperty(final boolean mapOnly) {
            return readsItself || genericGetter || propertyMissing || (gormPropertyMissing && !mapOnly);
        }

        /**
         * Whether a method the metaclass does not know may still be called: on a map or a closure, through a
         * {@code get(String)} method that answers with a closure, or through a {@code methodMissing} method.
         */
        private boolean answersMissingMethod() {
            return readsItself || genericGetter || methodMissing;
        }

        private static boolean isTraitBridge(final MetaMethod method, final String traitName) {
            if (!(method instanceof CachedMethod)) {
                return false;
            }
            final Method reflected = ((CachedMethod) method).getCachedMethod();
            final Traits.TraitBridge bridge = reflected.getAnnotation(Traits.TraitBridge.class);
            return bridge != null && traitName.equals(bridge.traitClass().getName());
        }

        private static boolean isGenerated(final MetaMethod method) {
            return method instanceof CachedMethod && ((CachedMethod) method).getCachedMethod().isAnnotationPresent(Generated.class);
        }

        private static boolean isAssignableTo(final Class<?> type, final String typeName) {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                if (typeName.equals(current.getName()) || implementsInterface(current.getInterfaces(), typeName)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean implementsInterface(final Class<?>[] interfaces, final String typeName) {
            for (Class<?> candidate : interfaces) {
                if (typeName.equals(candidate.getName()) || implementsInterface(candidate.getInterfaces(), typeName)) {
                    return true;
                }
            }
            return false;
        }
    }
}

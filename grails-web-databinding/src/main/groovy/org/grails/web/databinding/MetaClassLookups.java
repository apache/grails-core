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
import org.codehaus.groovy.reflection.ClassInfo;
import org.codehaus.groovy.runtime.GroovyCategorySupport;
import org.codehaus.groovy.runtime.metaclass.ClosureMetaMethod;

/**
 * Reads a property or calls a method through the metaclass of a class, as {@link MetaClass#getProperty},
 * {@link MetaClass#invokeMethod} and their static forms do, without the exceptions of the lookups that find nothing.
 *
 * <p>Where a class's constraints are looked up, only what the class declares is read: a property or a method of its
 * metaclass, one a metaclass changed at runtime on its hierarchy adds, or one a category in use adds. What a handler of
 * lookups the class does not otherwise know answers, such as {@code propertyMissing}, {@code methodMissing}, a
 * {@code get(String)} method or the dynamic attributes of a GORM entity, and the entries of a map, are data rather than
 * declarations, so they are never read as the class's constraints.</p>
 *
 * <p>Where a constraint itself is asked for its {@code bindable} value, the value is read as its metaclass reads it,
 * and a lookup is left out only where everything the metaclass would consult for it is known to have nothing of that
 * name: the metaclass of the class is a plain {@link MetaClassImpl} that knows no such property or method, no category
 * is in use on the calling thread, no metaclass changed at runtime on a class of the hierarchy (the one every Grails
 * application changes on {@code Object} to add the codec methods, for one) has a method or property of that name or a
 * closure that answers for any, and the class has no handler that answers a lookup it does not otherwise know.
 * Everywhere else the lookup is made, exactly as the metaclass makes it, and a failure is reported as not found.</p>
 */
final class MetaClassLookups {

    /**
     * What a lookup answers where the metaclass finds nothing, or the lookup failed.
     */
    static final Object NOT_FOUND = new Object();

    private static final Object[] NO_ARGUMENTS = new Object[0];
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
        final Class<?> type = object.getClass();
        final MetaClass metaClass = metaClassOf(type);
        final Dispatch dispatch = dispatch(type, metaClass);
        if (dispatch != null && !dispatch.answersMissingProperty() && metaClass.hasProperty(object, name) == null &&
                !hierarchyAnswers(type, name, true)) {
            return NOT_FOUND;
        }
        try {
            return metaClass.getProperty(object, name);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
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
     * Reads a property an object's class declares, or {@link #NOT_FOUND} where it declares none of that name, or where
     * the object is a map or a closure, whose properties are its own data.
     */
    static Object getDeclaredProperty(final Object object, final String name) {
        final Class<?> type = object.getClass();
        if (readsItself(type)) {
            return NOT_FOUND;
        }
        final MetaClass metaClass = metaClassOf(type);
        if (metaClass.hasProperty(object, name) == null && !hierarchyDeclares(type, name, true) && !categoryDeclares(getterOf(name))) {
            return NOT_FOUND;
        }
        try {
            return metaClass.getProperty(object, name);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
    }

    /**
     * Calls a method without arguments an object's class declares, or answers {@link #NOT_FOUND} where it declares none
     * of that name, or where the object is a map or a closure.
     */
    static Object invokeDeclaredMethod(final Object object, final String name) {
        final Class<?> type = object.getClass();
        if (readsItself(type)) {
            return NOT_FOUND;
        }
        final MetaClass metaClass = metaClassOf(type);
        if (metaClass.respondsTo(object, name, NO_ARGUMENTS).isEmpty() && !hierarchyDeclares(type, name, false) && !categoryDeclares(name)) {
            return NOT_FOUND;
        }
        try {
            return metaClass.invokeMethod(object, name, NO_ARGUMENTS);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
    }

    /**
     * Reads a static property a class declares, or answers {@link #NOT_FOUND} where it declares none of that name.
     */
    static Object getDeclaredStaticProperty(final Class<?> type, final String name) {
        final MetaClass metaClass = metaClassOf(type);
        if (staticProperty(metaClass, type, name) == null && !hierarchyDeclares(type, name, true) && !categoryDeclares(getterOf(name))) {
            return NOT_FOUND;
        }
        try {
            return metaClass.getProperty(type, name);
        } catch (Exception ignored) {
            return NOT_FOUND;
        }
    }

    /**
     * Calls a static method without arguments a class declares, or one the class it is nested in declares, as the
     * metaclass finds it, or answers {@link #NOT_FOUND} where none is declared.
     */
    static Object invokeDeclaredStaticMethod(final Class<?> type, final String name) {
        final MetaClass metaClass = metaClassOf(type);
        if (metaClass.getStaticMetaMethod(name, NO_ARGUMENTS) == null && staticProperty(metaClass, type, name) == null &&
                !hierarchyDeclares(type, name, false) && !categoryDeclares(name) && !enclosingDeclares(type, name)) {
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

    private static boolean readsItself(final Class<?> type) {
        return Map.class.isAssignableFrom(type) || Closure.class.isAssignableFrom(type);
    }

    private static String getterOf(final String propertyName) {
        return "get" + Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
    }

    /**
     * Whether a category in use on the calling thread adds a method of that name.
     */
    private static boolean categoryDeclares(final String methodName) {
        return GroovyCategorySupport.hasCategoryInCurrentThread() && GroovyCategorySupport.getCategoryMethods(methodName) != null;
    }

    /**
     * Whether a class a Groovy class is nested in declares a static method of that name, which the metaclass of the
     * nested class calls when the nested class declares none.
     */
    private static boolean enclosingDeclares(final Class<?> type, final String name) {
        if (!GroovyObject.class.isAssignableFrom(type)) {
            return false;
        }
        for (Class<?> enclosing = type.getEnclosingClass(); enclosing != null; enclosing = enclosing.getEnclosingClass()) {
            if (metaClassOf(enclosing).getStaticMetaMethod(name, NO_ARGUMENTS) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a metaclass changed at runtime on a class of the hierarchy declares a method, or a property, of that name,
     * which {@link MetaClassImpl} reads when the class's own metaclass does not know it.
     */
    private static boolean hierarchyDeclares(final Class<?> type, final String name, final boolean property) {
        for (ClassInfo info : ClassInfo.getClassInfo(type).getCachedClass().getHierarchy()) {
            final MetaClass strong = info.getStrongMetaClass();
            if (strong instanceof MutableMetaClass && ((MutableMetaClass) strong).isModified() &&
                    (hasMethod(strong, name) || property && (strong.getMetaProperty(name) != null || hasMethod(strong, getterOf(name))))) {
                return true;
            }
        }
        return false;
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
        private final boolean genericGetter;
        private final boolean propertyMissing;
        private final boolean methodMissing;

        private Dispatch(final MetaClass metaClass, final boolean readsItself, final boolean genericGetter,
                final boolean propertyMissing, final boolean methodMissing) {
            this.metaClass = new WeakReference<>(metaClass);
            this.readsItself = readsItself;
            this.genericGetter = genericGetter;
            this.propertyMissing = propertyMissing;
            this.methodMissing = methodMissing;
        }

        private static Dispatch of(final Class<?> type, final MetaClass metaClass) {
            boolean genericGetter = false;
            boolean propertyMissing = false;
            boolean methodMissing = false;
            for (MetaMethod method : metaClass.getMethods()) {
                final int parameterCount = method.getParameterTypes().length;
                switch (method.getName()) {
                    case GENERIC_GETTER:
                        genericGetter |= !method.isStatic() && parameterCount == 1 &&
                                method.getParameterTypes()[0].getTheClass().isAssignableFrom(String.class);
                        break;
                    case PROPERTY_MISSING:
                        propertyMissing |= !method.isStatic() && parameterCount == 1;
                        break;
                    case METHOD_MISSING:
                        methodMissing |= !method.isStatic() && parameterCount == 2;
                        break;
                    default:
                        break;
                }
            }
            return new Dispatch(metaClass, readsItself(type), genericGetter, propertyMissing, methodMissing);
        }

        /**
         * Whether a property the metaclass does not know may still be answered: by a map or a closure, which read
         * themselves, by a {@code get(String)} method, or by a {@code propertyMissing} method.
         */
        private boolean answersMissingProperty() {
            return readsItself || genericGetter || propertyMissing;
        }

        /**
         * Whether a method the metaclass does not know may still be called: on a map or a closure, through a
         * {@code get(String)} method that answers with a closure, or through a {@code methodMissing} method.
         */
        private boolean answersMissingMethod() {
            return readsItself || genericGetter || methodMissing;
        }
    }
}

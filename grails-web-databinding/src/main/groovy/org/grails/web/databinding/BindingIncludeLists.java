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

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.codehaus.groovy.transform.trait.Traits;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grails.config.Settings;
import grails.core.GrailsApplication;
import grails.util.Environment;
import grails.util.Holders;
import org.grails.config.NavigableMap;

/**
 * The properties data binding binds on a type: the include list Grails generates for a domain class
 * or a command object, and under {@code grails.databinding.denyByDefault} the properties constrained
 * {@code bindable: true}. Everything it is read from belongs to the class, so it is read from the
 * class, without an instance, and kept for each class.
 *
 * <p>Internal to Grails: {@code grails.web.databinding.DataBindingUtils} binds with it, and other
 * Grails modules read it through it.</p>
 *
 * @since 8.0
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class BindingIncludeLists {

    private static final Logger LOG = LoggerFactory.getLogger(BindingIncludeLists.class);
    private static final List NO_BINDING_INCLUDE_LIST = new NoBindingIncludeList();
    private static final Map<Class, List> CLASS_TO_BINDING_INCLUDE_LIST = new ConcurrentHashMap<>();
    private static final Map<Class, List> CLASS_TO_LEGACY_BINDING_INCLUDE_LIST = new ConcurrentHashMap<>();
    private static final String CONSTRAINTS_MAP_ACCESSOR = "getConstraintsMap";
    private static final String VALIDATEABLE_TRAIT = "grails.validation.Validateable";
    // Asked on every bind, so it is answered once for each class; a ClassValue does not keep a reloaded class reachable.
    private static final ClassValue<Boolean> INHERITS_CONSTRAINTS_MAP = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            try {
                final Method accessor = publicAccessor(type);
                if (accessor == null) {
                    return false;
                }
                // Only the static accessor Validateable adds answers for the class implementing it. An instance
                // getter a superclass declares answers for the instance, so its map is the one to bind with.
                final Traits.TraitBridge traitBridge = accessor.getAnnotation(Traits.TraitBridge.class);
                return accessor.getDeclaringClass() != type && Modifier.isStatic(accessor.getModifiers()) &&
                        traitBridge != null && VALIDATEABLE_TRAIT.equals(traitBridge.traitClass().getName());
            } catch (SecurityException ignored) {
                return false;
            }
        }
    };

    /**
     * The public {@code getConstraintsMap()} a class declares or inherits from a superclass, as
     * {@link Class#getMethod} finds it, without the exception it throws where there is none. One an interface declares
     * is never static, so it is not looked for.
     */
    private static Method publicAccessor(final Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            Method found = null;
            for (Method method : current.getDeclaredMethods()) {
                if (CONSTRAINTS_MAP_ACCESSOR.equals(method.getName()) && method.getParameterCount() == 0 &&
                        Modifier.isPublic(method.getModifiers()) && (found == null || found.isBridge())) {
                    found = method;
                }
            }
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static final class NoBindingIncludeList extends ArrayList {
    }

    /**
     * An include list that holds what Grails generated, which binding treats as the complete list of
     * what may be bound.
     */
    private static final class GeneratedBindingIncludeList extends ArrayList {
        private GeneratedBindingIncludeList(final Collection values) {
            super(values);
        }
    }

    private BindingIncludeLists() {
    }

    /**
     * The include list data binding binds a type with.
     *
     * @param type the type bound
     * @param denyByDefault whether {@code grails.databinding.denyByDefault} is enabled
     * @return the names, patterns included, of the properties bound, or {@code null} where binding
     * the type is not restricted
     */
    public static List forType(final Class type, final boolean denyByDefault) {
        final Map<Class, List> includeListCache = denyByDefault ?
                CLASS_TO_BINDING_INCLUDE_LIST : CLASS_TO_LEGACY_BINDING_INCLUDE_LIST;
        List includeList = null;
        try {
            if (includeListCache.containsKey(type)) {
                includeList = includeListCache.get(type);
                if (includeList == NO_BINDING_INCLUDE_LIST) {
                    includeList = null;
                }
            } else {
                // Resolve the runtime-derived bindable names only on a cache miss - this walks the
                // target's constraints and would otherwise run on every bind of a cached class.
                final List runtimeBindableNames = denyByDefault ? runtimeBindablePropertyNames(type) : null;
                includeList = runtimeBindableNames;
                // The fields are public and static, so they are found on the type or on the nearest superclass
                // that has them. Since every class that extends one with include lists gets its own, a type
                // without them whose superclass has them is a proxy of some kind, or was compiled without the
                // data binding library; the superclass's lists are the safe choice for either.
                final Field legacyWhiteListField = getPublicField(type, DefaultASTDatabindingHelper.LEGACY_DATABINDING_WHITELIST);
                final Field defaultWhiteListField = denyByDefault ?
                        getPairedField(type, DefaultASTDatabindingHelper.DEFAULT_DATABINDING_WHITELIST,
                                DefaultASTDatabindingHelper.LEGACY_DATABINDING_WHITELIST) :
                        getPublicField(type, DefaultASTDatabindingHelper.DEFAULT_DATABINDING_WHITELIST);
                if (!denyByDefault) {
                    includeList = getStaticListFieldValue(legacyWhiteListField);
                    if (includeList == null) {
                        includeList = getStaticListFieldValue(defaultWhiteListField);
                    }
                } else if (defaultWhiteListField != null) {
                    final List generatedIncludeList = getStaticListFieldValue(defaultWhiteListField);
                    final Collection combinedIncludeList = new LinkedHashSet();
                    if (generatedIncludeList != null) {
                        combinedIncludeList.addAll(generatedIncludeList);
                    }
                    if (runtimeBindableNames != null) {
                        combinedIncludeList.addAll(runtimeBindableNames);
                    }
                    includeList = new ArrayList(combinedIncludeList);
                }
                if (denyByDefault) {
                    includeList = asGenerated(includeList);
                }
                if (!Environment.getCurrent().isReloadEnabled()) {
                    includeListCache.put(type, includeList == null ? NO_BINDING_INCLUDE_LIST : includeList);
                }
            }
        } catch (IllegalAccessException e) {
            // nothing is bound, and the caller sees why
            throw new IllegalStateException("The data binding include list of [" + type.getName() + "] could not be read", e);
        }
        if (denyByDefault) {
            includeList = asGenerated(includeList);
        }
        return includeList;
    }

    /**
     * The properties a type constrains {@code bindable: true}, or none where its {@code constraints} blocks fail to run:
     * the include list then holds only what Grails generated, and the bind of the type fails on what it cannot know.
     */
    private static List runtimeBindablePropertyNames(final Class type) {
        try {
            return bindablePropertyNames(type);
        } catch (IllegalStateException e) {
            LOG.debug("No property of [{}] is bound for being constrained bindable: true", type.getName(), e);
            return Collections.emptyList();
        }
    }

    /**
     * Whether a type declares an include list of its own, as every class Grails gives one does.
     */
    public static boolean declaresIncludeList(final Class type) {
        return getPublicDeclaredField(type, DefaultASTDatabindingHelper.DEFAULT_DATABINDING_WHITELIST) != null ||
                getPublicDeclaredField(type, DefaultASTDatabindingHelper.LEGACY_DATABINDING_WHITELIST) != null;
    }

    /**
     * The names of the properties data binding binds on a type, as the application is configured
     * to bind, without the patterns binding matches nested properties with.
     *
     * @return the names, or {@code null} where binding the type is not restricted
     */
    public static List<String> propertyNames(final Class type) {
        final List includeList = forType(type, isDenyByDefaultEnabled());
        if (includeList == null) {
            return null;
        }
        final List<String> names = new ArrayList<>();
        for (Object name : includeList) {
            if (name != null && !DefaultASTDatabindingHelper.NO_BINDABLE_PROPERTIES.equals(name)) {
                names.add(name.toString());
            }
        }
        return Collections.unmodifiableList(names);
    }

    /**
     * Whether {@code grails.databinding.denyByDefault} is enabled in the running application.
     */
    public static boolean isDenyByDefaultEnabled() {
        GrailsApplication application = Holders.findApplication();
        if (application != null) {
            return resolveDenyByDefault(
                    application.getConfig().getProperty(Settings.DATABINDING_DENY_BY_DEFAULT, Object.class, null));
        }
        return resolveDenyByDefault(Holders.getFlatConfig().get(Settings.DATABINDING_DENY_BY_DEFAULT));
    }

    /**
     * Resolves the configured value of {@code grails.databinding.denyByDefault} against the permissive default.
     * <p>
     * The raw value must be resolved here rather than through a typed {@code Boolean} config lookup:
     * a config value that converts to {@code Boolean.FALSE} is discarded in favour of the supplied
     * default, which would silently ignore an explicit value from
     * any string-valued source such as a properties file, a system property or an environment variable.
     * <p>
     * A navigable config answers an absent key with a placeholder object rather than {@code null}, so
     * only a genuinely absent key may fall back to the permissive default. Any other unrecognised value
     * fails closed, because this switch governs mass-assignment protection.
     *
     * @param value the raw configured value, which may be {@code null} or an absent-key placeholder
     * @return true when secure deny-by-default binding applies
     */
    public static boolean resolveDenyByDefault(final Object value) {
        if (value == null || value instanceof NavigableMap.NullSafeNavigator) {
            return false;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof CharSequence) {
            final String configuredValue = value.toString().trim();
            if ("true".equalsIgnoreCase(configuredValue)) {
                return true;
            }
            if ("false".equalsIgnoreCase(configuredValue)) {
                return false;
            }
        }
        LOG.warn("Unrecognised value [{}] for configuration property [{}]; secure data binding will be enabled.",
                value, Settings.DATABINDING_DENY_BY_DEFAULT);
        return true;
    }

    /**
     * Forgets the include lists and the {@code bindable} constraints read, so they are read again, as when the
     * classes are reloaded.
     */
    public static void clearCaches() {
        CLASS_TO_BINDING_INCLUDE_LIST.clear();
        CLASS_TO_LEGACY_BINDING_INCLUDE_LIST.clear();
        BindableConstraints.clearCaches();
    }

    public static List asGenerated(final List includeList) {
        if (includeList instanceof GeneratedBindingIncludeList) {
            return includeList;
        }
        final Collection values = includeList == null || includeList.isEmpty() ?
                Collections.singletonList(DefaultASTDatabindingHelper.NO_BINDABLE_PROPERTIES) : includeList;
        return new GeneratedBindingIncludeList(values);
    }

    public static boolean isGenerated(final List includeList) {
        return includeList instanceof GeneratedBindingIncludeList;
    }

    /**
     * The properties a type constrains {@code bindable: true}.
     */
    public static List bindablePropertyNames(final Class type) {
        return new ArrayList(BindableConstraints.of(type).getBindablePropertyNames());
    }

    /**
     * The properties a type constrains {@code bindable: false}, which binding never binds without an
     * explicit include list naming them.
     */
    public static List<String> unbindablePropertyNames(final Class type) {
        final List<String> names = new ArrayList<>();
        for (Object name : BindableConstraints.of(type).getUnbindablePropertyNames()) {
            names.add(name.toString());
        }
        return Collections.unmodifiableList(names);
    }

    public static List propertyNamesWithBindableValue(final Map constrainedProperties, final Boolean bindableValue) {
        if (constrainedProperties == null || constrainedProperties.isEmpty()) {
            return Collections.emptyList();
        }
        final List propertyNames = new ArrayList();
        for (Object entryObject : constrainedProperties.entrySet()) {
            Map.Entry entry = (Map.Entry) entryObject;
            if (bindableValue.equals(bindableConstraintValue(entry.getValue()))) {
                String propertyName = String.valueOf(entry.getKey());
                propertyNames.add(propertyName);
                if (Boolean.TRUE.equals(bindableValue) && !isSimpleType(constrainedPropertyType(entry.getValue()))) {
                    propertyNames.add(propertyName + "_*");
                    propertyNames.add(propertyName + ".*");
                }
            }
        }
        return propertyNames;
    }

    /**
     * The constraints a type declares: through the {@code constraintsMap} a validateable type and a
     * domain class have, or else evaluated from the class. A subclass that inherits
     * {@code getConstraintsMap()} instead of implementing {@code Validateable} itself would answer with
     * its superclass's constraints alone, so its own are evaluated, with those it inherits.
     */
    public static Map constrainedProperties(final Class type) {
        if (inheritsConstraintsMap(type)) {
            final Map constrainedProperties = evaluateConstrainedProperties(type);
            if (!constrainedProperties.isEmpty()) {
                return constrainedProperties;
            }
        }
        final Object constraintsMap = MetaClassLookups.invokeDeclaredStaticMethod(type, CONSTRAINTS_MAP_ACCESSOR);
        if (constraintsMap instanceof Map) {
            return (Map) constraintsMap;
        }
        final Object constraints = MetaClassLookups.getDeclaredStaticProperty(type, "constraints");
        if (constraints instanceof Map) {
            return (Map) constraints;
        }
        return evaluateConstrainedProperties(type);
    }

    /**
     * Whether a type inherits the static {@code getConstraintsMap()} that {@code Validateable} adds to a
     * superclass, and so answers with the constraints of that superclass rather than its own. A
     * {@code getConstraintsMap()} instance getter a superclass declares is not inherited in this sense: it
     * answers for the instance it is called on.
     */
    public static boolean inheritsConstraintsMap(final Class type) {
        return INHERITS_CONSTRAINTS_MAP.get(type);
    }

    /**
     * The constraints the validation support evaluates for a type, with every {@code bindable} constraint its
     * {@code constraints} blocks declare, or none where the validation support is not on the class path.
     *
     * @throws IllegalStateException where the {@code constraints} blocks of the type fail to run, so that what they
     * declare {@code bindable: false} is not known: binding then binds nothing of the type rather than all of it
     */
    public static Map evaluateConstrainedProperties(final Class type) {
        final Method evaluation = ConstrainedPropertiesEvaluation.METHOD;
        if (evaluation == null) {
            return Collections.emptyMap();
        }
        final Object constrainedProperties;
        try {
            constrainedProperties = evaluation.invoke(null, type);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("The constraints of [" + type.getName() + "] could not be evaluated, so the " +
                    "properties they declare bindable: false are not known: " + e.getCause().getMessage(), e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("The constraints of [" + type.getName() + "] could not be evaluated", e);
        }
        return constrainedProperties instanceof Map ? (Map) constrainedProperties : Collections.emptyMap();
    }

    /**
     * The value of the {@code bindable} constraint of a constrained property: what its
     * {@code getMetaConstraintValue("bindable")} answers, else the {@code bindable} entry of its {@code metaConstraints},
     * else the value of the constrained {@code property} it delegates to.
     */
    public static Object bindableConstraintValue(final Object constrainedProperty) {
        final Object value = MetaClassLookups.invokeMethod(constrainedProperty, "getMetaConstraintValue",
                new Object[] { DefaultASTDatabindingHelper.BINDABLE_CONSTRAINT_NAME }, String.class);
        if (value != MetaClassLookups.NOT_FOUND && value != null) {
            return value;
        }
        final Object metaConstraints = MetaClassLookups.getProperty(constrainedProperty, "metaConstraints");
        if (metaConstraints instanceof Map) {
            return ((Map) metaConstraints).get(DefaultASTDatabindingHelper.BINDABLE_CONSTRAINT_NAME);
        }
        final Object delegate = MetaClassLookups.getProperty(constrainedProperty, "property");
        if (delegate != MetaClassLookups.NOT_FOUND && delegate != null && delegate != constrainedProperty) {
            return bindableConstraintValue(delegate);
        }
        return null;
    }

    private static Class constrainedPropertyType(final Object constrainedProperty) {
        final Object propertyType = MetaClassLookups.invokeMethod(constrainedProperty, "getPropertyType", new Object[0]);
        return propertyType instanceof Class ? (Class) propertyType : null;
    }

    private static boolean isSimpleType(final Class propertyType) {
        return propertyType != null && (propertyType.isPrimitive() || String.class.equals(propertyType) ||
                Boolean.class.equals(propertyType) || Character.class.equals(propertyType) || Number.class.isAssignableFrom(propertyType) ||
                BigInteger.class.equals(propertyType) || BigDecimal.class.equals(propertyType) || URL.class.equals(propertyType));
    }

    private static Field getPairedField(final Class objectClass, final String fieldName, final String pairedFieldName) {
        Class currentClass = objectClass;
        while (currentClass != null) {
            final Field field = getPublicDeclaredField(currentClass, fieldName);
            final Field pairedField = getPublicDeclaredField(currentClass, pairedFieldName);
            if (field != null && pairedField != null) {
                return field;
            }
            currentClass = currentClass.getSuperclass();
        }
        return null;
    }

    /** A public field of the class or of the nearest superclass that declares it. */
    private static Field getPublicField(final Class objectClass, final String fieldName) {
        try {
            return objectClass.getField(fieldName);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Field getPublicDeclaredField(final Class objectClass, final String fieldName) {
        try {
            final Field field = objectClass.getDeclaredField(fieldName);
            return Modifier.isPublic(field.getModifiers()) ? field : null;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    /**
     * The evaluation of the validation support, looked up once: it is found where the validation support is on the
     * class path, as it is in a Grails application.
     */
    private static final class ConstrainedPropertiesEvaluation {

        private static final Method METHOD = find();

        private static Method find() {
            try {
                return Class.forName("org.grails.web.plugins.support.ValidationSupport", true, BindingIncludeLists.class.getClassLoader())
                        .getMethod("getBindableConstrainedPropertiesForClass", Class.class);
            } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
                return null;
            }
        }
    }

    private static List getStaticListFieldValue(final Field field) throws IllegalAccessException {
        if (field != null && (field.getModifiers() & Modifier.STATIC) != 0) {
            final Object value = field.get(null);
            if (value instanceof List) {
                return (List) value;
            }
        }
        return null;
    }
}

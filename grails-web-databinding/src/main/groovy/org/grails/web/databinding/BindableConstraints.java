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
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import groovy.lang.Closure;

import org.springframework.context.ApplicationContext;
import org.springframework.validation.Validator;

import grails.core.GrailsApplication;
import grails.util.Environment;
import grails.util.Holders;
import org.grails.core.io.support.GrailsFactoriesLoader;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.reflect.ClassPropertyFetcher;
import org.grails.validation.discovery.ConstrainedDiscovery;

/**
 * The properties the constraints of a class mark {@code bindable: true} and {@code bindable: false}, which data
 * binding reads on every bind, read from the constraints once and kept for as long as what they were read from.
 *
 * <p>The constraints of a class are found where binding has always found them, in the same order: the
 * {@code constraintsMap} of a validateable class, a constraints map the class or an instance holds, or else the
 * evaluation of the class's {@code constraints} blocks. What is kept depends on where they were found:</p>
 * <ul>
 * <li>a map a static property holds, such as the one {@code Validateable} evaluates once for its class, is read again
 * only when the class answers with another map;</li>
 * <li>for a domain class the running application maps, the constraints the entity's validator was built with are read
 * instead of evaluating the class again, where the application evaluates the class as that validator did, and kept for
 * as long as the entity has that validator, so that they go with the mapping context, with reloading on as well as
 * off, as validation keeps them;</li>
 * <li>the evaluation of any other class is kept until the application context, or a {@code constraints} block of the
 * class, is replaced.</li>
 * </ul>
 * <p>A map an instance holds is read on every bind, and, where classes are reloaded in place, so is the evaluation of
 * a class that is not read from a validator, as validation evaluates such a class on every call.</p>
 *
 * <p>Internal to Grails.</p>
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class BindableConstraints {

    private static final String CONSTRAINTS_MAP = "constraintsMap";
    private static final String CONSTRAINTS_MAP_ACCESSOR = "getConstraintsMap";
    private static final String CONSTRAINTS = "constraints";
    private static final String VALIDATEABLE = "grails.validation.Validateable";
    private static final String[] INSTANCE_LOOKUPS = {CONSTRAINTS_MAP, CONSTRAINTS_MAP_ACCESSOR, CONSTRAINTS};
    private static final AtomicInteger GENERATION = new AtomicInteger();

    private static final ClassValue<AtomicReference<FromMap>> FROM_MAP = new ClassValue<>() {
        @Override
        protected AtomicReference<FromMap> computeValue(final Class<?> type) {
            return new AtomicReference<>();
        }
    };
    private static final ClassValue<AtomicReference<FromMaps>> FROM_MAPS = new ClassValue<>() {
        @Override
        protected AtomicReference<FromMaps> computeValue(final Class<?> type) {
            return new AtomicReference<>();
        }
    };
    private static final ClassValue<AtomicReference<FromValidator>> FROM_VALIDATOR = new ClassValue<>() {
        @Override
        protected AtomicReference<FromValidator> computeValue(final Class<?> type) {
            return new AtomicReference<>();
        }
    };
    private static final ClassValue<AtomicReference<FromEvaluation>> FROM_EVALUATION = new ClassValue<>() {
        @Override
        protected AtomicReference<FromEvaluation> computeValue(final Class<?> type) {
            return new AtomicReference<>();
        }
    };

    private final List bindablePropertyNames;
    private final List unbindablePropertyNames;
    private final boolean unconstrained;
    private final String sourcePropertyName;

    private BindableConstraints(final Map constrainedProperties) {
        this(constrainedProperties, null);
    }

    private BindableConstraints(final Map constrainedProperties, final String sourcePropertyName) {
        this(BindingIncludeLists.propertyNamesWithBindableValue(constrainedProperties, Boolean.TRUE),
                BindingIncludeLists.propertyNamesWithBindableValue(constrainedProperties, Boolean.FALSE),
                constrainedProperties == null || constrainedProperties.isEmpty(), sourcePropertyName);
    }

    private BindableConstraints(final List bindablePropertyNames, final List unbindablePropertyNames, final boolean unconstrained,
            final String sourcePropertyName) {
        this.bindablePropertyNames = Collections.unmodifiableList(bindablePropertyNames);
        this.unbindablePropertyNames = Collections.unmodifiableList(unbindablePropertyNames);
        this.unconstrained = unconstrained;
        this.sourcePropertyName = sourcePropertyName;
    }

    /**
     * The property of the instance the constraints were read from, where an instance holds them in a property of its
     * own, or {@code null}. Binding never binds that property, so that what is bound cannot change what may be bound.
     */
    public String getSourcePropertyName() {
        return sourcePropertyName;
    }

    /**
     * The names of the properties constrained {@code bindable: true}, each followed, where the property's type is not
     * a simple one, by the patterns binding matches its nested properties with.
     */
    public List getBindablePropertyNames() {
        return bindablePropertyNames;
    }

    /**
     * The names of the properties constrained {@code bindable: false}.
     */
    public List getUnbindablePropertyNames() {
        return unbindablePropertyNames;
    }

    /**
     * The constraints binding finds for an instance, where an instance can answer with a map of its own. Only what the
     * class declares is read: a map a handler of unknown properties or methods, such as {@code propertyMissing} or the
     * dynamic attributes of a GORM entity, answers with is data, not the class's constraints.
     *
     * @param object the instance bound
     */
    public static BindableConstraints of(final Object object) {
        final Class<?> type = object.getClass();
        if (BindingIncludeLists.inheritsConstraintsMap(type)) {
            return of(type);
        }
        for (String name : INSTANCE_LOOKUPS) {
            final boolean accessor = CONSTRAINTS_MAP_ACCESSOR.equals(name);
            final Object constrainedProperties = accessor ?
                    MetaClassLookups.invokeDeclaredMethod(object, name) : MetaClassLookups.getDeclaredProperty(object, name);
            if (constrainedProperties instanceof Map) {
                final BindableConstraints declared;
                if (accessor) {
                    declared = new BindableConstraints((Map) constrainedProperties);
                } else {
                    declared = MetaClassLookups.isStaticProperty(object, name) ?
                            ofStaticMap(type, (Map) constrainedProperties) : new BindableConstraints((Map) constrainedProperties, name);
                }
                return withTheRestOfTheHierarchy(type, declared);
            }
        }
        return evaluated(type);
    }

    /**
     * The constraints binding finds for a class, read from the class alone.
     *
     * @param type the class bound
     */
    public static BindableConstraints of(final Class<?> type) {
        if (BindingIncludeLists.inheritsConstraintsMap(type)) {
            final BindableConstraints evaluated = evaluated(type);
            if (!evaluated.unconstrained) {
                return evaluated;
            }
        }
        final Object constraintsMap = MetaClassLookups.invokeDeclaredStaticMethod(type, CONSTRAINTS_MAP_ACCESSOR);
        if (constraintsMap instanceof Map) {
            return withTheRestOfTheHierarchy(type, MetaClassLookups.isPlain(type) ?
                    ofStaticMap(type, (Map) constraintsMap) : new BindableConstraints((Map) constraintsMap));
        }
        final Object constraints = staticConstraints(type);
        if (constraints instanceof Map) {
            return withTheRestOfTheHierarchy(type, MetaClassLookups.isPlain(type) ?
                    ofStaticMap(type, (Map) constraints) : new BindableConstraints((Map) constraints));
        }
        return evaluated(type);
    }

    /**
     * The constraints a class declares in a map, with what the rest of its hierarchy declares {@code bindable: false}
     * for the properties the map leaves unconstrained: the evaluation of the {@code constraints} blocks of the class
     * and its superclasses, and the maps its superclasses declare. The map of a validateable class is that evaluation,
     * so only the maps are added to it.
     */
    private static BindableConstraints withTheRestOfTheHierarchy(final Class<?> type, final BindableConstraints declared) {
        if (isValidateable(type)) {
            return declared.withExclusionsOf(mapForms(type, staticForms(type)));
        }
        return declared.withExclusionsOf(Collections.singletonList(evaluated(type)));
    }

    /**
     * The constraints an evaluation of the {@code constraints} blocks of a class finds.
     *
     * @param type the class bound
     */
    public static BindableConstraints evaluated(final Class<?> type) {
        final List<Object> forms = staticForms(type);
        final ApplicationContext applicationContext = Holders.findApplicationContext();
        // A domain class is read from its validator, with reloading on as well as off, as validation reads it: a class
        // reloaded is a class of its own, with a validator of its own
        final BindableConstraints fromValidator = fromValidator(type, applicationContext);
        final BindableConstraints evaluated;
        if (fromValidator != null) {
            evaluated = fromValidator;
        } else if (Environment.getCurrent().isReloadEnabled()) {
            // Validation evaluates the blocks of any other class on every call, so binding does as well while a block
            // can change in place
            evaluated = new BindableConstraints(BindingIncludeLists.evaluateConstrainedProperties(type));
        } else {
            evaluated = fromEvaluation(type, applicationContext, forms);
        }
        // A superclass may declare its constraints in a map, which the evaluation of the blocks does not read
        return evaluated.withExclusionsOf(mapForms(type, forms));
    }

    /**
     * The {@code constraints} of a class: what the most specific class of its hierarchy that declares them declares,
     * read from the class, as the metaclass of a class whose hierarchy declares them in more than one form does not
     * hold them as a static property, or else what its metaclass answers with.
     */
    static Object staticConstraints(final Class<?> type) {
        final List<Object> forms = staticForms(type);
        return forms.isEmpty() ? MetaClassLookups.getDeclaredStaticProperty(type, CONSTRAINTS) : forms.get(forms.size() - 1);
    }

    /**
     * What the classes of a hierarchy declare as their {@code constraints}, blocks and maps, the base class's first.
     */
    private static List<Object> staticForms(final Class<?> type) {
        final List<Object> forms = ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(type, CONSTRAINTS, Object.class);
        return forms == null ? Collections.emptyList() : forms;
    }

    /**
     * The constraints of each map among the forms, the most specific class's first, read once for each map.
     */
    private static List<BindableConstraints> mapForms(final Class<?> type, final List<Object> forms) {
        List<Map> maps = null;
        for (int i = forms.size() - 1; i >= 0; i--) {
            if (forms.get(i) instanceof Map) {
                if (maps == null) {
                    maps = new ArrayList<>(2);
                }
                maps.add((Map) forms.get(i));
            }
        }
        if (maps == null) {
            return Collections.emptyList();
        }
        final AtomicReference<FromMaps> holder = FROM_MAPS.get(type);
        final int generation = GENERATION.get();
        final FromMaps cached = holder.get();
        if (cached != null && cached.matches(generation, maps)) {
            return cached.constraints;
        }
        final FromMap declared = FROM_MAP.get(type).get();
        final List<BindableConstraints> constraints = new ArrayList<>(maps.size());
        for (Map map : maps) {
            // The map the class itself answers with has been read already
            constraints.add(declared != null && declared.generation == generation && declared.constrainedProperties.get() == map ?
                    declared.constraints : new BindableConstraints(map));
        }
        final List<BindableConstraints> read = Collections.unmodifiableList(constraints);
        holder.set(new FromMaps(generation, maps, read));
        return read;
    }

    private static boolean isValidateable(final Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Class<?> candidate : current.getInterfaces()) {
                if (VALIDATEABLE.equals(candidate.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * These constraints, with the properties others constrain {@code bindable: false} that these leave unconstrained;
     * of the others, the first to constrain a property decides it. What these constrain {@code bindable: true} is
     * left as it is.
     */
    private BindableConstraints withExclusionsOf(final List<BindableConstraints> others) {
        if (others.isEmpty()) {
            return this;
        }
        final Set<Object> decided = new HashSet<>(unbindablePropertyNames);
        decided.addAll(propertyNames(bindablePropertyNames));
        List merged = null;
        for (BindableConstraints other : others) {
            for (Object name : other.unbindablePropertyNames) {
                if (decided.add(name)) {
                    if (merged == null) {
                        merged = new ArrayList(unbindablePropertyNames);
                    }
                    merged.add(name);
                }
            }
            decided.addAll(propertyNames(other.bindablePropertyNames));
        }
        return merged == null ? this : new BindableConstraints(bindablePropertyNames, merged, unconstrained, sourcePropertyName);
    }

    /**
     * The property names of a list of bindable names, without the patterns binding matches nested properties with.
     */
    private static List<Object> propertyNames(final List names) {
        final List<Object> propertyNames = new ArrayList<>(names.size());
        for (Object name : names) {
            final String text = String.valueOf(name);
            if (!text.endsWith("_*") && !text.endsWith(".*")) {
                propertyNames.add(name);
            }
        }
        return propertyNames;
    }

    /**
     * Forgets the constraints read, so they are read again, as when the classes are reloaded.
     */
    public static void clearCaches() {
        GENERATION.incrementAndGet();
    }

    private static BindableConstraints ofStaticMap(final Class<?> type, final Map constrainedProperties) {
        final AtomicReference<FromMap> holder = FROM_MAP.get(type);
        final int generation = GENERATION.get();
        final FromMap cached = holder.get();
        if (cached != null && cached.generation == generation && cached.constrainedProperties.get() == constrainedProperties) {
            return cached.constraints;
        }
        final BindableConstraints constraints = new BindableConstraints(constrainedProperties);
        holder.set(new FromMap(generation, constrainedProperties, constraints));
        return constraints;
    }

    /**
     * The constraints the validator of the entity that maps a class was built with, or {@code null} where the class
     * is not mapped by the running application, or its constraints cannot be read from the validator.
     */
    private static BindableConstraints fromValidator(final Class<?> type, final ApplicationContext applicationContext) {
        final PersistentEntity entity = persistentEntity(type);
        if (entity == null) {
            return null;
        }
        final Validator validator;
        try {
            validator = entity.getMappingContext().getEntityValidator(entity);
        } catch (RuntimeException e) {
            return null;
        }
        if (validator == null) {
            return null;
        }
        final AtomicReference<FromValidator> holder = FROM_VALIDATOR.get(type);
        final int generation = GENERATION.get();
        FromValidator cached = holder.get();
        if (cached == null || cached.generation != generation || cached.validator.get() != validator ||
                cached.applicationContext.get() != applicationContext) {
            cached = new FromValidator(generation, validator, applicationContext, readFromValidator(entity));
            holder.set(cached);
        }
        return cached.constraints;
    }

    private static BindableConstraints readFromValidator(final PersistentEntity entity) {
        final ConstrainedDiscovery discovery = Discovery.INSTANCE;
        if (discovery == null) {
            return null;
        }
        try {
            final Map constrainedProperties = discovery.findEvaluatedConstrainedProperties(entity);
            return constrainedProperties == null ? null : new BindableConstraints(constrainedProperties);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static PersistentEntity persistentEntity(final Class<?> type) {
        final GrailsApplication application = Holders.findApplication();
        if (application == null) {
            return null;
        }
        final MappingContext mappingContext = application.getMappingContext();
        // A GrailsApplication answers with a stand-in that throws on every call until GORM has initialized
        if (mappingContext == null || Proxy.isProxyClass(mappingContext.getClass())) {
            return null;
        }
        try {
            return mappingContext.getPersistentEntity(type.getName());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The constraints an evaluation of a class finds, kept until the application context whose evaluator evaluated
     * them, or a {@code constraints} block of the class or its superclasses, is replaced.
     */
    private static BindableConstraints fromEvaluation(final Class<?> type, final ApplicationContext applicationContext,
            final List<Object> forms) {
        final List<Closure> blocks = new ArrayList<>(forms.size());
        for (Object form : forms) {
            if (form instanceof Closure) {
                blocks.add((Closure) form);
            }
        }
        final AtomicReference<FromEvaluation> holder = FROM_EVALUATION.get(type);
        final int generation = GENERATION.get();
        final FromEvaluation cached = holder.get();
        if (cached != null && cached.matches(generation, applicationContext, blocks)) {
            return cached.constraints;
        }
        final BindableConstraints constraints = new BindableConstraints(BindingIncludeLists.evaluateConstrainedProperties(type));
        holder.set(new FromEvaluation(generation, applicationContext, blocks, constraints));
        return constraints;
    }

    private static final class FromMap {

        private final int generation;
        private final WeakReference<Map> constrainedProperties;
        private final BindableConstraints constraints;

        private FromMap(final int generation, final Map constrainedProperties, final BindableConstraints constraints) {
            this.generation = generation;
            this.constrainedProperties = new WeakReference<>(constrainedProperties);
            this.constraints = constraints;
        }
    }

    private static final class FromMaps {

        private final int generation;
        private final WeakReference<Map>[] maps;
        private final List<BindableConstraints> constraints;

        @SuppressWarnings("unchecked")
        private FromMaps(final int generation, final List<Map> maps, final List<BindableConstraints> constraints) {
            this.generation = generation;
            this.maps = new WeakReference[maps.size()];
            for (int i = 0; i < this.maps.length; i++) {
                this.maps[i] = new WeakReference<>(maps.get(i));
            }
            this.constraints = constraints;
        }

        private boolean matches(final int generation, final List<Map> maps) {
            if (this.generation != generation || this.maps.length != maps.size()) {
                return false;
            }
            for (int i = 0; i < this.maps.length; i++) {
                if (this.maps[i].get() != maps.get(i)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class FromValidator {

        private final int generation;
        private final WeakReference<Validator> validator;
        private final WeakReference<ApplicationContext> applicationContext;
        private final BindableConstraints constraints;

        private FromValidator(final int generation, final Validator validator, final ApplicationContext applicationContext,
                final BindableConstraints constraints) {
            this.generation = generation;
            this.validator = new WeakReference<>(validator);
            this.applicationContext = new WeakReference<>(applicationContext);
            this.constraints = constraints;
        }
    }

    private static final class FromEvaluation {

        private final int generation;
        private final WeakReference<ApplicationContext> applicationContext;
        private final WeakReference<Closure>[] blocks;
        private final BindableConstraints constraints;

        private FromEvaluation(final int generation, final ApplicationContext applicationContext, final List<Closure> blocks,
                final BindableConstraints constraints) {
            this.generation = generation;
            this.applicationContext = new WeakReference<>(applicationContext);
            this.blocks = new WeakReference[blocks.size()];
            for (int i = 0; i < this.blocks.length; i++) {
                this.blocks[i] = new WeakReference<>(blocks.get(i));
            }
            this.constraints = constraints;
        }

        private boolean matches(final int generation, final ApplicationContext applicationContext, final List<Closure> blocks) {
            if (this.generation != generation || this.applicationContext.get() != applicationContext || this.blocks.length != blocks.size()) {
                return false;
            }
            for (int i = 0; i < this.blocks.length; i++) {
                if (this.blocks[i].get() != blocks.get(i)) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * The strategy that reads the constraints of an entity, which the validation support registers; loaded once.
     */
    private static final class Discovery {

        private static final ConstrainedDiscovery INSTANCE = load();

        private static ConstrainedDiscovery load() {
            try {
                return GrailsFactoriesLoader.loadFactory(ConstrainedDiscovery.class);
            } catch (RuntimeException | LinkageError e) {
                return null;
            }
        }
    }
}

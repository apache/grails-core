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
package org.grails.spring.context.support;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.env.RandomValuePropertySource;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import grails.util.Environment;
import org.grails.config.EnvironmentAwarePropertySource;
import org.grails.config.NavigableMapPropertySource;
import org.grails.config.PrefixedMapPropertySource;

/**
 * The property sources of an environment and what they held at one moment, to tell whether anything read from them
 * then would be read the same now.
 *
 * <p>Nothing tells that a property source changed, so its contents are compared: the keys and the values of a source
 * backed by a map, and the sources within a {@link CompositePropertySource}. That is possible only for the types of
 * source that are known to read their properties from there. Another type can read its properties from anywhere, so no
 * snapshot is taken of sources that include one.</p>
 *
 * <p>Values are compared by identity, apart from strings. A change inside a mutable value is therefore not noticed,
 * and what was read from such a value must not be kept.</p>
 */
final class PropertySourcesSnapshot {

    /**
     * The types whose accessors read the map returned by {@link PropertySource#getSource()} and nothing else that
     * changes. A subclass is backed by its map as long as it inherits these accessors.
     */
    private static final Set<String> MAP_ACCESSOR_TYPES = Set.of(
            PropertySource.class.getName(),
            MapPropertySource.class.getName(),
            PropertiesPropertySource.class.getName(),
            SystemEnvironmentPropertySource.class.getName(),
            // what Spring Boot replaces the system environment with, named because it is not visible here
            "org.springframework.boot.support.SystemEnvironmentPropertySourceEnvironmentPostProcessor" +
                    "$OriginAwareSystemEnvironmentPropertySource",
            OriginTrackedMapPropertySource.class.getName(),
            NavigableMapPropertySource.class.getName()
    );

    /**
     * Types that name all their properties, which are few and cheap to read, so that these are read to compare them:
     * the init parameters of a servlet context or a servlet, and the port Spring Boot Actuator presents under another
     * name. The types are named because they are not on the class path of every application.
     */
    private static final Set<String> READABLE_TYPES = Set.of(
            "org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration" +
                    "$LocalManagementPortPropertySource",
            "org.springframework.web.context.support.ServletContextPropertySource",
            "org.springframework.web.context.support.ServletConfigPropertySource"
    );

    /**
     * The source Spring Boot attaches to present the others under relaxed names, which its binder passes over.
     */
    private static final String ATTACHED_TYPE =
            "org.springframework.boot.context.properties.source.ConfigurationPropertySourcesPropertySource";

    private static final ClassValue<Kind> KINDS = new ClassValue<>() {
        @Override
        protected Kind computeValue(Class<?> type) {
            return kindOf(type);
        }
    };

    private static final Object[] NOTHING = new Object[0];

    private final MutablePropertySources propertySources;

    private final SourceState[] states;

    private PropertySourcesSnapshot(MutablePropertySources propertySources, SourceState[] states) {
        this.propertySources = propertySources;
        this.states = states;
    }

    /**
     * @return a snapshot of the property sources, or {@code null} when they include one that cannot be inspected
     */
    static PropertySourcesSnapshot of(MutablePropertySources propertySources) {
        try {
            // asked of all first, so that nothing is copied in vain
            for (PropertySource<?> propertySource : propertySources) {
                if (!isInspectable(propertySource, propertySources)) {
                    return null;
                }
            }
            List<SourceState> states = new ArrayList<>(propertySources.size());
            for (PropertySource<?> propertySource : propertySources) {
                states.add(stateOf(propertySource));
            }
            return new PropertySourcesSnapshot(propertySources, states.toArray(new SourceState[0]));
        }
        catch (RuntimeException ex) {
            // changed while it was read, or a map that does not support being iterated
            return null;
        }
    }

    /**
     * Whether the property sources are the same, in the same order, and hold what they held.
     */
    boolean isCurrent() {
        try {
            return areCurrent(this.propertySources, this.states);
        }
        catch (RuntimeException ex) {
            // changed while it was read
            return false;
        }
    }

    private static boolean areCurrent(Iterable<PropertySource<?>> propertySources, Object[] states) {
        int index = 0;
        for (PropertySource<?> propertySource : propertySources) {
            if (index == states.length || !((SourceState) states[index]).isCurrent(propertySource)) {
                return false;
            }
            index++;
        }
        return index == states.length;
    }

    private static boolean isInspectable(PropertySource<?> propertySource, MutablePropertySources propertySources) {
        return switch (KINDS.get(propertySource.getClass())) {
            case MAP -> propertySource.getSource() instanceof Map<?, ?>;
            case COMPOSITE -> {
                for (PropertySource<?> child : ((CompositePropertySource) propertySource).getPropertySources()) {
                    if (!isInspectable(child, propertySources)) {
                        yield false;
                    }
                }
                yield true;
            }
            case PREFIXED -> isInspectable(((PrefixedMapPropertySource) propertySource).getSource(), propertySources);
            // reads the sources it is given, which are inspected themselves only when they are these
            case ENVIRONMENT_AWARE -> propertySource.getSource() == propertySources;
            case READABLE, CONSTANT -> true;
            case UNKNOWN -> false;
        };
    }

    private static SourceState stateOf(PropertySource<?> propertySource) {
        Kind kind = KINDS.get(propertySource.getClass());
        Object[] contents = switch (kind) {
            case MAP -> entriesOf((Map<?, ?>) propertySource.getSource());
            case COMPOSITE -> {
                Collection<PropertySource<?>> children = ((CompositePropertySource) propertySource).getPropertySources();
                List<Object> states = new ArrayList<>(children.size());
                for (PropertySource<?> child : children) {
                    states.add(stateOf(child));
                }
                yield states.toArray();
            }
            case PREFIXED -> new Object[] {stateOf(((PrefixedMapPropertySource) propertySource).getSource())};
            case ENVIRONMENT_AWARE, READABLE -> propertiesOf(kind, (EnumerablePropertySource<?>) propertySource);
            case CONSTANT, UNKNOWN -> NOTHING;
        };
        return new SourceState(propertySource, kind, contents);
    }

    private static Object[] entriesOf(Map<?, ?> map) {
        List<Object> entries = new ArrayList<>(2 * map.size());
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            entries.add(entry.getKey());
            entries.add(entry.getValue());
        }
        return entries.toArray();
    }

    /**
     * Compares the entries in the order the map iterates them, which hashes nothing and finds the same objects as
     * long as the map is unchanged. A map iterating the same entries in another order is taken as changed.
     */
    private static boolean hasEntries(Map<?, ?> map, Object[] entries) {
        if (2 * map.size() != entries.length) {
            return false;
        }
        int index = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (index == entries.length || !Objects.equals(entries[index], entry.getKey()) ||
                    !isSameValue(entries[index + 1], entry.getValue())) {
                return false;
            }
            index += 2;
        }
        return index == entries.length;
    }

    private static boolean isSameValue(Object value, Object current) {
        return value == current || value instanceof String && value.equals(current);
    }

    private static Object[] propertiesOf(Kind kind, EnumerablePropertySource<?> propertySource) {
        String[] names = propertySource.getPropertyNames();
        List<Object> properties = new ArrayList<>(2 * names.length + 1);
        if (kind == Kind.ENVIRONMENT_AWARE) {
            // the values are those the other sources have for this environment
            properties.add(Environment.getCurrent().getName());
            properties.addAll(Arrays.asList(names));
        }
        else {
            for (String name : names) {
                properties.add(name);
                properties.add(propertySource.getProperty(name));
            }
        }
        return properties.toArray();
    }

    private static Kind kindOf(Class<?> type) {
        if (MapPropertySource.class.isAssignableFrom(type)) {
            return readsItsMap(type) ? Kind.MAP : Kind.UNKNOWN;
        }
        // of the exact type, as a subclass can read its properties from elsewhere
        if (type == CompositePropertySource.class) {
            return Kind.COMPOSITE;
        }
        if (type == PrefixedMapPropertySource.class) {
            return Kind.PREFIXED;
        }
        if (type == EnvironmentAwarePropertySource.class) {
            return Kind.ENVIRONMENT_AWARE;
        }
        if (READABLE_TYPES.contains(type.getName())) {
            return Kind.READABLE;
        }
        if (type == SimpleCommandLinePropertySource.class || type == RandomValuePropertySource.class ||
                type == PropertySource.StubPropertySource.class || type.getName().equals(ATTACHED_TYPE)) {
            return Kind.CONSTANT;
        }
        return Kind.UNKNOWN;
    }

    private static boolean readsItsMap(Class<?> type) {
        try {
            return MAP_ACCESSOR_TYPES.contains(type.getMethod("getSource").getDeclaringClass().getName()) &&
                    MAP_ACCESSOR_TYPES.contains(type.getMethod("getProperty", String.class).getDeclaringClass().getName()) &&
                    MAP_ACCESSOR_TYPES.contains(type.getMethod("getPropertyNames").getDeclaringClass().getName());
        }
        catch (NoSuchMethodException ex) {
            // not available to reflection, as in a native image
            return false;
        }
    }

    /**
     * Where the properties of a source come from.
     */
    private enum Kind {

        /** The map that is its source. */
        MAP,

        /** The sources it is composed of. */
        COMPOSITE,

        /** The source it presents under a prefix. */
        PREFIXED,

        /** The other sources, under the name of the current Grails environment. */
        ENVIRONMENT_AWARE,

        /** Elsewhere, but it names them all and they are cheap to read. */
        READABLE,

        /** Nothing that changes, apart from the values a {@link RandomValuePropertySource} makes up. */
        CONSTANT,

        /** Not known. */
        UNKNOWN
    }

    /**
     * What a property source held: its keys and values, each value after its key, or the states of the sources
     * within it.
     */
    private record SourceState(PropertySource<?> propertySource, Kind kind, Object[] contents) {

        boolean isCurrent(PropertySource<?> current) {
            // compared by identity: property sources are equal when their names are
            if (current != this.propertySource) {
                return false;
            }
            return switch (this.kind) {
                case MAP -> hasEntries((Map<?, ?>) current.getSource(), this.contents);
                case COMPOSITE -> areCurrent(((CompositePropertySource) current).getPropertySources(), this.contents);
                case PREFIXED -> ((SourceState) this.contents[0]).isCurrent(((PrefixedMapPropertySource) current).getSource());
                case ENVIRONMENT_AWARE, READABLE ->
                    Arrays.equals(this.contents, propertiesOf(this.kind, (EnumerablePropertySource<?>) current));
                case CONSTANT -> true;
                case UNKNOWN -> false;
            };
        }
    }
}

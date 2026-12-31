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
import java.util.Collections;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyCaching;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.env.PropertySourceInfo;
import org.springframework.boot.env.RandomValuePropertySource;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import grails.util.Environment;
import org.grails.config.EnvironmentAwarePropertySource;
import org.grails.config.NavigableMap;
import org.grails.config.NavigableMapPropertySource;
import org.grails.config.PrefixedMapPropertySource;

/**
 * A copy of what the property sources read by a binder held at one moment, to bind from, and to tell whether anything
 * bound from it would be bound the same now.
 *
 * <p>The sources are those the binder iterates, whichever environment they belong to: the
 * {@code configurationProperties} source of an environment that was merged with its parent reads the sources of the
 * parent.</p>
 *
 * <p>Nothing tells that a property source changed, so its contents are compared: the keys and the values of a source
 * backed by a map, and the sources within a {@link CompositePropertySource}. That is possible only for the types of
 * source, and of map, that are known to read their properties from there. Another type can read its properties from
 * anywhere, so no snapshot is taken of sources that include one.</p>
 *
 * <p>Values are compared by identity, apart from strings. A change inside a mutable value is therefore not noticed,
 * and what was bound from such a value must not be kept.</p>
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
     * The types of map that find under a key what an entry with an equal key holds, and nothing else. The types are
     * exact, as a subclass, such as the map of Groovy's {@code withDefault}, can make up a value that no entry holds.
     */
    private static final Set<Class<?>> MAP_TYPES = Set.of(
            HashMap.class,
            LinkedHashMap.class,
            ConcurrentHashMap.class,
            Hashtable.class,
            Properties.class,
            Collections.emptyMap().getClass(),
            Collections.singletonMap("key", "value").getClass(),
            Map.of("key", "value").getClass(),
            Map.of("key", "value", "other", "value").getClass()
    );

    private static final Class<?> UNMODIFIABLE_MAP_TYPE = Collections.unmodifiableMap(new HashMap<>()).getClass();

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

    private static final ClassValue<Kind> KINDS = new ClassValue<>() {
        @Override
        protected Kind computeValue(Class<?> type) {
            return kindOf(type);
        }
    };

    private static final Object[] NOTHING = new Object[0];

    private final Iterable<ConfigurationPropertySource> sources;

    private final SourceState[] states;

    private final List<ConfigurationPropertySource> capturedSources;

    private PropertySourcesSnapshot(Iterable<ConfigurationPropertySource> sources, SourceState[] states) {
        this.sources = sources;
        this.states = states;
        this.capturedSources = capturedSources(states);
    }

    /**
     * @param sources the sources of a binder, as {@link ConfigurationPropertySources} presents property sources
     * @return a snapshot of the sources, or {@code null} when they include one that cannot be inspected
     */
    static PropertySourcesSnapshot of(Iterable<ConfigurationPropertySource> sources) {
        try {
            List<PropertySource<?>> propertySources = new ArrayList<>();
            // asked of all first, so that nothing is copied in vain
            for (ConfigurationPropertySource source : sources) {
                if (!(source.getUnderlyingSource() instanceof PropertySource<?> propertySource) || !isInspectable(propertySource)) {
                    return null;
                }
                propertySources.add(propertySource);
            }
            List<SourceState> states = new ArrayList<>(propertySources.size());
            for (PropertySource<?> propertySource : propertySources) {
                if (propertySource instanceof EnvironmentAwarePropertySource environmentAware &&
                        !readsOnly(environmentAware, propertySources, sources)) {
                    return null;
                }
                states.add(stateOf(propertySource));
            }
            return new PropertySourcesSnapshot(sources, states.toArray(new SourceState[0]));
        }
        catch (RuntimeException ex) {
            // changed while it was read, or a map that does not support being iterated
            return null;
        }
    }

    /**
     * Whether the sources are the same, in the same order, and hold what they held.
     */
    boolean isCurrent() {
        try {
            int index = 0;
            for (ConfigurationPropertySource source : this.sources) {
                if (index == this.states.length || !this.states[index].isCurrent(source.getUnderlyingSource())) {
                    return false;
                }
                index++;
            }
            return index == this.states.length;
        }
        catch (RuntimeException ex) {
            // changed while it was read
            return false;
        }
    }

    /**
     * The sources as they were when the snapshot was taken. Nothing changes them, so whatever is bound from them is
     * what the sources present whenever the snapshot {@linkplain #isCurrent() is current}.
     */
    Iterable<ConfigurationPropertySource> getCapturedSources() {
        return this.capturedSources;
    }

    private static boolean isInspectable(PropertySource<?> propertySource) {
        return switch (KINDS.get(propertySource.getClass())) {
            case MAP -> isReadByItsEntries((MapPropertySource) propertySource);
            case COMPOSITE -> {
                for (PropertySource<?> child : ((CompositePropertySource) propertySource).getPropertySources()) {
                    if (!isInspectableWithinAnother(child)) {
                        yield false;
                    }
                }
                yield true;
            }
            case PREFIXED -> isInspectableWithinAnother(((PrefixedMapPropertySource) propertySource).getSource());
            case ENVIRONMENT_AWARE, READABLE, RANDOM -> true;
            case UNKNOWN -> false;
        };
    }

    private static boolean isInspectableWithinAnother(PropertySource<?> propertySource) {
        Kind kind = KINDS.get(propertySource.getClass());
        return kind != Kind.ENVIRONMENT_AWARE && kind != Kind.RANDOM && isInspectable(propertySource);
    }

    /**
     * Whether what the map of a source finds under a key is what its entries hold.
     */
    private static boolean isReadByItsEntries(MapPropertySource propertySource) {
        Map<?, ?> map = propertySource.getSource();
        Class<?> type = map.getClass();
        if (type == NavigableMap.class) {
            return MAP_TYPES.contains(((NavigableMap) map).getDelegateMap().getClass());
        }
        if (type == TreeMap.class) {
            // a comparator can find an entry under a key that is not equal to its own
            return ((TreeMap<?, ?>) map).comparator() == null;
        }
        // an unmodifiable map does not tell which map it reads, so that is known only of the system environment, and of
        // the configuration files Spring Boot loads, whose source declares that what it presents never changes
        return MAP_TYPES.contains(type) || map == System.getenv() ||
                type == UNMODIFIABLE_MAP_TYPE && propertySource instanceof OriginTrackedMapPropertySource tracked && tracked.isImmutable();
    }

    /**
     * Whether a source that reads other sources is given those of the binder, directly and through the
     * {@code configurationProperties} source among them, and no other.
     */
    private static boolean readsOnly(EnvironmentAwarePropertySource environmentAware, List<PropertySource<?>> propertySources,
                                     Iterable<ConfigurationPropertySource> sources) {
        Iterator<PropertySource<?>> expected = propertySources.iterator();
        for (PropertySource<?> read : environmentAware.getSource()) {
            if (ConfigurationPropertySources.isAttachedConfigurationPropertySource(read)) {
                if (read.getSource() != sources) {
                    return false;
                }
            }
            else if (!(read instanceof PropertySource.StubPropertySource) && (!expected.hasNext() || expected.next() != read)) {
                return false;
            }
        }
        return !expected.hasNext();
    }

    private static SourceState stateOf(PropertySource<?> propertySource) {
        Kind kind = KINDS.get(propertySource.getClass());
        Object[] contents = switch (kind) {
            case MAP -> entriesOf(((MapPropertySource) propertySource).getSource());
            case COMPOSITE -> {
                Collection<PropertySource<?>> children = ((CompositePropertySource) propertySource).getPropertySources();
                List<Object> states = new ArrayList<>(children.size());
                for (PropertySource<?> child : children) {
                    states.add(stateOf(child));
                }
                yield states.toArray();
            }
            case PREFIXED -> new Object[] {stateOf(((PrefixedMapPropertySource) propertySource).getSource())};
            case ENVIRONMENT_AWARE -> new Object[] {
                    Environment.getCurrent().getName(),
                    ((EnvironmentAwarePropertySource) propertySource).getPropertyNames(),
                    ((EnvironmentAwarePropertySource) propertySource).getSource().stream().toArray()
            };
            case READABLE -> propertiesOf((EnumerablePropertySource<?>) propertySource);
            case RANDOM, UNKNOWN -> NOTHING;
        };
        return new SourceState(propertySource, kind, contents);
    }

    private static Object[] entriesOf(Map<?, ?> map) {
        List<Object> entries = new ArrayList<>(2 * map.size());
        presentEntries(map, (key, value) -> {
            entries.add(key);
            entries.add(value);
        });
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
        EntryMatcher matcher = new EntryMatcher(entries);
        presentEntries(map, matcher);
        return matcher.matchedAll();
    }

    /**
     * Presents the entries of a map, in the same order each time as long as the map is unchanged. Entries are both
     * captured and compared through this method, because the ways to iterate a map can differ in their order: the
     * entry set of a {@link Hashtable} reads its buckets in the opposite direction to {@code forEach}.
     *
     * <p>The entry set of an unmodifiable map, which holds a configuration file Spring Boot loaded, wraps each entry
     * anew each time, so the map is asked to present its entries instead. A {@link Hashtable}, such as the system
     * properties, locks itself to do that, which threads resolving placeholders would wait for.</p>
     */
    private static void presentEntries(Map<?, ?> map, BiConsumer<Object, Object> consumer) {
        if (map instanceof Hashtable) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                consumer.accept(entry.getKey(), entry.getValue());
            }
        }
        else {
            map.forEach(consumer);
        }
    }

    private static boolean isSameValue(Object value, Object current) {
        return value == current || value instanceof String && value.equals(current);
    }

    private static Object[] propertiesOf(EnumerablePropertySource<?> propertySource) {
        String[] names = propertySource.getPropertyNames();
        List<Object> properties = new ArrayList<>(2 * names.length);
        for (String name : names) {
            properties.add(name);
            properties.add(propertySource.getProperty(name));
        }
        return properties.toArray();
    }

    /**
     * Presents the captured contents as the sources they were read from do.
     */
    private static List<ConfigurationPropertySource> capturedSources(SourceState[] states) {
        Map<PropertySource<?>, PropertySource<?>> copies = new IdentityHashMap<>();
        for (SourceState state : states) {
            if (state.kind != Kind.ENVIRONMENT_AWARE) {
                copies.put(state.propertySource, state.copy());
            }
        }
        List<ConfigurationPropertySource> others = adapt(states, copies);
        for (SourceState state : states) {
            if (state.kind == Kind.ENVIRONMENT_AWARE) {
                copies.put(state.propertySource, copyEnvironmentAware(state, copies, others));
            }
        }
        return copies.size() == others.size() ? others : adapt(states, copies);
    }

    private static List<ConfigurationPropertySource> adapt(SourceState[] states, Map<PropertySource<?>, PropertySource<?>> copies) {
        List<ConfigurationPropertySource> adapted = new ArrayList<>(states.length);
        for (SourceState state : states) {
            PropertySource<?> copy = copies.get(state.propertySource);
            if (copy != null) {
                ConfigurationPropertySource source = ConfigurationPropertySource.from(copy);
                // as Spring Boot does for the system environment of an application that sets a prefix for it
                adapted.add(state.propertySource instanceof PropertySourceInfo info ? source.withPrefix(info.getPrefix()) : source);
            }
        }
        // the copies never change, so the names mapped once stay valid
        ConfigurationPropertyCaching.get(adapted).enable();
        return adapted;
    }

    /**
     * Reads the values for the Grails environment as {@link EnvironmentAwarePropertySource#getProperty} does, from the
     * copies of the sources it reads.
     */
    private static PropertySource<?> copyEnvironmentAware(SourceState state, Map<PropertySource<?>, PropertySource<?>> copies,
                                                          List<ConfigurationPropertySource> others) {
        String prefix = "environments." + state.contents[0] + '.';
        Map<String, Object> values = new LinkedHashMap<>();
        for (String name : (String[]) state.contents[1]) {
            Object value = null;
            for (Object read : (Object[]) state.contents[2]) {
                PropertySource<?> copy = copies.get(read);
                if (ConfigurationPropertySources.isAttachedConfigurationPropertySource((PropertySource<?>) read)) {
                    value = findProperty(ConfigurationPropertyName.ofIfValid(prefix + name), others);
                }
                else if (copy != null && read != state.propertySource) {
                    value = copy.getProperty(prefix + name);
                }
                if (value != null) {
                    break;
                }
            }
            values.put(name, value);
        }
        return new MapPropertySource(state.propertySource.getName(), values);
    }

    private static Object findProperty(ConfigurationPropertyName name, List<ConfigurationPropertySource> sources) {
        if (name != null) {
            for (ConfigurationPropertySource source : sources) {
                ConfigurationProperty property = source.getConfigurationProperty(name);
                if (property != null) {
                    return property.getValue();
                }
            }
        }
        return null;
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
        if (type == RandomValuePropertySource.class) {
            return Kind.RANDOM;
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

        /** Nowhere: a {@link RandomValuePropertySource} makes up its values, and holds nothing that changes. */
        RANDOM,

        /** Not known. */
        UNKNOWN
    }

    /**
     * Compares the entries it is given, in turn, with the captured ones.
     */
    private static final class EntryMatcher implements BiConsumer<Object, Object> {

        private final Object[] entries;

        private int index;

        private boolean mismatch;

        EntryMatcher(Object[] entries) {
            this.entries = entries;
        }

        @Override
        public void accept(Object key, Object value) {
            if (this.mismatch) {
                return;
            }
            // there are more entries than captured when one is added while they are read
            if (this.index == this.entries.length || !Objects.equals(this.entries[this.index], key) ||
                    !isSameValue(this.entries[this.index + 1], value)) {
                this.mismatch = true;
                return;
            }
            this.index += 2;
        }

        boolean matchedAll() {
            return !this.mismatch && this.index == this.entries.length;
        }
    }

    /**
     * What a property source held: its keys and values, each value after its key, or the states of the sources
     * within it, or, for the source aware of the Grails environment, the name of that environment, the names of its
     * properties and the sources it reads.
     */
    private record SourceState(PropertySource<?> propertySource, Kind kind, Object[] contents) {

        boolean isCurrent(Object current) {
            // compared by identity: property sources are equal when their names are
            if (current != this.propertySource) {
                return false;
            }
            return switch (this.kind) {
                case MAP -> hasEntries((Map<?, ?>) this.propertySource.getSource(), this.contents);
                case COMPOSITE -> {
                    int index = 0;
                    for (PropertySource<?> child : ((CompositePropertySource) this.propertySource).getPropertySources()) {
                        if (index == this.contents.length || !((SourceState) this.contents[index]).isCurrent(child)) {
                            yield false;
                        }
                        index++;
                    }
                    yield index == this.contents.length;
                }
                case PREFIXED ->
                    ((SourceState) this.contents[0]).isCurrent(((PrefixedMapPropertySource) this.propertySource).getSource());
                case ENVIRONMENT_AWARE -> {
                    EnvironmentAwarePropertySource environmentAware = (EnvironmentAwarePropertySource) this.propertySource;
                    yield this.contents[0].equals(Environment.getCurrent().getName()) &&
                            Arrays.equals((String[]) this.contents[1], environmentAware.getPropertyNames()) &&
                            reads(environmentAware, (Object[]) this.contents[2]);
                }
                case READABLE -> Arrays.equals(this.contents, propertiesOf((EnumerablePropertySource<?>) this.propertySource));
                case RANDOM -> true;
                case UNKNOWN -> false;
            };
        }

        private static boolean reads(EnvironmentAwarePropertySource environmentAware, Object[] sources) {
            int index = 0;
            for (PropertySource<?> source : environmentAware.getSource()) {
                if (index == sources.length || sources[index] != source) {
                    return false;
                }
                index++;
            }
            return index == sources.length;
        }

        /**
         * A source of the type that reads the contents as the original does, over the captured contents alone.
         */
        PropertySource<?> copy() {
            String name = this.propertySource.getName();
            return switch (this.kind) {
                case MAP -> copyOfMap(name);
                case READABLE -> new MapPropertySource(name, contentsAsMap());
                case COMPOSITE -> {
                    CompositePropertySource composite = new CompositePropertySource(name);
                    for (Object child : this.contents) {
                        composite.addPropertySource(((SourceState) child).copy());
                    }
                    yield composite;
                }
                case PREFIXED -> new PrefixedMapPropertySource(((PrefixedMapPropertySource) this.propertySource).getPrefix(),
                        (EnumerablePropertySource<?>) ((SourceState) this.contents[0]).copy());
                case RANDOM -> this.propertySource;
                case ENVIRONMENT_AWARE, UNKNOWN -> throw new IllegalStateException("No copy of " + this.propertySource);
            };
        }

        private PropertySource<?> copyOfMap(String name) {
            Map<String, Object> entries = contentsAsMap();
            if (this.propertySource instanceof NavigableMapPropertySource) {
                NavigableMap navigableMap = new NavigableMap();
                navigableMap.putAll(entries);
                return new NavigableMapPropertySource(name, navigableMap);
            }
            if (this.propertySource instanceof SystemEnvironmentPropertySource) {
                return new SystemEnvironmentPropertySource(name, entries);
            }
            if (this.propertySource instanceof OriginTrackedMapPropertySource) {
                return new OriginTrackedMapPropertySource(name, entries);
            }
            return new MapPropertySource(name, entries);
        }

        /**
         * The contents by name. A key that is not a string names no property, and is left out.
         */
        private Map<String, Object> contentsAsMap() {
            Map<String, Object> map = new LinkedHashMap<>(this.contents.length);
            for (int i = 0; i < this.contents.length; i += 2) {
                if (this.contents[i] instanceof String name) {
                    map.put(name, this.contents[i + 1]);
                }
            }
            return map;
        }
    }
}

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
package org.grails.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import groovy.util.ConfigObject;
import org.codehaus.groovy.runtime.DefaultGroovyMethods;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.support.ConfigurableConversionService;
import org.springframework.core.convert.support.DefaultConversionService;

import grails.config.Config;
import grails.util.GrailsStringUtils;
import org.grails.core.exceptions.GrailsConfigurationException;

/**
 * A {@link Config} implementation that operates against a {@link org.grails.config.NavigableMap}
 *
 * @deprecated This class behavior is related to {@link org.grails.config.NavigableMap} which will be removed in future. Use {@link grails.config.Config} instead.
 * @author Graeme Rocher
 * @since 3.0
 */
@Deprecated
public abstract class NavigableMapConfig implements Config {
    protected static final Logger LOG = LoggerFactory.getLogger(NavigableMapConfig.class);

    /**
     * A key in brackets that is not an index and holds no dot, {@code [x]} of {@code routes[x]}.
     */
    private static final Pattern NAMED_SUBSCRIPT = Pattern.compile("\\[([^.\\[\\]]*[^.\\[\\]0-9][^.\\[\\]]*)]");

    /**
     * How many keys are kept parsed. An application reads a limited set of keys again and again, so this is only reached
     * when keys are made up at runtime, and then the parsed keys are dropped and the ones still in use are parsed again.
     */
    private static final int MAX_PARSED_KEYS = 1024;

    /**
     * The longest key that is kept parsed. The keys an application is configured with are far shorter; without a limit,
     * long keys made up at runtime could fill the heap before {@link #MAX_PARSED_KEYS} of them are reached.
     */
    private static final int MAX_PARSED_KEY_LENGTH = 256;

    /**
     * The segments of the dotted keys read before. They depend on the key alone and not on what the config holds, so a
     * change to the config, to a map or list in it or to the environment never makes them stale.
     */
    private final Map<String, String[]> parsedKeys = new ConcurrentHashMap<>();
    protected ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
    protected ConfigurableConversionService conversionService = new DefaultConversionService();
    private volatile SystemEnvironmentIndex systemEnvironment = new SystemEnvironmentIndex(System.getenv());

    protected NavigableMap configMap = new NavigableMap() {

        /**
         * The texts the merge in progress has resolved, by the full name of the entry and the text. The merge writes one
         * entry under several keys: a dotted key under the whole key and in its nested map, and a list element in its
         * list in the nested map, in its list under the flat key and under its indexed key. Every write takes one value,
         * even for {@code ${random.uuid}}. A value written below a subscript, {@code db.host} of
         * {@code rows[0].db.host}, is written again into its element as it was resolved, so each resolved text is also
         * recorded as resolved for its entry, and an escaped placeholder kept as text is not resolved a second time.
         */
        private Map<List<String>, String> resolvedTexts;

        @Override
        public void merge(Map sourceMap, boolean parseFlatKeys) {
            resolvedTexts = new HashMap<>();
            try {
                super.merge(sourceMap, parseFlatKeys);
            } finally {
                resolvedTexts = null;
            }
        }

        /**
         * Resolves the placeholders in a value before it is written: in a string, in the strings of a list, through
         * the maps and lists it holds, and in a map written under an indexed key, {@code rows[0]}, which is written into
         * its list as it is. A map written under a plain key is merged entry by entry, through this method.
         */
        @Override
        protected void mergeMapEntry(NavigableMap rootMap, String path, NavigableMap targetMap, String sourceKey,
                Object sourceValue, boolean parseFlatKeys, boolean isNestedSet) {
            Object value = sourceValue;
            if (sourceValue instanceof CharSequence || sourceValue instanceof List ||
                    (sourceValue instanceof Map && isIndexed(sourceKey))) {
                // the full name of the entry, also for a value written below a subscript into its element, db.host of rows[0]
                List<String> targetPath = targetMap.getPath();
                value = resolved(targetPath.isEmpty() ? sourceKey : String.join(".", targetPath) + '.' + sourceKey, sourceValue);
            }
            super.mergeMapEntry(rootMap, path, targetMap, sourceKey, value, parseFlatKeys, isNestedSet);
        }

        private boolean isIndexed(String sourceKey) {
            int subscriptStart = sourceKey.indexOf('[');
            return subscriptStart > -1 && sourceKey.indexOf(']') > subscriptStart;
        }

        /**
         * The value with the placeholders in its strings resolved, through the lists and maps it holds. A list or map
         * holding no placeholder is the one given, and any other is a copy of the same kind, so the property source
         * keeps what it holds.
         */
        @SuppressWarnings("unchecked")
        private Object resolved(String name, Object value) {
            if (value instanceof CharSequence) {
                return resolvedText(name, value.toString());
            }
            if (value instanceof List) {
                List<?> list = (List<?>) value;
                List<Object> resolved = null;
                for (int i = 0; i < list.size(); i++) {
                    Object element = resolved(name + '[' + i + ']', list.get(i));
                    if (resolved == null && !Objects.equals(element, list.get(i))) {
                        resolved = new ArrayList<>(list);
                    }
                    if (resolved != null) {
                        resolved.set(i, element);
                    }
                }
                return resolved != null ? resolved : list;
            }
            if (value instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) value;
                Map<Object, Object> resolved = null;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    Object element = resolved(name + '.' + entry.getKey(), entry.getValue());
                    if (resolved == null && !Objects.equals(element, entry.getValue())) {
                        resolved = map instanceof NavigableMap ? (Map<Object, Object>) (Map<?, ?>) ((NavigableMap) map).clone() : new LinkedHashMap<>(map);
                    }
                    if (resolved != null) {
                        resolved.put(entry.getKey(), element);
                    }
                }
                return resolved != null ? resolved : map;
            }
            return value;
        }

        private String resolvedText(String name, String text) {
            if (resolvedTexts == null) {
                return resolvePlaceholders(text);
            }
            String entry = entryName(name);
            String resolved = resolvedTexts.computeIfAbsent(Arrays.asList(entry, text), key -> resolvePlaceholders(text));
            resolvedTexts.putIfAbsent(Arrays.asList(entry, resolved), resolved);
            return resolved;
        }

        /**
         * The name with each key in brackets that is not an index and holds no dot written as a part of a dotted name.
         * {@code routes[x]} names the entry {@code x} of the map {@code routes}, and an element of a list from
         * application.yml holds it under both names, so both take one resolution. A key with a dot, {@code [a.b]}, stays
         * in its brackets, so it is not taken for the entry {@code b} of a map {@code a}.
         */
        private String entryName(String name) {
            return name.indexOf('[') < 0 ? name : NAMED_SUBSCRIPT.matcher(name).replaceAll(".$1");
        }
    };

    @Override
    public int hashCode() {
        return configMap.hashCode();
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof NavigableMapConfig) {
            return this.configMap.equals(((NavigableMapConfig) obj).configMap);
        }
        return false;
    }

    @Override
    public String toString() {
        return configMap.toString();
    }

    @Override
    public Object getAt(Object key) {
        return get(key);
    }

    @Override
    public void setAt(Object key, Object value) {
        configMap.put(key.toString(), value);
    }

    @Override
    public int size() {
        return configMap.size();
    }

    @Override
    public boolean isEmpty() {
        return configMap.isEmpty();
    }

    @Override
    public boolean containsKey(Object key) {
        return containsProperty(key.toString());
    }

    @Override
    public boolean containsValue(Object value) {
        return configMap.containsValue(value);
    }

    @Override
    public Object get(Object key) {
        return configMap.getProperty(key.toString());
    }

    @Override
    public Object put(String key, Object value) {
        return configMap.put(key, value);
    }

    @Override
    public Object remove(Object key) {
        return configMap.remove(key);
    }

    @Override
    public void putAll(Map<? extends String, ?> m) {
        configMap.putAll(m);
    }

    @Override
    public void clear() {
        configMap.clear();
    }

    @Override
    public Set<String> keySet() {
        return configMap.keySet();
    }

    @Override
    public Collection<Object> values() {
        return configMap.values();
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
        return configMap.entrySet();
    }

    @Override
    @Deprecated
    public Map<String, Object> flatten() {
        if (LOG.isWarnEnabled()) {
            LOG.warn("A plugin or your application called the flatten() method which can degrade startup performance");
        }
        return configMap;
    }

    @Override
    public Properties toProperties() {
        return configMap.toProperties();
    }

    @Override
    public Object navigate(String... path) {
        return configMap.navigate(path);
    }

    @Override
    public Config merge(Map<String, Object> toMerge) {
        configMap.merge(toMerge, true);
        return this;
    }

    public Object asType(Class c) {
        if (c == Boolean.class || c == boolean.class) return false;
        return null;
    }

    @Override
    public Iterator<Entry<String, Object>> iterator() {
        return DefaultGroovyMethods.iterator(configMap);
    }

    @Override
    public boolean containsProperty(String key) {
        return getProperty(key, Object.class) != null;
    }

    @Override
    public String getProperty(String key) {
        return getProperty(key, String.class);
    }

    @Override
    public String getProperty(String key, String defaultValue) {
        return getProperty(key, String.class, defaultValue);
    }

    @Override
    public <T> T getProperty(String key, Class<T> targetType) {
        return getProperty(key, targetType, null);
    }

    @Override
    public <T> T getProperty(String key, Class<T> targetType, T defaultValue, List<T> allowedValues) {
        T value = getProperty(key, targetType, defaultValue);
        if (!allowedValues.contains(value)) {
            throw new GrailsConfigurationException("Invalid configuration value [$value] for key [${key}]. Possible values $allowedValues");
        }
        return value;
    }

    /**
     * Reads the process environment again, so that a variable installed after this config was
     * created, as a test can do reflectively, is seen by the lookups that follow.
     */
    void refreshSystemEnvironment() {
        systemEnvironment = new SystemEnvironmentIndex(System.getenv());
    }

    /**
     * Indexes the given environment as the JVM of the given operating system would hold it, so that a test can
     * exercise the names Windows matches regardless of case on any machine.
     */
    void refreshSystemEnvironment(Map<String, String> environment, boolean windows) {
        systemEnvironment = new SystemEnvironmentIndex(environment, windows);
    }

    @Override
    public <T> T getProperty(String key, Class<T> targetType, T defaultValue) {
        Object value = systemEnvironment.get(key);
        if (value == null) {
            value = getValueWithDotNotatedKeySupport(configMap, key);
        }
        if (value == null) {
            value = configMap.get(key);
        }
        if (value instanceof List && isWrittenByIndexedKeys(key, (List<?>) value)) {
            value = withPlainMaps((List<?>) value);
        }

        return convertValueIfNecessary(value, targetType, defaultValue);
    }

    private Map<Object, Object> convertToMap(NavigableMap from, IdentityHashMap<NavigableMap, Map<Object, Object>> cache) {
        if (cache.containsKey(from)) {
            return cache.get(from);
        }
        final Map<Object, Object> to = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry: from.entrySet()) {
            if (entry.getValue() instanceof NavigableMap) {
                to.put(entry.getKey(), convertToMap((NavigableMap) entry.getValue(), cache));
            } else if (entry.getValue() instanceof List) {
                List<Object> newList = new ArrayList<>();
                for (Object o: (List<?>) entry.getValue()) {
                    if (o instanceof NavigableMap) {
                        newList.add(convertToMap((NavigableMap) o, cache));
                    } else {
                        newList.add(o);
                    }
                }
                to.put(entry.getKey(), newList);
            } else {
                to.put(entry.getKey(), entry.getValue());
            }
        }
        cache.put(from, to);
        return to;
    }

    /**
     * Whether the list holds a nested map for an element that indexed keys alone wrote, {@code rows[0].name}. The flat
     * key of such a list holds the plain maps the subscripts wrote, which getProperty gave before the nested maps held
     * the list. A list from application.yml, or merged as a list, holds its nested maps under the flat key too, and is
     * given as it is held, as before.
     */
    private boolean isWrittenByIndexedKeys(String key, List<?> list) {
        if (!holdsNavigableMap(list)) {
            return false;
        }
        Object flat = configMap.get(key);
        return flat instanceof List && !holdsNavigableMap((List<?>) flat);
    }

    /**
     * The list with its maps as plain maps, as getProperty gives a map, whatever type the list is read as.
     */
    private List<Object> withPlainMaps(List<?> list) {
        final IdentityHashMap<NavigableMap, Map<Object, Object>> cache = new IdentityHashMap<>();
        final List<Object> converted = new ArrayList<>(list.size());
        for (Object o: list) {
            converted.add(o instanceof NavigableMap ? convertToMap((NavigableMap) o, cache) : o);
        }
        return converted;
    }

    private static boolean holdsNavigableMap(List<?> list) {
        for (Object o: list) {
            if (o instanceof NavigableMap) {
                return true;
            }
        }
        return false;
    }

    private ConfigObject convertPropsToMap(ConfigObject config) {
        for (Map.Entry<String, Object> entry: (Set<Map.Entry<String, Object>>) config.entrySet()) {
            final IdentityHashMap<NavigableMap, Map<Object, Object>> cache = new IdentityHashMap<>();
            if (entry.getValue() instanceof NavigableMap) {
                config.setProperty(entry.getKey(), convertToMap((NavigableMap) entry.getValue(), cache));
            } else if (entry.getValue() instanceof List) {
                final List<Object> newList = new ArrayList<>();
                for (Object o: (List<?>) entry.getValue()) {
                    if (o instanceof NavigableMap) {
                        newList.add(convertToMap((NavigableMap) o, cache));
                    } else {
                        newList.add(o);
                    }
                }
                config.setProperty(entry.getKey(), newList);
            }
        }
        return config;
    }

    private <T> T convertValueIfNecessary(Object originalValue, Class<T> targetType, T defaultValue) {
        if (originalValue != null) {
            if (targetType.isInstance(originalValue)) {
                if (originalValue instanceof NavigableMap && targetType.equals(Map.class)) {
                    final IdentityHashMap<NavigableMap, Map<Object, Object>> cache = new IdentityHashMap<>();
                    return (T) convertToMap((NavigableMap) originalValue, cache);
                } else {
                    return (T) originalValue;
                }
            } else {
                if (!(originalValue instanceof NavigableMap) || Map.class.isAssignableFrom(targetType)) {
                    try {
                        T value = conversionService.convert(originalValue, targetType);
                        if (value instanceof ConfigObject) {
                            convertPropsToMap((ConfigObject) value);
                        }
                        return DefaultGroovyMethods.asBoolean(value) ? value : defaultValue;
                    } catch (ConversionException e) {
                        if (targetType.isEnum()) {
                            String stringValue = originalValue.toString();
                            try {
                                T value = (T) toEnumValue(targetType, stringValue);
                                return value;
                            } catch (Throwable e2) {
                                // ignore e2 and throw original
                            }
                        }
                    }
                }
            }
        }
        return defaultValue;
    }

    private Object toEnumValue(Class targetType, String stringValue) {
        return Enum.valueOf(targetType, stringValue.toUpperCase());
    }

    @Override
    public String getRequiredProperty(String key) throws IllegalStateException {
        String value = getProperty(key);
        if (GrailsStringUtils.isBlank(value)) {
            throw new IllegalStateException("Value for key [" + key + "] cannot be resolved");
        }
        return value;
    }

    @Override
    public <T> T getRequiredProperty(String key, Class<T> targetType) throws IllegalStateException {
        T value = getProperty(key, targetType);
        if (value == null) {
            throw new IllegalStateException("Value for key [" + key + "] cannot be resolved");
        }
        return value;
    }

    public static class ClassConversionException extends ConversionException {

        public ClassConversionException(Class<?> actual, Class<?> expected) {
            super(String.format("Actual type %s is not assignable to expected type %s", actual.getName(), expected.getName()));
        }

        public ClassConversionException(String actual, Class<?> expected, Exception ex) {
            super(String.format("Could not find/load class %s during attempt to convert to %s", actual, expected.getName()), ex);
        }
    }

    /**
     * Resolves dot notated getProperty calls on a config object so that injected environmental variables
     * are properly resolved the same as Groovy's dot notation.
     *
     * @param configMap NavigableMap
     * @param key       identifies NavigableMap value to retrieve
     * @return the property value associated with the key
     */
    private Object getValueWithDotNotatedKeySupport(NavigableMap configMap, String key) {
        if (key == null || configMap == null) {
            return null;
        }

        // a long key is split as it is walked, so that nothing past its first missing segment is read or kept
        String[] segments = key.length() > MAX_PARSED_KEY_LENGTH ? null : segmentsOf(key);
        Object value = null;
        boolean storedKeyRead = false;
        int start = 0;
        for (int i = 0; segments == null || i < segments.length; i++) {
            String segment;
            if (segments != null) {
                segment = segments[i];
            } else {
                start = segmentStart(key, start);
                if (start == key.length()) {
                    break;
                }
                int end = segmentEnd(key, start);
                segment = key.substring(start, end);
                start = end;
            }
            Object parent = i == 0 ? configMap : value;
            // a value a nested map holds is read at once; any other kind of map, a subclass of NavigableMap included,
            // may create an entry it is asked for, so it is asked whether it holds the key first
            value = parent.getClass() == NavigableMap.class ? ((NavigableMap) parent).get(segment) : null;
            if (value == null) {
                if (parent instanceof Map<?, ?> map && map.containsKey(segment)) {
                    value = map.get(segment);
                } else {
                    value = elementOf(parent, segment);
                    if (value != null && !storedKeyRead) {
                        // a full key stored as written, such as one put as server.ports[1], wins over the element
                        Object stored = configMap.get(key);
                        if (stored != null) {
                            return stored;
                        }
                        storedKeyRead = true;
                    }
                }
            }
            if (value == null) {
                return null;
            }
        }
        return value;
    }

    /**
     * The parts of the key between its dots, without the empty ones.
     */
    private String[] segmentsOf(String key) {
        String[] segments = parsedKeys.get(key);
        if (segments == null) {
            segments = parse(key);
            if (parsedKeys.size() >= MAX_PARSED_KEYS) {
                parsedKeys.clear();
            }
            parsedKeys.put(key, segments);
        }
        return segments;
    }

    private static String[] parse(String key) {
        List<String> segments = new ArrayList<>();
        int start = segmentStart(key, 0);
        while (start < key.length()) {
            int end = segmentEnd(key, start);
            segments.add(key.substring(start, end));
            start = segmentStart(key, end);
        }
        return segments.toArray(new String[0]);
    }

    /**
     * Where the next segment that is not empty starts, or the length of the key if there is none.
     */
    private static int segmentStart(String key, int from) {
        int start = from;
        while (start < key.length() && key.charAt(start) == '.') {
            start++;
        }
        return start;
    }

    private static int segmentEnd(String key, int start) {
        int end = key.indexOf('.', start);
        return end < 0 ? key.length() : end;
    }

    private static Object childOf(Object value, String segment) {
        if (value instanceof Map<?, ?> map && map.containsKey(segment)) {
            return map.get(segment);
        }
        return elementOf(value, segment);
    }

    /**
     * The element of a list a segment of a key names: the element at a whole-number segment, as Spring Boot reads
     * {@code server.ports.0}, or, for a segment with an index after a name, {@code ports[0]}, the element of the list
     * under {@code ports} in a map that holds no key of that name itself. A whole number with a leading zero, such as
     * {@code 01}, is not an index, as in Spring Boot. Anything else below a value that is not a map, such as a child
     * of a scalar, does not exist. A key stored as written is read before the element it names.
     */
    private static Object elementOf(Object value, String segment) {
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            int bracket = segment.indexOf('[');
            if (bracket > 0 && segment.endsWith("]")) {
                Object child = map.get(segment.substring(0, bracket));
                for (String index : segment.substring(bracket + 1, segment.length() - 1).split("\\]\\[", -1)) {
                    child = childOf(child, index);
                    if (child == null) {
                        return null;
                    }
                }
                return child;
            }
            return null;
        }
        if (value instanceof List<?> list) {
            int index = listIndex(segment);
            return index >= 0 && index < list.size() ? list.get(index) : null;
        }
        return null;
    }

    private static int listIndex(String segment) {
        if (segment.isEmpty() || segment.length() > 9 || (segment.length() > 1 && segment.charAt(0) == '0')) {
            return -1;
        }
        for (int i = 0; i < segment.length(); i++) {
            if (!Character.isDigit(segment.charAt(i))) {
                return -1;
            }
        }
        return Integer.parseInt(segment);
    }

    /**
     * The process environment as it stood when this config was created, indexed so that a key no
     * variable can match is answered without allocating.
     * <p>
     * A key matches a variable in any of the spellings Spring's {@code SystemEnvironmentPropertySource}
     * accepts: as written, with dots replaced by underscores, with hyphens replaced by underscores,
     * with both replaced, and the upper-cased form of each. Every one of those spellings has the same
     * canonical name, so a key whose canonical name belongs to no variable cannot match and is
     * rejected without probing: the hash of its canonical name is computed over its characters and
     * looked up among the hashes of the variables' canonical names. Only a key whose hash is present
     * builds the canonical name for the exact check and then runs the spelling-by-spelling resolution,
     * which keeps the precedence between spellings as it was.
     * <p>
     * The environment of a running JVM cannot change, so one snapshot per config instance is exact;
     * {@link #refreshSystemEnvironment()} takes a new one for a test that installs variables
     * reflectively. The memory it takes is proportional to the number of environment variables, not
     * to the size of the configuration or to the number of keys looked up.
     */
    private static final class SystemEnvironmentIndex {

        /**
         * {@code System.getenv(String)} matches a variable name case-insensitively on Windows, where
         * the operating system does, and exactly everywhere else. The snapshot keeps that contract.
         */
        private static final boolean IS_WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

        private final Map<String, String> variables;
        private final Set<String> canonicalNames;
        private final int[] canonicalHashes;

        /**
         * How the JVM compares variable names on Windows: each character upper-cased, and nothing else. That keeps names
         * that {@link String#CASE_INSENSITIVE_ORDER} would merge apart, such as {@code CONFIG_ID} and {@code CONFIG_İD}
         * (U+0130), because it also lower-cases and so reads the dotted capital I as an {@code i}.
         */
        private static final Comparator<String> WINDOWS_NAME_ORDER = (first, second) -> {
            int length = Math.min(first.length(), second.length());
            for (int i = 0; i < length; i++) {
                char a = first.charAt(i);
                char b = second.charAt(i);
                if (a != b) {
                    a = Character.toUpperCase(a);
                    b = Character.toUpperCase(b);
                    if (a != b) {
                        return a - b;
                    }
                }
            }
            return first.length() - second.length();
        };

        SystemEnvironmentIndex(Map<String, String> environment) {
            this(environment, IS_WINDOWS);
        }

        SystemEnvironmentIndex(Map<String, String> environment, boolean windows) {
            this.variables = windows ? new TreeMap<>(WINDOWS_NAME_ORDER) : HashMap.newHashMap(environment.size());
            this.variables.putAll(environment);
            this.canonicalNames = HashSet.newHashSet(variables.size());
            for (String name : variables.keySet()) {
                canonicalNames.add(canonicalName(name));
            }
            this.canonicalHashes = canonicalNames.stream().mapToInt(String::hashCode).sorted().toArray();
        }

        String get(String key) {
            if (key == null || !mayMatch(key)) {
                return null;
            }
            return variables.get(resolvePropertyName(key));
        }

        /**
         * Whether the canonical name of the key belongs to a variable. The name's hash is computed
         * over the key's characters without building the name, and only a key whose hash is present
         * builds it for the exact check. A character above ASCII can upper-case to more than one
         * character, as {@code ß} does, so a key that contains one takes the exact check directly.
         */
        private boolean mayMatch(String key) {
            int hash = 0;
            for (int i = 0, length = key.length(); i < length; i++) {
                char c = key.charAt(i);
                if (c > 127) {
                    return canonicalNames.contains(canonicalName(key));
                }
                if (c == '.' || c == '-') {
                    c = '_';
                } else if (c >= 'a' && c <= 'z') {
                    c = (char) (c - ('a' - 'A'));
                }
                hash = 31 * hash + c;
            }
            return Arrays.binarySearch(canonicalHashes, hash) >= 0 && canonicalNames.contains(canonicalName(key));
        }

        private static String canonicalName(String name) {
            return name.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
        }

        private String resolvePropertyName(String name) {
            String resolvedName = checkPropertyName(name);
            if (resolvedName != null) {
                return resolvedName;
            }
            String uppercasedName = name.toUpperCase(Locale.ROOT);
            if (!name.equals(uppercasedName)) {
                resolvedName = checkPropertyName(uppercasedName);
                if (resolvedName != null) {
                    return resolvedName;
                }
            }
            return name;
        }

        private String checkPropertyName(String name) {
            // Check name as-is
            if (variables.containsKey(name)) {
                return name;
            }
            // Check name with just dots replaced
            String noDotName = name.replace('.', '_');
            if (!name.equals(noDotName) && variables.containsKey(noDotName)) {
                return noDotName;
            }
            // Check name with just hyphens replaced
            String noHyphenName = name.replace('-', '_');
            if (!name.equals(noHyphenName) && variables.containsKey(noHyphenName)) {
                return noHyphenName;
            }
            // Check name with dots and hyphens replaced
            String noDotNoHyphenName = noDotName.replace('-', '_');
            if (!noDotName.equals(noDotNoHyphenName) && variables.containsKey(noDotNoHyphenName)) {
                return noDotNoHyphenName;
            }
            // Give up
            return null;
        }
    }
}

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
package grails.plugins.metadata

import groovy.transform.CompileStatic
import groovy.transform.EqualsAndHashCode

/**
 * The metadata of one Grails plugin, as its {@link GrailsPluginDescriptor} declares it and the compiler
 * publishes it in {@code META-INF/grails/plugins/<name>/plugin.json}. Class names are symbolic, so
 * tools read a plugin without loading it or its dependencies, and discovery filters and orders plugins
 * without creating them.
 *
 * @since 10.0
 */
@CompileStatic
@EqualsAndHashCode
final class PluginDefinition {

    static final String FORMAT_VERSION = '1'
    static final int SCHEMA_VERSION = 1

    /** The {@code ${plugin.version}} placeholder a version range may use for the plugin's own version. */
    static final String PLUGIN_VERSION_PLACEHOLDER = '${plugin.version}'

    /** The {@code ${grails.version}} placeholder a version range may use for the Grails version compiled against. */
    static final String GRAILS_VERSION_PLACEHOLDER = '${grails.version}'

    /**
     * The key of the generated auto-configuration in {@code plugin.json}, and the attribute the compiler
     * passes it under to {@link #fromDeclaration}: it is not an attribute of the annotation.
     */
    static final String AUTO_CONFIGURATION_ATTRIBUTE = 'autoConfiguration'

    private static final String GRAILS_PLUGIN_SUFFIX = 'GrailsPlugin'

    /** The ordering keys of earlier descriptors, which are errors rather than aliases, with their replacements. */
    private static final Map<String, String> REMOVED_ORDER_KEYS = [loadAfter: 'after', loadBefore: 'before']

    public static final String CAPABILITY_PREFIX = 'capability:'

    final String pluginName
    final String pluginVersion
    final String grailsVersionRange
    final String pluginClass
    /**
     * The generated auto-configuration that holds the plugin's {@code beans} block (its sibling), or
     * {@code null} when the plugin has none.
     */
    final String autoConfiguration
    /**
     * Explicit Spring Boot {@code @AutoConfiguration} classes declared on {@code @GrailsPluginDescriptor}.
     */
    final List<String> autoConfigurations
    final List<String> provides
    final List<String> requires
    final List<String> after
    final List<String> before
    final List<String> evict
    final List<String> observe
    final List<String> environmentsIncludes
    final List<String> environmentsExcludes
    final List<String> watchedResources
    final List<String> basePackages
    final List<String> pluginExcludes
    final List<String> providedArtefacts
    final Map<String, List<String>> artefactsByType
    final Map<String, String> dependsOn

    /** Mutable declaration inputs. Building takes an immutable, normalized snapshot. */
    static final class Builder {
        String pluginName
        String pluginVersion
        String grailsVersion
        String grailsVersionRange
        String pluginClass
        String autoConfiguration
        List<String> autoConfigurations
        List<String> provides
        List<String> requires
        List<String> after
        List<String> before
        List<String> evict
        List<String> observe
        List<String> environmentsIncludes
        List<String> environmentsExcludes
        List<String> watchedResources
        List<String> basePackages
        List<String> pluginExcludes
        List<String> providedArtefacts
        Map<String, List<String>> artefactsByType
        Map<String, String> dependsOn

        PluginDefinition build() {
            new PluginDefinition(this)
        }
    }

    private PluginDefinition(Builder source) {
        pluginName = normalizePluginName(source.pluginName)
        if (!(pluginName ==~ /[A-Za-z0-9][A-Za-z0-9._-]*/) || pluginName.contains('..')) {
            throw new IllegalArgumentException("Invalid Grails plugin name '${source.pluginName}'")
        }
        pluginClass = source.pluginClass?.trim() ?: null
        if (!pluginClass) {
            throw new IllegalArgumentException("Grails plugin '${pluginName}' names no plugin class")
        }
        pluginVersion = source.pluginVersion?.trim() ?: null
        String buildGrailsVersion = source.grailsVersion?.trim() ?: null
        grailsVersionRange = resolveVersion(source.grailsVersionRange?.trim(), buildGrailsVersion, null)
        autoConfiguration = source.autoConfiguration?.trim() ?: null
        autoConfigurations = copyEntries(source.autoConfigurations)
        provides = copyEntries(source.provides)
        requires = copyEntries(source.requires)
        after = orderRefs(source.after)
        before = orderRefs(source.before)
        observe = names(source.observe)
        evict = names(source.evict)
        environmentsIncludes = copyEntries(source.environmentsIncludes)
        environmentsExcludes = copyEntries(source.environmentsExcludes)
        watchedResources = copyEntries(source.watchedResources)
        basePackages = copyEntries(source.basePackages)
        pluginExcludes = copyEntries(source.pluginExcludes)
        String sourcePath = pluginExcludes.find { String pattern ->
            pattern.startsWith('grails-app/') || pattern.startsWith('src/') || pattern.contains('.')
        }
        if (sourcePath) {
            throw new IllegalArgumentException("Plugin ${pluginName} excludes '${sourcePath}', which is not a pattern of " +
                    "artefact class names: pluginExcludes are Ant patterns of class names, such as 'com/example/demo/**'")
        }
        providedArtefacts = copyEntries(source.providedArtefacts)

        Map<String, String> dependencies = new LinkedHashMap<>()
        source.dependsOn?.each { String name, String constraint ->
            String normalized = normalizePluginName(name)
            if (normalized) {
                dependencies.put(normalized, resolveVersion(constraint?.trim(), buildGrailsVersion, '*') ?: '*')
            }
        }
        dependsOn = Collections.unmodifiableMap(dependencies)

        Map<String, List<String>> typed = new TreeMap<>()
        source.artefactsByType?.each { String type, List<String> entries ->
            List<String> included = copyEntries(entries)
            if (type?.trim() && included) {
                typed.put(type.trim(), included)
            }
        }
        artefactsByType = Collections.unmodifiableMap(typed)
    }

    /**
     * All Spring Boot auto-configuration classes owned by this plugin: its generated {@code beans} sibling
     * (if any) followed by any explicitly declared {@code autoConfigurations}.
     */
    List<String> getAllAutoConfigurations() {
        Set<String> all = new LinkedHashSet<>()
        if (autoConfiguration) {
            all.add(autoConfiguration)
        }
        all.addAll(autoConfigurations)
        List.copyOf(all)
    }

    /**
     * The artefact classes the plugin contributes: those compiled with it, by type, and those its
     * descriptor names in {@code providedArtefacts}.
     */
    List<String> getProvidedClasses() {
        Set<String> classes = new LinkedHashSet<>()
        artefactsByType.values().each { List<String> names -> classes.addAll(names) }
        classes.addAll(providedArtefacts)
        List.copyOf(classes)
    }

    /**
     * The plugins this plugin is ordered after, when they are present: those it depends on, then those its
     * {@code after} names. A dependency is also an ordering: a plugin cannot build on one that comes later.
     */
    List<String> getOrderedAfter() {
        Set<String> names = new LinkedHashSet<>(dependsOn.keySet())
        names.addAll(after)
        List.copyOf(names)
    }

    private String resolveVersion(String value, String buildGrailsVersion, String unknownFallback) {
        if (!value) {
            return null
        }
        String resolved = value
        if (resolved.contains(PLUGIN_VERSION_PLACEHOLDER)) {
            if (!pluginVersion) {
                return unknownFallback
            }
            resolved = resolved.replace(PLUGIN_VERSION_PLACEHOLDER, pluginVersion)
        }
        if (resolved.contains(GRAILS_VERSION_PLACEHOLDER)) {
            if (!buildGrailsVersion) {
                return unknownFallback
            }
            resolved = resolved.replace(GRAILS_VERSION_PLACEHOLDER, buildGrailsVersion)
        }
        resolved
    }

    static PluginDefinition fromDeclaration(
            String pluginClass,
            Map<String, Object> attributes,
            String pluginVersion,
            String defaultGrailsVersion,
            Map<String, List<String>> artefactsByType) {
        fromDeclaration(pluginClass, attributes, pluginVersion, null, defaultGrailsVersion, artefactsByType)
    }

    static PluginDefinition fromDeclaration(
            String pluginClass,
            Map<String, Object> attributes,
            String pluginVersion,
            String grailsVersion,
            String defaultGrailsVersion,
            Map<String, List<String>> artefactsByType) {
        Builder builder = new Builder()
        builder.pluginClass = pluginClass
        builder.pluginName = deriveName(pluginClass, (String) attributes.get('name'))
        builder.pluginVersion = pluginVersion
        builder.grailsVersion = grailsVersion
        builder.grailsVersionRange = ((String) attributes.get('grailsVersion'))?.trim() ?: defaultGrailsVersion
        builder.autoConfiguration = (String) attributes.get(AUTO_CONFIGURATION_ATTRIBUTE)
        builder.autoConfigurations = list(attributes, 'autoConfigurations')
        builder.provides = list(attributes, 'provides')
        builder.requires = list(attributes, 'requires')
        builder.after = list(attributes, 'after')
        builder.before = list(attributes, 'before')
        builder.evict = list(attributes, 'evict')
        builder.observe = list(attributes, 'observe')
        builder.environmentsIncludes = list(attributes, 'environmentsIncludes')
        builder.environmentsExcludes = list(attributes, 'environmentsExcludes')
        builder.watchedResources = list(attributes, 'watchedResources')
        builder.basePackages = list(attributes, 'basePackages')
        builder.pluginExcludes = list(attributes, 'pluginExcludes')
        builder.providedArtefacts = list(attributes, 'providedArtefacts')
        builder.dependsOn = parseDependencies(list(attributes, 'dependsOn'))
        builder.artefactsByType = artefactsByType ?: [:]
        builder.build()
    }

    @SuppressWarnings('unchecked')
    private static List<String> list(Map<String, Object> attributes, String name) {
        (List<String>) attributes.get(name) ?: List.<String>of()
    }

    /**
     * Derives the default {@code grailsVersion} compatibility range from the Grails version a plugin
     * is compiled against: the major line ({@code >=<major>.0.0-0}, for example {@code >=10.0.0-0} for
     * {@code 10.0.3} or {@code 10.0.0-SNAPSHOT}), so a plugin built on one patch or milestone works
     * across the entire major line unless it explicitly declares a stricter floor.
     */
    static String defaultGrailsVersionRange(String grailsVersion) {
        String trimmed = grailsVersion?.trim()
        if (!trimmed) {
            return null
        }
        int dot = trimmed.indexOf('.')
        String majorPart = dot > 0 ? trimmed.substring(0, dot) : trimmed
        int dash = majorPart.indexOf('-')
        if (dash > 0) {
            majorPart = majorPart.substring(0, dash)
        }
        if (!majorPart.isEmpty() && majorPart.chars().allMatch { int ch -> Character.isDigit(ch) }) {
            return ">=${majorPart}.0.0-0"
        }
        ">=${trimmed}"
    }

    static String deriveName(String pluginClass, String declaredName) {
        if (declaredName?.trim()) {
            return normalizePluginName(declaredName)
        }
        String simpleName = pluginClass.substring(pluginClass.lastIndexOf('.') + 1)
        simpleName = simpleName.substring(simpleName.lastIndexOf('$') + 1)
        if (simpleName.endsWith(GRAILS_PLUGIN_SUFFIX) && simpleName.length() > GRAILS_PLUGIN_SUFFIX.length()) {
            simpleName = simpleName.substring(0, simpleName.length() - GRAILS_PLUGIN_SUFFIX.length())
        }
        if (simpleName.length() > 1 && Character.isUpperCase(simpleName.charAt(0)) && Character.isUpperCase(simpleName.charAt(1))) {
            return simpleName
        }
        Character.toLowerCase(simpleName.charAt(0)).toString() + simpleName.substring(1)
    }

    static Map<String, String> parseDependencies(Iterable<String> declarations) {
        Map<String, String> dependencies = new LinkedHashMap<>()
        for (String declaration : declarations) {
            String spec = declaration?.trim()
            if (spec) {
                int separator = spec.indexOf(':')
                String name = separator < 0 ? spec : spec.substring(0, separator).trim()
                if (name) {
                    dependencies.put(name, separator < 0 ? '*' : spec.substring(separator + 1).trim() ?: '*')
                }
            }
        }
        dependencies
    }

    /**
     * Reads a UTF-8 {@code plugin.json} descriptor, falling back to {@code plugin.properties}
     * for preview plugins (such as {@code asset-pipeline-grails}) compiled before {@code plugin.json}.
     * The caller owns the reader.
     */
    static PluginDefinition read(String importedName, Reader reader) {
        String content = reader.text
        String trimmed = content.trim()
        if (trimmed.startsWith('{')) {
            return fromJson(importedName, trimmed)
        }
        Properties values = new Properties()
        values.load(new StringReader(content))
        fromProperties(importedName, values)
    }

    @SuppressWarnings('unchecked')
    static PluginDefinition fromJson(String importedName, String json) {
        Object parsed = new JsonParser(json).parseObject()
        Map<String, Object> root = (Map<String, Object>) parsed
        Object schemaVal = root.containsKey('schemaVersion') ? root.get('schemaVersion') : SCHEMA_VERSION
        if (String.valueOf(schemaVal) != FORMAT_VERSION) {
            throw new IllegalArgumentException("Unsupported plugin descriptor format ${schemaVal} for ${importedName}")
        }
        REMOVED_ORDER_KEYS.each { String removed, String replacement ->
            if (root.containsKey(removed)) {
                throw new IllegalArgumentException("The descriptor of Grails plugin ${importedName} declares '${removed}', " +
                        "which Grails 10 no longer reads: rebuild the plugin with '${replacement}' on @GrailsPluginDescriptor")
            }
        }
        Builder builder = new Builder()
        builder.pluginName = stringVal(root.get('name')) ?: importedName
        if (importedName && normalizePluginName(builder.pluginName) != normalizePluginName(importedName)) {
            throw new IllegalArgumentException("Plugin ${importedName} declares a conflicting name ${builder.pluginName}")
        }
        builder.pluginClass = stringVal(root.get('class'))
        builder.pluginVersion = stringVal(root.get('version'))
        builder.grailsVersionRange = stringVal(root.get('grailsVersion'))
        builder.autoConfiguration = stringVal(root.get(AUTO_CONFIGURATION_ATTRIBUTE))
        builder.autoConfigurations = stringList(root.get('autoConfigurations'))
        builder.provides = stringList(root.get('provides'))
        builder.requires = stringList(root.get('requires'))
        builder.after = stringList(root.get('after'))
        builder.before = stringList(root.get('before'))
        builder.evict = stringList(root.get('evict'))
        builder.observe = stringList(root.get('observe'))
        Object envsObj = root.get('environments')
        if (envsObj instanceof Map) {
            Map<String, Object> envs = (Map<String, Object>) envsObj
            builder.environmentsIncludes = stringList(envs.get('includes'))
            builder.environmentsExcludes = stringList(envs.get('excludes'))
        }
        builder.watchedResources = stringList(root.get('watchedResources'))
        builder.basePackages = stringList(root.get('basePackages'))
        builder.pluginExcludes = stringList(root.get('pluginExcludes'))
        builder.providedArtefacts = stringList(root.get('providedArtefacts'))
        Map<String, String> deps = new LinkedHashMap<>()
        Object depsObj = root.get('dependsOn')
        if (depsObj instanceof Map) {
            ((Map<String, Object>) depsObj).each { String k, Object v ->
                deps.put(k, v != null ? String.valueOf(v) : '*')
            }
        }
        builder.dependsOn = deps
        Map<String, List<String>> artefacts = new LinkedHashMap<>()
        Object artefactsObj = root.get('artefacts')
        if (artefactsObj instanceof Map) {
            ((Map<String, Object>) artefactsObj).each { String k, Object v ->
                artefacts.put(k, stringList(v))
            }
        }
        builder.artefactsByType = artefacts
        builder.build()
    }

    static PluginDefinition fromProperties(String importedName, Properties values) {
        String format = values.getProperty('format.version', FORMAT_VERSION).trim()
        if (format != FORMAT_VERSION) {
            throw new IllegalArgumentException("Unsupported plugin descriptor format ${format} for ${importedName}")
        }
        REMOVED_ORDER_KEYS.each { String removed, String replacement ->
            if (values.getProperty(removed) != null) {
                throw new IllegalArgumentException("The descriptor of Grails plugin ${importedName} declares '${removed}', " +
                        "which Grails 10 no longer reads: rebuild the plugin with '${replacement}' on @GrailsPluginDescriptor")
            }
        }
        Builder builder = new Builder()
        builder.pluginName = values.getProperty('name')?.trim() ?: importedName
        if (importedName && normalizePluginName(builder.pluginName) != normalizePluginName(importedName)) {
            throw new IllegalArgumentException("Plugin ${importedName} declares a conflicting name ${builder.pluginName}")
        }
        builder.pluginClass = values.getProperty('class')
        builder.pluginVersion = values.getProperty('version')
        builder.grailsVersionRange = values.getProperty('grailsVersion')
        builder.autoConfiguration = values.getProperty(AUTO_CONFIGURATION_ATTRIBUTE)
        builder.autoConfigurations = entries(values.getProperty('autoConfigurations'))
        builder.provides = entries(values.getProperty('provides'))
        builder.requires = entries(values.getProperty('requires'))
        builder.after = entries(values.getProperty('after'))
        builder.before = entries(values.getProperty('before'))
        builder.evict = entries(values.getProperty('evict'))
        builder.observe = entries(values.getProperty('observe'))
        builder.environmentsIncludes = entries(values.getProperty('environments.includes'))
        builder.environmentsExcludes = entries(values.getProperty('environments.excludes'))
        builder.watchedResources = entries(values.getProperty('watchedResources'))
        builder.basePackages = entries(values.getProperty('basePackages'))
        builder.pluginExcludes = entries(values.getProperty('pluginExcludes'))
        builder.providedArtefacts = entries(values.getProperty('providedArtefacts'))
        builder.dependsOn = new LinkedHashMap<>()
        builder.artefactsByType = new LinkedHashMap<>()
        for (String key : values.stringPropertyNames().sort()) {
            if (key.startsWith('dependsOn.')) {
                builder.dependsOn.put(key.substring('dependsOn.'.length()), values.getProperty(key))
            } else if (key.startsWith('artefacts.')) {
                builder.artefactsByType.put(key.substring('artefacts.'.length()), entries(values.getProperty(key)))
            }
        }
        builder.build()
    }

    /** Writes reproducible UTF-8 JSON without timestamps. */
    void write(Writer writer) {
        Map<String, Object> doc = new LinkedHashMap<>()
        doc.put('schemaVersion', SCHEMA_VERSION)
        doc.put('name', pluginName)
        doc.put('class', pluginClass)
        if (pluginVersion) {
            doc.put('version', pluginVersion)
        }
        if (grailsVersionRange) {
            doc.put('grailsVersion', grailsVersionRange)
        }
        if (autoConfiguration) {
            doc.put(AUTO_CONFIGURATION_ATTRIBUTE, autoConfiguration)
        }
        if (autoConfigurations) {
            doc.put('autoConfigurations', autoConfigurations)
        }
        if (provides) {
            doc.put('provides', provides)
        }
        if (requires) {
            doc.put('requires', requires)
        }
        if (after) {
            doc.put('after', after)
        }
        if (before) {
            doc.put('before', before)
        }
        if (dependsOn) {
            doc.put('dependsOn', new TreeMap<>(dependsOn))
        }
        if (evict) {
            doc.put('evict', evict)
        }
        if (observe) {
            doc.put('observe', observe)
        }
        if (environmentsIncludes || environmentsExcludes) {
            Map<String, Object> envs = new LinkedHashMap<>()
            if (environmentsIncludes) {
                envs.put('includes', environmentsIncludes)
            }
            if (environmentsExcludes) {
                envs.put('excludes', environmentsExcludes)
            }
            doc.put('environments', envs)
        }
        if (watchedResources) {
            doc.put('watchedResources', watchedResources)
        }
        if (basePackages) {
            doc.put('basePackages', basePackages)
        }
        if (pluginExcludes) {
            doc.put('pluginExcludes', pluginExcludes)
        }
        if (providedArtefacts) {
            doc.put('providedArtefacts', providedArtefacts)
        }
        if (artefactsByType) {
            doc.put('artefacts', new TreeMap<>(artefactsByType))
        }
        StringBuilder sb = new StringBuilder(512)
        writeJsonObject(doc, sb, 0)
        sb.append('\n')
        writer.write(sb.toString())
    }

    private static String stringVal(Object value) {
        value != null ? String.valueOf(value).trim() ?: null : null
    }

    private static List<String> stringList(Object value) {
        if (value instanceof Collection) {
            List<String> result = []
            for (Object item : (Collection) value) {
                if (item != null) {
                    String s = String.valueOf(item).trim()
                    if (s) {
                        result.add(s)
                    }
                }
            }
            return result
        }
        List.of()
    }

    private static List<String> entries(String value) {
        (value ?: '').tokenize(',')
    }

    private static List<String> orderRefs(List<String> values) {
        List.copyOf(copyEntries(values).collect { String entry ->
            entry.startsWith(CAPABILITY_PREFIX) ? entry : normalizePluginName(entry)
        })
    }

    private static List<String> names(List<String> values) {
        List.copyOf(copyEntries(values).collect { normalizePluginName(it) })
    }

    private static List<String> copyEntries(List<String> values) {
        values ? List.copyOf(values.collect { it?.trim() }.findAll { it }) : List.of()
    }

    static String normalizePluginName(String raw) {
        String trimmed = raw?.trim() ?: null
        if (trimmed == null) {
            return null
        }
        if (!trimmed.contains('-')) {
            return trimmed
        }
        StringBuilder pascal = new StringBuilder()
        for (String token : trimmed.split('-')) {
            if (!token.isEmpty()) {
                pascal.append(Character.toUpperCase(token.charAt(0)))
                if (token.length() > 1) {
                    pascal.append(token.substring(1))
                }
            }
        }
        if (pascal.length() == 0) {
            return ''
        }
        if (pascal.length() > 1 && Character.isUpperCase(pascal.charAt(0)) && Character.isUpperCase(pascal.charAt(1))) {
            return pascal.toString()
        }
        Character.toLowerCase(pascal.charAt(0)).toString() + pascal.substring(1)
    }

    @SuppressWarnings('unchecked')
    private static void writeJsonValue(Object value, StringBuilder sb, int indent) {
        if (value == null) {
            sb.append('null')
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value.toString())
        } else if (value instanceof String) {
            writeJsonString((String) value, sb)
        } else if (value instanceof List) {
            writeJsonList((List<Object>) value, sb, indent)
        } else if (value instanceof Map) {
            writeJsonObject((Map<String, Object>) value, sb, indent)
        } else {
            writeJsonString(value.toString(), sb)
        }
    }

    private static void writeJsonObject(Map<String, Object> map, StringBuilder sb, int indent) {
        if (map.isEmpty()) {
            sb.append('{}')
            return
        }
        sb.append('{\n')
        int i = 0
        int size = map.size()
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            appendIndent(sb, indent + 2)
            writeJsonString(entry.key, sb)
            sb.append(': ')
            writeJsonValue(entry.value, sb, indent + 2)
            if (++i < size) {
                sb.append(',')
            }
            sb.append('\n')
        }
        appendIndent(sb, indent)
        sb.append('}')
    }

    private static void writeJsonList(List<Object> list, StringBuilder sb, int indent) {
        if (list.isEmpty()) {
            sb.append('[]')
            return
        }
        sb.append('[\n')
        for (int i = 0; i < list.size(); i++) {
            appendIndent(sb, indent + 2)
            writeJsonValue(list.get(i), sb, indent + 2)
            if (i + 1 < list.size()) {
                sb.append(',')
            }
            sb.append('\n')
        }
        appendIndent(sb, indent)
        sb.append(']')
    }

    private static void appendIndent(StringBuilder sb, int count) {
        for (int i = 0; i < count; i++) {
            sb.append(' ')
        }
    }

    private static void writeJsonString(String value, StringBuilder sb) {
        sb.append('"')
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i)
            switch (ch) {
                case '"' as char:
                    sb.append('\\"')
                    break
                case '\\' as char:
                    sb.append('\\\\')
                    break
                case '\b' as char:
                    sb.append('\\b')
                    break
                case '\f' as char:
                    sb.append('\\f')
                    break
                case '\n' as char:
                    sb.append('\\n')
                    break
                case '\r' as char:
                    sb.append('\\r')
                    break
                case '\t' as char:
                    sb.append('\\t')
                    break
                default:
                    if (ch < 0x20) {
                        sb.append(String.format('\\u%04x', (int) ch))
                    } else {
                        sb.append(ch)
                    }
            }
        }
        sb.append('"')
    }

    /** Zero-dependency RFC 8259 JSON parser for plugin descriptors. */
    @CompileStatic
    private static final class JsonParser {
        private final String input
        private int pos = 0

        JsonParser(String input) {
            this.input = input
        }

        Map<String, Object> parseObject() {
            skipWhitespace()
            expect('{' as char)
            Map<String, Object> map = new LinkedHashMap<>()
            skipWhitespace()
            if (peek() == ('}' as char)) {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                String key = parseString()
                skipWhitespace()
                expect(':' as char)
                Object val = parseValue()
                map.put(key, val)
                skipWhitespace()
                char next = peek()
                if (next == (',' as char)) {
                    pos++
                } else if (next == ('}' as char)) {
                    pos++
                    break
                } else {
                    throw new IllegalArgumentException("Unexpected character '${next}' at position ${pos} in plugin.json")
                }
            }
            map
        }

        private Object parseValue() {
            skipWhitespace()
            char ch = peek()
            if (ch == ('"' as char)) {
                return parseString()
            }
            if (ch == ('{' as char)) {
                return parseObject()
            }
            if (ch == ('[' as char)) {
                return parseArray()
            }
            if (ch == ('t' as char) && input.startsWith('true', pos)) {
                pos += 4
                return Boolean.TRUE
            }
            if (ch == ('f' as char) && input.startsWith('false', pos)) {
                pos += 5
                return Boolean.FALSE
            }
            if (ch == ('n' as char) && input.startsWith('null', pos)) {
                pos += 4
                return null
            }
            if (ch == ('-' as char) || (ch >= ('0' as char) && ch <= ('9' as char))) {
                return parseNumber()
            }
            throw new IllegalArgumentException("Unexpected JSON token '${ch}' at position ${pos}")
        }

        private List<Object> parseArray() {
            expect('[' as char)
            List<Object> list = []
            skipWhitespace()
            if (peek() == (']' as char)) {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                char next = peek()
                if (next == (',' as char)) {
                    pos++
                } else if (next == (']' as char)) {
                    pos++
                    break
                } else {
                    throw new IllegalArgumentException("Unexpected character '${next}' at position ${pos} in JSON array")
                }
            }
            list
        }

        private String parseString() {
            expect('"' as char)
            StringBuilder sb = new StringBuilder()
            while (pos < input.length()) {
                char ch = input.charAt(pos++)
                if (ch == ('"' as char)) {
                    return sb.toString()
                }
                if (ch == ('\\' as char)) {
                    if (pos >= input.length()) {
                        throw new IllegalArgumentException('Unterminated escape sequence in plugin.json')
                    }
                    char esc = input.charAt(pos++)
                    switch (esc) {
                        case '"' as char: sb.append('"'); break
                        case '\\' as char: sb.append('\\'); break
                        case '/' as char: sb.append('/'); break
                        case 'b' as char: sb.append('\b'); break
                        case 'f' as char: sb.append('\f'); break
                        case 'n' as char: sb.append('\n'); break
                        case 'r' as char: sb.append('\r'); break
                        case 't' as char: sb.append('\t'); break
                        case 'u' as char:
                            if (pos + 4 > input.length()) {
                                throw new IllegalArgumentException('Invalid unicode escape in plugin.json')
                            }
                            sb.append((char) Integer.parseInt(input.substring(pos, pos + 4), 16))
                            pos += 4
                            break
                        default:
                            throw new IllegalArgumentException("Invalid escape '\\${esc}' in plugin.json")
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw new IllegalArgumentException('Unterminated string literal in plugin.json')
        }

        private Number parseNumber() {
            int start = pos
            if (input.charAt(pos) == ('-' as char)) {
                pos++
            }
            while (pos < input.length() && Character.isDigit(input.charAt(pos))) {
                pos++
            }
            boolean decimal = false
            if (pos < input.length() && input.charAt(pos) == ('.' as char)) {
                decimal = true
                pos++
                while (pos < input.length() && Character.isDigit(input.charAt(pos))) {
                    pos++
                }
            }
            String token = input.substring(start, pos)
            decimal ? Double.valueOf(token) : Integer.valueOf(token)
        }

        private void skipWhitespace() {
            while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) {
                pos++
            }
        }

        private char peek() {
            if (pos >= input.length()) {
                throw new IllegalArgumentException('Unexpected end of plugin.json')
            }
            input.charAt(pos)
        }

        private void expect(char expected) {
            char actual = peek()
            if (actual != expected) {
                throw new IllegalArgumentException("Expected '${expected}' but found '${actual}' at position ${pos} in plugin.json")
            }
            pos++
        }
    }
}

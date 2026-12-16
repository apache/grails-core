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
package org.apache.grails.core.aot;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import grails.plugins.exceptions.PluginException;
import grails.plugins.metadata.PluginDefinition;
import org.apache.grails.core.plugins.PluginDiscovery;

/**
 * Serializes and loads the ahead-of-time build-time static plugin registry at
 * {@value #AOT_PLUGIN_REGISTRY_PATH}.
 *
 * <p>When an application runs with Spring AOT generated artifacts enabled, {@link org.apache.grails.core.plugins.DefaultPluginDiscovery}
 * can load all active {@link PluginDefinition}s in their pre-resolved topological order directly from this
 * single manifest without classpath resource scanning, ASM bytecode condition evaluation, or graph sorting.</p>
 *
 * @since 10.0
 */
public final class AotPluginRegistry {

    /** Classpath location of the AOT-generated static plugin registry manifest. */
    public static final String AOT_PLUGIN_REGISTRY_PATH = "META-INF/grails/aot/plugins.json";

    private AotPluginRegistry() {
    }

    /**
     * Immutable snapshot of the pre-resolved plugin discovery state emitted at AOT build time.
     */
    public record AotSnapshot(
            @Nullable String environment,
            List<PluginDefinition> plugins,
            Set<String> excludedAutoConfigurations,
            List<PluginDiscovery.ExcludedPlugin> excludedPlugins) {

        public AotSnapshot {
            plugins = List.copyOf(plugins);
            excludedAutoConfigurations = Collections.unmodifiableSet(new LinkedHashSet<>(excludedAutoConfigurations));
            excludedPlugins = List.copyOf(excludedPlugins);
        }
    }

    /**
     * Loads the AOT plugin registry from {@code classLoader}, or returns {@code null} if the build did
     * not emit one.
     */
    public static @Nullable AotSnapshot load(ClassLoader classLoader) {
        try (InputStream input = classLoader.getResourceAsStream(AOT_PLUGIN_REGISTRY_PATH)) {
            if (input == null) {
                return null;
            }
            String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            return parse(content);
        }
        catch (IOException e) {
            throw new PluginException("Could not read " + AOT_PLUGIN_REGISTRY_PATH + ": " + e.getMessage(), e);
        }
    }

    /**
     * Serializes the resolved plugin definitions and exclusion records as RFC 8259 JSON.
     */
    public static String serialize(
            List<PluginDefinition> plugins,
            Set<String> excludedAutoConfigurations,
            List<PluginDiscovery.ExcludedPlugin> excludedPlugins) {
        return serialize(null, plugins, excludedAutoConfigurations, excludedPlugins);
    }

    /**
     * Serializes the resolved plugin definitions, build-time environment, and exclusion records as JSON.
     */
    public static String serialize(
            @Nullable String environment,
            List<PluginDefinition> plugins,
            Set<String> excludedAutoConfigurations,
            List<PluginDiscovery.ExcludedPlugin> excludedPlugins) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"schemaVersion\": 1,\n");
        if (environment != null && !environment.isBlank()) {
            sb.append("  \"environment\": ").append(jsonString(environment)).append(",\n");
        }
        sb.append("  \"plugins\": [");
        for (int i = 0; i < plugins.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('\n');
            StringWriter sw = new StringWriter();
            plugins.get(i).write(sw);
            sb.append(indent(sw.toString().trim(), "    "));
        }
        if (!plugins.isEmpty()) {
            sb.append("\n  ");
        }
        sb.append("],\n");

        sb.append("  \"excludedAutoConfigurations\": [");
        List<String> sortedAutoConfigs = new ArrayList<>(excludedAutoConfigurations);
        Collections.sort(sortedAutoConfigs);
        for (int i = 0; i < sortedAutoConfigs.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(jsonString(sortedAutoConfigs.get(i)));
        }
        sb.append("],\n");

        sb.append("  \"excludedPlugins\": [");
        for (int i = 0; i < excludedPlugins.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('\n');
            PluginDiscovery.ExcludedPlugin ex = excludedPlugins.get(i);
            sb.append("    {\n");
            sb.append("      \"name\": ").append(jsonString(ex.name())).append(",\n");
            sb.append("      \"pluginClass\": ").append(jsonString(ex.pluginClass())).append(",\n");
            sb.append("      \"version\": ").append(jsonNullableString(ex.version())).append(",\n");
            sb.append("      \"category\": ").append(jsonString(ex.category())).append(",\n");
            sb.append("      \"reason\": ").append(jsonString(ex.reason())).append('\n');
            sb.append("    }");
        }
        if (!excludedPlugins.isEmpty()) {
            sb.append("\n  ");
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Parses an AOT plugin registry JSON document into an {@link AotSnapshot}.
     */
    public static AotSnapshot parse(String json) {
        Parser parser = new Parser(json);
        return parser.parseRoot();
    }

    private static String indent(String text, String prefix) {
        return prefix + text.replace("\n", "\n" + prefix);
    }

    private static String jsonNullableString(@Nullable String value) {
        return value == null ? "null" : jsonString(value);
    }

    private static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    }
                    else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static final class Parser {
        private final String src;
        private int pos;

        Parser(String src) {
            this.src = src;
        }

        AotSnapshot parseRoot() {
            String environment = null;
            List<PluginDefinition> plugins = new ArrayList<>();
            Set<String> excludedAutoConfigs = new LinkedHashSet<>();
            List<PluginDiscovery.ExcludedPlugin> excludedPlugins = new ArrayList<>();

            skipWhitespace();
            expect('{');
            skipWhitespace();
            if (!peek('}')) {
                while (true) {
                    String key = readString();
                    skipWhitespace();
                    expect(':');
                    skipWhitespace();
                    switch (key) {
                        case "environment" -> environment = readNullableString();
                        case "plugins" -> readPluginsArray(plugins);
                        case "excludedAutoConfigurations" -> readStringArray(excludedAutoConfigs);
                        case "excludedPlugins" -> readExcludedPluginsArray(excludedPlugins);
                        default -> skipValue();
                    }
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                        skipWhitespace();
                    }
                    else {
                        break;
                    }
                }
            }
            expect('}');
            return new AotSnapshot(environment, plugins, excludedAutoConfigs, excludedPlugins);
        }

        private void readPluginsArray(List<PluginDefinition> out) {
            expect('[');
            skipWhitespace();
            if (!peek(']')) {
                while (true) {
                    int start = pos;
                    skipObject();
                    String slice = src.substring(start, pos);
                    out.add(PluginDefinition.read(null, new StringReader(slice)));
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                        skipWhitespace();
                    }
                    else {
                        break;
                    }
                }
            }
            expect(']');
        }

        private void readStringArray(Set<String> out) {
            expect('[');
            skipWhitespace();
            if (!peek(']')) {
                while (true) {
                    out.add(readString());
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                        skipWhitespace();
                    }
                    else {
                        break;
                    }
                }
            }
            expect(']');
        }

        private void readExcludedPluginsArray(List<PluginDiscovery.ExcludedPlugin> out) {
            expect('[');
            skipWhitespace();
            if (!peek(']')) {
                while (true) {
                    out.add(readExcludedPluginObject());
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                        skipWhitespace();
                    }
                    else {
                        break;
                    }
                }
            }
            expect(']');
        }

        private PluginDiscovery.ExcludedPlugin readExcludedPluginObject() {
            String name = "";
            String pluginClass = "";
            String version = null;
            String category = "";
            String reason = "";
            expect('{');
            skipWhitespace();
            if (!peek('}')) {
                while (true) {
                    String key = readString();
                    skipWhitespace();
                    expect(':');
                    skipWhitespace();
                    switch (key) {
                        case "name" -> name = readNullableString();
                        case "pluginClass" -> pluginClass = readNullableString();
                        case "version" -> version = readNullableString();
                        case "category" -> category = readNullableString();
                        case "reason" -> reason = readNullableString();
                        default -> skipValue();
                    }
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                        skipWhitespace();
                    }
                    else {
                        break;
                    }
                }
            }
            expect('}');
            return new PluginDiscovery.ExcludedPlugin(
                    name != null ? name : "",
                    pluginClass != null ? pluginClass : "",
                    version,
                    category != null ? category : "",
                    reason != null ? reason : "");
        }

        private @Nullable String readNullableString() {
            if (src.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            return readString();
        }

        private String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new PluginException("Unterminated escape in " + AOT_PLUGIN_REGISTRY_PATH);
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            sb.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new PluginException("Invalid JSON escape \\" + esc + " in " + AOT_PLUGIN_REGISTRY_PATH);
                    }
                }
                else {
                    sb.append(c);
                }
            }
            throw new PluginException("Unterminated string in " + AOT_PLUGIN_REGISTRY_PATH);
        }

        private void skipObject() {
            expect('{');
            int depth = 1;
            while (pos < src.length() && depth > 0) {
                char c = src.charAt(pos);
                if (c == '"') {
                    readString();
                }
                else {
                    if (c == '{') {
                        depth++;
                    }
                    else if (c == '}') {
                        depth--;
                    }
                    pos++;
                }
            }
            if (depth != 0) {
                throw new PluginException("Unterminated object in " + AOT_PLUGIN_REGISTRY_PATH);
            }
        }

        private void skipValue() {
            skipWhitespace();
            if (pos >= src.length()) {
                return;
            }
            char c = src.charAt(pos);
            if (c == '"') {
                readString();
            }
            else if (c == '{') {
                skipObject();
            }
            else if (c == '[') {
                expect('[');
                int depth = 1;
                while (pos < src.length() && depth > 0) {
                    char ch = src.charAt(pos);
                    if (ch == '"') {
                        readString();
                    }
                    else {
                        if (ch == '[') {
                            depth++;
                        }
                        else if (ch == ']') {
                            depth--;
                        }
                        pos++;
                    }
                }
            }
            else {
                while (pos < src.length()) {
                    char ch = src.charAt(pos);
                    if (ch == ',' || ch == '}' || ch == ']' || Character.isWhitespace(ch)) {
                        break;
                    }
                    pos++;
                }
            }
        }

        private void skipWhitespace() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos >= src.length() || src.charAt(pos) != expected) {
                throw new PluginException("Expected '" + expected + "' at position " + pos + " in " + AOT_PLUGIN_REGISTRY_PATH);
            }
            pos++;
        }
    }
}

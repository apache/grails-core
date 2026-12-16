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
package org.grails.web.mapping;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Properties;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grails.web.mapping.UrlMapping;

/**
 * Every build-time URL mapping index visible to one class loader.
 *
 * <p>The Grails Gradle plugin writes one {@value #LOCATION} into each application and each plugin.
 * Those are separate classpath roots, so a single {@code getResourceAsStream} would keep whichever
 * copy it found first. This reads every copy with {@link ClassLoader#getResources}.</p>
 *
 * <p>A caller that passes a class loader gets that loader and no other. The thread context loader is
 * used only when the caller passes {@code null}. One unreadable index does not drop the rest:
 * {@link Properties#load(Reader)} reports bad input as {@link IOException} or
 * {@link IllegalArgumentException}, and that copy is skipped.</p>
 *
 * @since 8.1
 */
final class UrlMappingsIndex {

    /** Path of the generated index within an application or plugin classpath root. */
    static final String LOCATION = "META-INF/grails/url-mappings.index";

    /** The only index format this release understands. */
    static final String FORMAT_VERSION = "1";

    private static final Logger LOG = LoggerFactory.getLogger(UrlMappingsIndex.class);
    private static final UrlMappingsIndex EMPTY = new UrlMappingsIndex(List.of());

    // Members of this subset compile to literal paths with one optional trailing slash.
    private static final Pattern LITERAL = Pattern.compile("/[\\p{L}\\p{N}_./+~-]*");
    private final Map<String, List<Entry>> byPath = new HashMap<>();

    private UrlMappingsIndex(List<Entry> entries) {
        for (Entry entry : entries) {
            byPath.computeIfAbsent(entry.pattern, ignored -> new ArrayList<>()).add(entry);
        }
    }

    static UrlMappingsIndex empty() {
        return EMPTY;
    }

    /**
     * Loads every index the class loader can see.
     *
     * @param classLoader the loader to search; the thread context loader when {@code null}
     * @return the merged index, never {@code null}
     */
    static UrlMappingsIndex load(ClassLoader classLoader) {
        ClassLoader loader = classLoader != null ? classLoader : Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            return EMPTY;
        }
        Enumeration<URL> urls;
        try {
            urls = loader.getResources(LOCATION);
        }
        catch (IOException | SecurityException ex) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Unable to enumerate " + LOCATION + " from " + loader, ex);
            }
            return EMPTY;
        }
        List<Entry> merged = new ArrayList<>();
        int stalled = 0;
        while (stalled < 8) {
            boolean more;
            try {
                more = urls.hasMoreElements();
            }
            catch (SecurityException ex) {
                stalled++;
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Unable to enumerate " + LOCATION + " from " + loader, ex);
                }
                continue;
            }
            if (!more) {
                break;
            }
            URL url;
            try {
                url = urls.nextElement();
            }
            catch (SecurityException ex) {
                stalled++;
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Unable to enumerate " + LOCATION + " from " + loader, ex);
                }
                continue;
            }
            stalled = 0;
            try {
                merged.addAll(read(url));
            }
            catch (IOException | IllegalArgumentException | SecurityException ex) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Unable to load " + LOCATION + " from " + url + "; ignoring that index", ex);
                }
            }
        }
        return merged.isEmpty() ? EMPTY : new UrlMappingsIndex(List.copyOf(merged));
    }

    /**
     * Partition the sorted runtime mappings without changing their precedence. Each mapping
     * occurs once, either in a literal bucket or on the fallback list. Walking backwards lets
     * us prepend to each list and retain the original sort order.
     */
    Routes bind(UrlMapping[] mappings) {
        if (byPath.isEmpty()) {
            return allRoutes(mappings);
        }
        Map<String, Route> literals = new HashMap<>();
        Route fallback = null;
        for (int i = mappings.length - 1; i >= 0; i--) {
            UrlMapping mapping = mappings[i];
            String path = verifiedPath(mapping);
            if (path == null) {
                fallback = new Route(i, mapping, fallback);
            }
            else {
                literals.put(path, new Route(i, mapping, literals.get(path)));
            }
        }
        if (literals.isEmpty()) {
            return allRoutes(mappings);
        }
        Route remaining = fallback;
        return uri -> {
            String path = uri.endsWith("/") && uri.length() > 1 ? uri.substring(0, uri.length() - 1) : uri;
            Route literal = literals.get(path);
            return () -> new Candidates(literal, remaining);
        };
    }

    private static Routes allRoutes(UrlMapping[] mappings) {
        List<UrlMapping> all = Arrays.asList(mappings);
        return uri -> all;
    }

    private String verifiedPath(UrlMapping mapping) {
        // A custom matcher may accept other paths, even for apparently literal URL data.
        if (mapping.getClass() != RegexUrlMapping.class ||
                mapping.getUrlData().getClass() != DefaultUrlMappingData.class) {
            return null;
        }
        String pattern = mapping.getUrlData().getUrlPattern();
        List<Entry> entries = byPath.get(pattern);
        if (entries == null || !LITERAL.matcher(pattern).matches()) {
            return null;
        }
        String[] urls = mapping.getUrlData().getLogicalUrls();
        if (urls.length != 1 || !pattern.equals(urls[0]) || pattern.endsWith("/")) {
            return null;
        }
        for (Entry entry : entries) {
            if (entry.describes(mapping)) {
                return pattern;
            }
        }
        return null;
    }

    interface Routes {
        Iterable<UrlMapping> candidates(String uri);
    }

    private record Route(int position, UrlMapping mapping, Route next) {
    }

    /** Merge only the requested literal path and the runtime-only candidates, stopping on demand. */
    private static final class Candidates implements Iterator<UrlMapping> {

        private Route literal;
        private Route fallback;

        private Candidates(Route literal, Route fallback) {
            this.literal = literal;
            this.fallback = fallback;
        }

        @Override
        public boolean hasNext() {
            return literal != null || fallback != null;
        }

        @Override
        public UrlMapping next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            Route current;
            if (fallback == null || (literal != null && literal.position < fallback.position)) {
                current = literal;
                literal = literal.next;
            }
            else {
                current = fallback;
                fallback = fallback.next;
            }
            return current.mapping;
        }
    }

    private static List<Entry> read(URL url) throws IOException {
        Properties properties = new Properties();
        try (InputStream input = url.openStream();
                Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        if (!FORMAT_VERSION.equals(properties.getProperty("format.version"))) {
            return List.of();
        }
        int count = mappingCount(properties);
        List<Entry> read = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String prefix = "mapping." + i + ".";
            String pattern = properties.getProperty(prefix + "pattern");
            if (pattern == null || !pattern.startsWith("/")) {
                continue;
            }
            read.add(new Entry(pattern,
                    blankToNull(properties.getProperty(prefix + "controller")),
                    blankToNull(properties.getProperty(prefix + "action")),
                    blankToNull(properties.getProperty(prefix + "method")),
                    blankToNull(properties.getProperty(prefix + "namespace")),
                    blankToNull(properties.getProperty(prefix + "plugin")),
                    blankToNull(properties.getProperty(prefix + "view"))));
        }
        return read;
    }

    /**
     * The declared count has to match the pattern entries actually parsed. A larger count is rejected
     * before it is used as a list capacity.
     */
    private static int mappingCount(Properties properties) {
        String raw = properties.getProperty("mapping.count", "0");
        int declared;
        try {
            declared = Integer.parseInt(raw.trim());
        }
        catch (NumberFormatException ex) {
            throw new IllegalArgumentException("mapping.count", ex);
        }
        if (declared < 0) {
            throw new IllegalArgumentException("mapping.count");
        }
        for (int i = 0; i < declared; i++) {
            if (properties.getProperty("mapping." + i + ".pattern") == null) {
                throw new IllegalArgumentException("mapping.count");
            }
        }
        for (String name : properties.stringPropertyNames()) {
            if (!name.startsWith("mapping.") || !name.endsWith(".pattern")) {
                continue;
            }
            int end = name.length() - ".pattern".length();
            if (end <= "mapping.".length()) {
                throw new IllegalArgumentException("mapping.count");
            }
            String middle = name.substring("mapping.".length(), end);
            int index;
            try {
                index = Integer.parseInt(middle);
            }
            catch (NumberFormatException ex) {
                throw new IllegalArgumentException("mapping.count", ex);
            }
            if (index < 0 || index >= declared) {
                throw new IllegalArgumentException("mapping.count");
            }
        }
        return declared;
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }

    private record Entry(String pattern, String controller, String action, String method, String namespace,
            String plugin, String view) {

        boolean describes(UrlMapping mapping) {
            String httpMethod = method == null ? UrlMapping.ANY_HTTP_METHOD : method;
            return identifies(controller, mapping.getControllerName()) &&
                    identifies(action, mapping.getActionName()) &&
                    identifies(namespace, mapping.getNamespace()) &&
                    identifies(plugin, mapping.getPluginName()) &&
                    identifies(view, mapping.getViewName()) &&
                    httpMethod.equalsIgnoreCase(mapping.getHttpMethod());
        }

        private static boolean identifies(String indexed, Object runtime) {
            return indexed == null ? runtime == null : indexed.equals(runtime);
        }
    }
}

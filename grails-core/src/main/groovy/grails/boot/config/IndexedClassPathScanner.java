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
package grails.boot.config;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.annotation.Annotation;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.util.ResourceUtils;

import grails.boot.config.tools.ClassPathScanner;
import grails.io.IOUtils;

/**
 * Uses the application archive's index when available. The Gradle task applies the scanner's
 * filename and annotation filters to compiled classes. Package selection and runtime annotation
 * visibility checks stay here because the application can override its package names at runtime
 * and a {@code compileOnly} {@code grails.*} annotation may be absent from the runtime classpath.
 *
 * <p>The UTF-8 header contains the format version and entry count, followed by one binary class
 * name per line, each terminated by LF. Blank lines are ignored. A truncated or unreadable index or an unloadable
 * selected class discards the entire result.</p>
 */
final class IndexedClassPathScanner extends ClassPathScanner {

    private static final Logger LOG = LoggerFactory.getLogger(IndexedClassPathScanner.class);
    private static final String DISABLED_PROPERTY = "grails.artefactIndex.disabled";
    private static final String HEADER = "grails-artefacts-v1 ";

    Collection<Class> scanApplication(Class<?> applicationClass, Collection<String> packageNames) {
        Collection<String> normalizedPackageNames = normalizePackageNames(packageNames);
        if (Boolean.getBoolean(DISABLED_PROPERTY)) {
            LOG.debug("Artefact index disabled via {}", DISABLED_PROPERTY);
        } else if (normalizedPackageNames == null) {
            LOG.debug("Using classpath scanning for null package names");
        } else if (hasNonStandardPackageName(normalizedPackageNames)) {
            LOG.debug("Using classpath scanning for non-standard package names");
        } else {
            try {
                URL resource = ResourceUtils.toRelativeURL(
                        IOUtils.findRootResource(applicationClass), "META-INF/grails/artefacts.idx");
                Set<Class> classes = read(resource, applicationClass.getClassLoader(), normalizedPackageNames);
                LOG.debug("Using artefact index at {} ({} classes)", resource, classes.size());
                return classes;
            } catch (FileNotFoundException e) {
                LOG.debug("No artefact index for {}, using classpath scanning", applicationClass.getName());
            } catch (IOException | ClassNotFoundException | RuntimeException | LinkageError e) {
                LOG.debug("Artefact index for {} is invalid, falling back to classpath scanning", applicationClass.getName(), e);
            }
        }
        Set<Class> classes = new HashSet<>();
        classes.addAll(scan(applicationClass, normalizedPackageNames));
        return classes;
    }

    private Set<Class> read(URL resource, ClassLoader loader, Collection<String> packageNames)
            throws IOException, ClassNotFoundException {
        Set<String> packages = new LinkedHashSet<>(packageNames);
        packages.removeAll(ignoredRootPackages());
        Set<Class> classes = new LinkedHashSet<>();
        byte[] content;
        try (var input = resource.openStream()) {
            content = input.readAllBytes();
        }
        // readLine accepts an unterminated final name, even when truncation changed its package.
        if (content.length == 0 || content[content.length - 1] != '\n') {
            throw new IOException("Incomplete artefact index");
        }
        try (var reader = new BufferedReader(new InputStreamReader(
                new ByteArrayInputStream(content), StandardCharsets.UTF_8.newDecoder()))) {
            String header = reader.readLine();
            if (header == null || !header.startsWith(HEADER)) {
                throw new IOException("Unknown artefact index format");
            }
            int remaining = Integer.parseInt(header.substring(HEADER.length()));
            String className;
            while ((className = reader.readLine()) != null) {
                if (className.isBlank()) {
                    continue;
                }
                remaining--;
                if (inPackage(className, packages)) {
                    Class<?> type = loader.loadClass(className);
                    if (hasVisibleGrailsAnnotation(type)) {
                        classes.add(type);
                    }
                }
            }
            if (remaining != 0) {
                throw new IOException("Artefact index entry count mismatch");
            }
        }
        return classes;
    }

    private static Collection<String> normalizePackageNames(Collection<?> packageNames) {
        if (packageNames == null) {
            return null;
        }
        List<String> normalized = new ArrayList<>(packageNames.size());
        for (Object packageName : packageNames) {
            if (packageName != null) {
                normalized.add(packageName.toString());
            }
        }
        return normalized;
    }

    private static boolean hasVisibleGrailsAnnotation(Class<?> type) {
        for (Annotation annotation : type.getDeclaredAnnotations()) {
            if (annotation.annotationType().getName().startsWith("grails.")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNonStandardPackageName(Collection<String> packageNames) {
        for (String packageName : packageNames) {
            if (!isStandardPackageName(packageName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStandardPackageName(String name) {
        if (name.isEmpty()) {
            return false;
        }
        boolean segmentStart = true;
        int index = 0;
        while (index < name.length()) {
            int codePoint = name.codePointAt(index);
            index += Character.charCount(codePoint);
            if (codePoint == '.') {
                if (segmentStart) {
                    return false;
                }
                segmentStart = true;
            } else if (segmentStart) {
                if (!Character.isJavaIdentifierStart(codePoint)) {
                    return false;
                }
                segmentStart = false;
            } else if (!Character.isJavaIdentifierPart(codePoint) || Character.isIdentifierIgnorable(codePoint)) {
                return false;
            }
        }
        return !segmentStart;
    }

    private static boolean inPackage(String className, Set<String> packages) {
        for (String name : packages) {
            if (className.startsWith(name + ".")) {
                return true;
            }
        }
        return false;
    }
}

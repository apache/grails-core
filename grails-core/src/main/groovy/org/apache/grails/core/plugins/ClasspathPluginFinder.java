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
package org.apache.grails.core.plugins;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.env.Environment;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;

import grails.plugins.exceptions.PluginException;
import grails.plugins.metadata.PluginDefinition;

/**
 * Finds the Grails plugins on a class path: every name listed in a {@code META-INF/grails/plugins.imports},
 * read from its {@code META-INF/grails/plugins/<name>/plugin.properties}.
 *
 * <p>A descriptor that cannot be read, that names a class which is not on the class path, or a class that
 * is not a {@code grails.plugins.Plugin}, fails discovery: the jar it came from is broken. The same plugin
 * found twice, as on a test class path that holds both a project's classes and its jar, is found once; two
 * different plugins with one name fail discovery.</p>
 *
 * <p>A jar that holds the {@code META-INF/grails-plugin.xml} of a plugin built for an earlier Grails, and no
 * {@code META-INF/grails/plugins.imports}, also fails discovery, naming the jar: that plugin cannot load, and
 * leaving it out without a word would leave the application running without it.</p>
 */
public class ClasspathPluginFinder {

    private static final Logger LOG = LoggerFactory.getLogger(ClasspathPluginFinder.class);

    /** Where a plugin built for Grails 8 or earlier is described. */
    static final String EARLIER_GRAILS_DESCRIPTOR_PATH = "META-INF/grails-plugin.xml";

    /** A classpath plugin excluded before class loading because its {@code @Conditional} annotations did not match. */
    record ConditionExclusion(PluginDefinition definition, String reason) {
    }

    /**
     * @param classLoader the class loader whose class path is searched
     * @param targetGrailsVersion the Grails version the plugins are checked against
     * @return the plugins found, one per name
     */
    public List<PluginInfo> findClasspathPlugins(ClassLoader classLoader, String targetGrailsVersion) {
        return findClasspathPlugins(classLoader, targetGrailsVersion, null, null);
    }

    List<PluginInfo> findClasspathPlugins(
            ClassLoader classLoader,
            String targetGrailsVersion,
            @Nullable Environment environment,
            @Nullable Map<String, ConditionExclusion> conditionExcluded) {
        rejectPluginsBuiltForEarlierGrails(classLoader);
        ResourceLoader resourceLoader = environment != null ? new DefaultResourceLoader(classLoader) : null;
        MetadataReaderFactory metadataReaderFactory = resourceLoader != null ?
                new CachingMetadataReaderFactory(resourceLoader) : null;
        Map<String, PluginInfo> byName = new LinkedHashMap<>();
        for (Map.Entry<Resource, PluginDefinition> descriptor : PluginUtils.scanPluginDescriptorResources(classLoader).entrySet()) {
            Resource resource = descriptor.getKey();
            PluginDefinition definition = descriptor.getValue();
            if (environment != null && metadataReaderFactory != null && resourceLoader != null) {
                PluginConditionEvaluator.Evaluation evaluation = PluginConditionEvaluator.evaluate(
                        definition.getPluginName(), definition.getPluginClass(),
                        metadataReaderFactory, environment, resourceLoader, classLoader);
                if (evaluation != null && !evaluation.matched()) {
                    String reason = evaluation.reason() != null ? evaluation.reason() : "condition did not match";
                    LOG.info("Grails plugin [{}] was not loaded because its @Conditional annotations did not match: {}",
                            definition.getPluginName(), reason);
                    if (conditionExcluded != null) {
                        conditionExcluded.putIfAbsent(definition.getPluginName(), new ConditionExclusion(definition, reason));
                    }
                    continue;
                }
            }
            Class<?> pluginClass = loadPluginClass(definition, resource, classLoader);
            PluginInfo candidate = PluginUtils.createPluginInfo(pluginClass, definition, resource);
            candidate.isGrailsVersionCompatible(targetGrailsVersion);
            PluginInfo previous = byName.putIfAbsent(candidate.getName(), candidate);
            if (previous != null && previous.getPluginClass() != candidate.getPluginClass()) {
                throw new PluginException("Conflicting definitions for Grails plugin [" + candidate.getName() + "]: " +
                        previous.getDescriptorResource() + " and " + candidate.getDescriptorResource());
            }
        }
        LOG.debug("Found [{}] plugins on the class path", byName.size());
        return List.copyOf(byName.values());
    }

    private static void rejectPluginsBuiltForEarlierGrails(ClassLoader classLoader) {
        Set<String> describedRoots = new HashSet<>();
        for (URL imports : resources(classLoader, PluginUtils.PLUGINS_IMPORTS_PATH)) {
            describedRoots.add(root(imports, PluginUtils.PLUGINS_IMPORTS_PATH));
        }
        List<String> earlier = new ArrayList<>();
        for (URL descriptor : resources(classLoader, EARLIER_GRAILS_DESCRIPTOR_PATH)) {
            String root = root(descriptor, EARLIER_GRAILS_DESCRIPTOR_PATH);
            if (!describedRoots.contains(root)) {
                earlier.add(root);
            }
        }
        if (!earlier.isEmpty()) {
            throw new PluginException("The class path holds Grails plugins built for an earlier Grails, which " +
                    "this Grails cannot load: " + String.join(", ", earlier) + ". Each has a " +
                    EARLIER_GRAILS_DESCRIPTOR_PATH + " and no " + PluginUtils.PLUGINS_IMPORTS_PATH +
                    ". Use a version of each plugin built for this Grails, or remove the dependency on it.");
        }
    }

    private static String root(URL resource, String path) {
        String location = resource.toExternalForm();
        return location.substring(0, location.length() - path.length());
    }

    private static List<URL> resources(ClassLoader classLoader, String path) {
        try {
            return Collections.list(classLoader.getResources(path));
        }
        catch (IOException e) {
            throw new PluginException("Could not search the class path for " + path, e);
        }
    }

    private static Class<?> loadPluginClass(PluginDefinition definition, Resource resource, ClassLoader classLoader) {
        try {
            return classLoader.loadClass(definition.getPluginClass());
        }
        catch (ClassNotFoundException | LinkageError e) {
            throw new PluginException("Grails plugin [" + definition.getPluginName() + "] names plugin class [" +
                    definition.getPluginClass() + "], which cannot be loaded: " + resource, e);
        }
    }
}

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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import org.apache.grails.common.aot.RegistrableTypes;
import org.apache.grails.core.plugins.PluginDescriptor;
import org.apache.grails.core.plugins.PluginUtils;

/**
 * Registers the classes of the plugins an application uses, as the application's own are registered.
 *
 * <p>A call that was not compiled statically is resolved reflectively where it is made. The Grails Gradle
 * plugin registers every class an application compiles, so such a call to one of them works in an image,
 * but a plugin's classes arrive compiled, in a JAR, and a call to one of those failed with
 * {@code MissingReflectionRegistrationError} unless a trace had happened to make it.</p>
 *
 * <p>They are found beside the class each plugin's descriptor names, in the same JAR or classes directory,
 * while the hints are written, which happens during the build on an ordinary JVM with the full classpath.
 * Nothing has to be generated into the plugin's JAR, so a plugin that is already published is covered, and
 * which classes can be kept is decided against the classpath of the application rather than that of the
 * plugin: a class that names an optional dependency the application does not have is skipped, because the
 * image analysis parses what it is asked to keep and fails the build. A library that is not a plugin is left
 * out.</p>
 *
 * <p>So are the plugins Grails itself is made of, which are those in one of its packages whose JAR has its title
 * in the manifest. Neither is enough alone: other plugins are in packages such as {@code grails.plugins} too, and
 * a plugin built with the conventions of the build of Grails has the title. The framework registers
 * what it does reflectively piece by piece, and keeping every member of every class of it would make every
 * image carry code no application reaches.</p>
 *
 * @since 9.0
 */
public class PluginClassesRuntimeHints implements RuntimeHintsRegistrar {

    private static final Log logger = LogFactory.getLog(PluginClassesRuntimeHints.class);

    private static final String CLASSES = "**/*" + ClassUtils.CLASS_FILE_SUFFIX;

    /** The {@code Implementation-Title} the build of Grails writes into the manifest of each of its JARs. */
    private static final String FRAMEWORK_TITLE = "Apache Grails";

    /** The packages the classes of the framework are in, old and new. */
    private static final String[] FRAMEWORK_PACKAGES = {"grails/", "org/grails/", "org/apache/grails/"};

    @Override
    public void registerHints(RuntimeHints hints, @Nullable ClassLoader classLoader) {
        ClassLoader loader = (classLoader != null) ? classLoader : ClassUtils.getDefaultClassLoader();
        ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(loader);
        for (String root : pluginRoots(loader)) {
            registerClassesIn(root, hints, resolver, loader);
        }
    }

    /**
     * The JARs and classes directories the plugins that are not part of the framework are in, as URLs their
     * entries are relative to.
     */
    private static Set<String> pluginRoots(ClassLoader loader) {
        Set<String> roots = new LinkedHashSet<>();
        for (PluginDescriptor descriptor : PluginUtils.scanPluginDescriptorResources(loader)) {
            for (String pluginClass : descriptor.getProvidedPlugins()) {
                String classFile = ClassUtils.convertClassNameToResourcePath(pluginClass) + ClassUtils.CLASS_FILE_SUFFIX;
                var location = loader.getResource(classFile);
                if (location != null) {
                    String root = ClasspathRoots.of(location, classFile);
                    if (!inFrameworkPackage(classFile) || !hasFrameworkTitle(root)) {
                        roots.add(root);
                    }
                }
            }
        }
        return roots;
    }

    private static boolean inFrameworkPackage(String classFile) {
        return Arrays.stream(FRAMEWORK_PACKAGES).anyMatch(classFile::startsWith);
    }

    private static boolean hasFrameworkTitle(String root) {
        try {
            Resource manifest = new UrlResource(URI.create(root + JarFile.MANIFEST_NAME));
            if (!manifest.exists()) {
                return false;
            }
            try (InputStream input = manifest.getInputStream()) {
                return FRAMEWORK_TITLE.equals(new Manifest(input).getMainAttributes()
                        .getValue(Attributes.Name.IMPLEMENTATION_TITLE));
            }
        }
        catch (IOException | IllegalArgumentException ex) {
            logger.debug("Unable to read the manifest of " + root, ex);
            return false;
        }
    }

    private static void registerClassesIn(String root, RuntimeHints hints, ResourcePatternResolver resolver, ClassLoader loader) {
        Resource[] resources;
        try {
            resources = resolver.getResources(root + CLASSES);
        }
        catch (IOException ex) {
            logger.warn("Unable to scan for the classes of the plugin in " + root, ex);
            return;
        }
        int registered = 0;
        for (Resource resource : resources) {
            String className = classNameOf(resource, root);
            if (className == null) {
                continue;
            }
            if (registrable(className, loader)) {
                hints.reflection().registerTypeIfPresent(loader, className,
                        MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                        MemberCategory.INVOKE_DECLARED_METHODS,
                        MemberCategory.ACCESS_DECLARED_FIELDS);
                registered++;
            }
            else {
                logger.debug("Not registering " + className + ", which names a class that is not on the classpath");
            }
        }
        logger.debug("Registered " + registered + " classes of the plugin in " + root + " for reflection");
    }

    /**
     * The class a class file holds, or none for what is not a class of its own: a module or package
     * description, or the variant of a class for a later version of Java.
     */
    @Nullable
    private static String classNameOf(Resource resource, String root) {
        String url;
        try {
            url = resource.getURL().toExternalForm();
        }
        catch (IOException ex) {
            return null;
        }
        String path = url.substring(root.length(), url.length() - ClassUtils.CLASS_FILE_SUFFIX.length());
        if (path.startsWith("META-INF/") || path.endsWith("-info")) {
            return null;
        }
        return ClassUtils.convertResourcePathToClassName(StringUtils.uriDecode(path, StandardCharsets.UTF_8));
    }

    /**
     * Whether the class can be kept. The class it was written inside is asked about as well, because a
     * closure loads without it and need not name it, but the analysis of the closure reads it.
     *
     * <p>The bytecode read is what the class loader gives for the name, which need not be the file that was found:
     * a multi-release JAR has several of one name, and only the one for this version of Java is used.</p>
     */
    private static boolean registrable(String className, ClassLoader loader) {
        int closure = className.indexOf("$_");
        if (!RegistrableTypes.loads(className, loader) ||
                (closure > 0 && !RegistrableTypes.loads(className.substring(0, closure), loader))) {
            return false;
        }
        InputStream bytecode = loader.getResourceAsStream(
                ClassUtils.convertClassNameToResourcePath(className) + ClassUtils.CLASS_FILE_SUFFIX);
        return bytecode != null && RegistrableTypes.referencesLoad(bytecode, loader);
    }

}

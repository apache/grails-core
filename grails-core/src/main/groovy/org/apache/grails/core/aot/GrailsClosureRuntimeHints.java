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
import java.net.URL;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.util.ClassUtils;

import org.apache.grails.common.aot.RegistrableTypes;
import org.apache.grails.core.plugins.PluginDescriptor;
import org.apache.grails.core.plugins.PluginUtils;

/**
 * Registers the closures of the framework and of the plugins, which Groovy dispatches through.
 *
 * <p>Calling a closure goes through {@code doCall}, and Groovy reads its parameter types
 * reflectively to choose an overload. In an ahead-of-time image those types are stripped unless
 * something asks for them, and the call fails where the closure is used rather than at start-up.
 * The framework ships thousands of closures across its plugins, so naming them individually would
 * be neither complete nor stable. A plugin's closures are called the same way whether or not the class
 * they are in is statically compiled, since a method that takes a closure, such as {@code each}, calls it
 * dynamically.</p>
 *
 * <p>They are found here instead, while the hints are being written. That happens during the build,
 * on an ordinary JVM with the full classpath, so scanning is available -- it is only the image that
 * cannot do it. A closure whose own bytecode does not resolve is skipped: the GSP compiler's Ant
 * task is on the compile classpath but Ant is not on the runtime one, and registering it would make
 * the image analysis parse a class whose supertype is absent, failing the build.</p>
 *
 * <p>The framework's closures are in its own packages. A plugin's may be in any package, so they are looked
 * for beside the class each plugin's descriptor names, in the same JAR or classes directory. Elsewhere on the
 * classpath only the closures of a class named as a plugin's is, {@code *GrailsPlugin}, are looked for: the others
 * of a library that is not a plugin are left out, and so are the application's own closures, which the Grails Gradle plugin registers with its other classes from the build's output.</p>
 *
 * <p>Where the plugins are listed is carried into the image as well, since that is read to find
 * them at all and an image carries a resource only when it has been asked to.</p>
 *
 * @since 8.0
 */
public class GrailsClosureRuntimeHints implements RuntimeHintsRegistrar {

    private static final Log logger = LogFactory.getLog(GrailsClosureRuntimeHints.class);

    /**
     * Where the plugins are listed, read to find them at all. Written out rather than taken from
     * {@code FactoriesLoaderSupport}, whose constant is a Groovy property and so not visible here.
     */
    private static final String PLUGIN_LISTING = "META-INF/grails.factories";

    /** What the class file of a closure is named, one written inside another closure included. */
    private static final String CLOSURES = "**/*_closure*.class";

    /**
     * Where the framework's closures are found: its own packages, old and new, and the plugin descriptors,
     * which a plugin may declare in any package of its choosing -- the asset pipeline names its own
     * {@code asset.pipeline}, and its bean definitions are closures the container calls while the context
     * is built.
     */
    private static final String[] PATTERNS = {
        ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + "grails/" + CLOSURES,
        ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + "org/grails/" + CLOSURES,
        ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + "org/apache/grails/" + CLOSURES,
        ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + "**/*GrailsPlugin$*_closure*.class"
    };

    @Override
    public void registerHints(RuntimeHints hints, @Nullable ClassLoader classLoader) {
        hints.resources().registerPattern(PLUGIN_LISTING);
        ClassLoader loader = (classLoader != null) ? classLoader : ClassUtils.getDefaultClassLoader();
        ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(loader);
        MetadataReaderFactory metadataReaderFactory = new CachingMetadataReaderFactory(resolver);
        Set<String> found = new LinkedHashSet<>();
        int registered = 0;
        for (String pattern : patterns(loader)) {
            Resource[] resources;
            try {
                resources = resolver.getResources(pattern);
            }
            catch (IOException ex) {
                logger.warn("Unable to scan for Grails closures matching " + pattern, ex);
                continue;
            }
            for (Resource resource : resources) {
                String className = classNameOf(metadataReaderFactory, resource);
                if (className != null && found.add(className) && registrable(className, loader)) {
                    hints.reflection().registerTypeIfPresent(loader, className,
                            MemberCategory.INVOKE_DECLARED_METHODS,
                            MemberCategory.INVOKE_DECLARED_CONSTRUCTORS);
                    registered++;
                }
            }
        }
        logger.debug("Registered " + registered + " Grails closures for reflection");
    }

    /** Where closures are looked for: the framework's packages, and everything beside each plugin's class. */
    private static Set<String> patterns(ClassLoader loader) {
        Set<String> patterns = new LinkedHashSet<>(List.of(PATTERNS));
        for (PluginDescriptor descriptor : PluginUtils.scanPluginDescriptorResources(loader)) {
            for (String pluginClass : descriptor.getProvidedPlugins()) {
                String classFile = ClassUtils.convertClassNameToResourcePath(pluginClass) + ClassUtils.CLASS_FILE_SUFFIX;
                URL location = loader.getResource(classFile);
                if (location != null) {
                    patterns.add(ClasspathRoots.of(location, classFile) + CLOSURES);
                }
            }
        }
        return patterns;
    }

    /**
     * Whether the closure can be kept. Both questions are asked: the GSP compiler's task extends an
     * Ant type absent at run time and its closures reach it through invokedynamic, so nothing in
     * their own bytecode reveals it, while the JSP closures load cleanly and name an absent class in
     * a method body.
     *
     * <p>The bytecode read is what the class loader gives for the name, which need not be the file that was found:
     * a multi-release JAR has several of one name, and only the one for this version of Java is used.</p>
     */
    private boolean registrable(String className, ClassLoader loader) {
        if (!RegistrableTypes.loads(className, loader) || !enclosingLoads(className, loader)) {
            return false;
        }
        InputStream bytecode = loader.getResourceAsStream(
                ClassUtils.convertClassNameToResourcePath(className) + ClassUtils.CLASS_FILE_SUFFIX);
        return bytecode != null && RegistrableTypes.referencesLoad(bytecode, loader);
    }

    /**
     * Whether the class the closure was written inside can be loaded.
     *
     * <p>A closure loads without it -- it extends {@code Closure} and nothing else -- so asking only
     * about the closure lets one through whose surroundings are absent. Registering it makes the
     * image analyse it, and analysing a closure means reading the method it was written in: the test
     * support ships closures written inside a Spock specification, and an application that does not
     * test with Spock has no {@code spock.lang.Specification} for the image to read, which fails the
     * build rather than the closure.</p>
     */
    boolean enclosingLoads(String className, ClassLoader loader) {
        int closure = className.indexOf("$_");
        if (closure < 0) {
            return true;
        }
        return RegistrableTypes.loads(className.substring(0, closure), loader);
    }

    @Nullable
    private String classNameOf(MetadataReaderFactory factory, Resource resource) {
        try {
            return factory.getMetadataReader(resource).getClassMetadata().getClassName();
        }
        catch (IOException | RuntimeException ex) {
            return null;
        }
    }

}

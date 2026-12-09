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
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.MultiValueMap;

import grails.plugins.metadata.PluginDefinition;
import org.apache.grails.common.aot.RegistrableTypes;
import org.apache.grails.core.plugins.PluginUtils;

/**
 * Registers what finding and initializing plugins reads: the {@code META-INF/grails/plugins.imports}
 * index, each plugin's {@code META-INF/grails/plugins/<name>/plugin.properties} descriptor, its
 * namespaced configuration and view manifest when present, reflection hints for class-backed plugins
 * and their {@code @Conditional} condition implementations, and bytecode resources for meta-annotations
 * traversed during discovery.
 *
 * @since 9.0
 */
public class GrailsPluginRuntimeHints implements RuntimeHintsRegistrar {

    private static final String CONDITIONAL_ANNOTATION = Conditional.class.getName();

    @Override
    public void registerHints(RuntimeHints hints, @Nullable ClassLoader classLoader) {
        hints.resources().registerPattern(PluginUtils.PLUGINS_IMPORTS_PATH);
        ClassLoader loader = (classLoader != null) ? classLoader : ClassUtils.getDefaultClassLoader();
        if (loader == null) {
            return;
        }
        MetadataReaderFactory metadataReaderFactory = new CachingMetadataReaderFactory(new DefaultResourceLoader(loader));
        for (PluginDefinition definition : PluginUtils.scanPluginDescriptorResources(loader).values()) {
            registerPluginResources(hints, loader, definition.getPluginName());
            String pluginClass = definition.getPluginClass();
            if (RegistrableTypes.loads(pluginClass, loader)) {
                hints.reflection().registerTypeIfPresent(loader, pluginClass,
                        MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                        MemberCategory.INVOKE_PUBLIC_METHODS,
                        MemberCategory.INVOKE_DECLARED_METHODS,
                        MemberCategory.ACCESS_DECLARED_FIELDS);
                hints.resources().registerPattern(ClassUtils.convertClassNameToResourcePath(pluginClass) +
                        ClassUtils.CLASS_FILE_SUFFIX);
                registerConditionalHints(hints, loader, metadataReaderFactory, pluginClass);
            }
        }
    }

    private static void registerConditionalHints(
            RuntimeHints hints,
            ClassLoader loader,
            MetadataReaderFactory metadataReaderFactory,
            String pluginClass) {
        AnnotationMetadata metadata;
        try {
            metadata = metadataReaderFactory.getMetadataReader(pluginClass).getAnnotationMetadata();
        }
        catch (IOException e) {
            return;
        }
        if (!metadata.isAnnotated(CONDITIONAL_ANNOTATION)) {
            return;
        }
        Set<String> annotationTypes = metadata.getAnnotationTypes();
        for (String annotationType : annotationTypes) {
            registerAnnotationBytecodeResource(hints, loader, annotationType);
            for (String metaType : metadata.getMetaAnnotationTypes(annotationType)) {
                registerAnnotationBytecodeResource(hints, loader, metaType);
            }
        }
        MultiValueMap<String, Object> attributes = metadata.getAllAnnotationAttributes(CONDITIONAL_ANNOTATION, true);
        if (attributes == null) {
            return;
        }
        List<Object> values = attributes.get("value");
        if (values == null) {
            return;
        }
        for (Object value : values) {
            if (value instanceof String[] classNames) {
                for (String conditionClass : classNames) {
                    if (RegistrableTypes.loads(conditionClass, loader)) {
                        hints.reflection().registerTypeIfPresent(loader, conditionClass,
                                MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                                MemberCategory.INVOKE_PUBLIC_METHODS);
                    }
                }
            }
        }
    }

    private static void registerAnnotationBytecodeResource(RuntimeHints hints, ClassLoader loader, String annotationType) {
        if (annotationType.startsWith("java.")) {
            return;
        }
        String resourcePath = ClassUtils.convertClassNameToResourcePath(annotationType) + ClassUtils.CLASS_FILE_SUFFIX;
        registerResourceIfPresent(hints, loader, resourcePath);
    }

    private static void registerPluginResources(RuntimeHints hints, ClassLoader loader, String pluginName) {
        registerResourceIfPresent(hints, loader, PluginUtils.getPluginDescriptorPath(pluginName));
        registerResourceIfPresent(hints, loader, PluginUtils.getLegacyPluginPropertiesPath(pluginName));
        registerResourceIfPresent(hints, loader, PluginUtils.getPluginConfigPath(pluginName, PluginUtils.PLUGIN_YML_CONFIG));
        registerResourceIfPresent(hints, loader, PluginUtils.getPluginConfigPath(pluginName, PluginUtils.PLUGIN_GROOVY_CONFIG));
        registerResourceIfPresent(hints, loader, PluginUtils.getPluginViewsPath(pluginName));
    }

    private static void registerResourceIfPresent(RuntimeHints hints, ClassLoader loader, String resourcePath) {
        if (loader.getResource(resourcePath) != null) {
            hints.resources().registerPattern(resourcePath);
        }
    }

}

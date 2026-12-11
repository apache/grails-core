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
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.grails.core.plugins;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.ConfigurationCondition;
import org.springframework.context.expression.StandardBeanExpressionResolver;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.MultiValueMap;

import grails.plugins.exceptions.PluginException;

/**
 * Evaluates Spring {@link Conditional} annotations (including {@code @Profile}, {@code @ConditionalOnProperty},
 * {@code @ConditionalOnClass}, {@code @ConditionalOnResource}, {@code @ConditionalOnExpression}, and custom
 * {@link Condition} implementations) declared on Grails {@code Plugin} classes during plugin discovery.
 *
 * <p>Metadata is read through ASM ({@link MetadataReaderFactory}) whenever bytecode is available on the
 * classpath so conditions such as {@code @ConditionalOnClass} can be evaluated without loading or linking
 * the plugin class. Bean-level conditions ({@link ConfigurationCondition.ConfigurationPhase#REGISTER_BEAN},
 * such as {@code @ConditionalOnBean} or {@code @ConditionalOnMissingBean}) are rejected with a
 * {@link PluginException} because discovery runs before the bean factory is populated.</p>
 *
 * @since 10.0
 */
final class PluginConditionEvaluator {

    private static final String CONDITIONAL_ANNOTATION = Conditional.class.getName();
    private static final String ON_PLUGIN_CONDITION = OnPluginCondition.class.getName();

    private PluginConditionEvaluator() {
    }

    record Evaluation(boolean matched, @Nullable String reason) {
        static final Evaluation MATCHED = new Evaluation(true, null);
    }

    /**
     * Evaluates {@code @Conditional} annotations on a plugin class from its bytecode resource without loading
     * the class.
     *
     * @return the evaluation result, or {@code null} if the class resource does not exist on the class path
     */
    static @Nullable Evaluation evaluate(
            String pluginName,
            String pluginClassName,
            MetadataReaderFactory metadataReaderFactory,
            Environment environment,
            ResourceLoader resourceLoader,
            ClassLoader classLoader) {
        AnnotationMetadata metadata;
        try {
            metadata = metadataReaderFactory.getMetadataReader(pluginClassName).getAnnotationMetadata();
        }
        catch (IOException e) {
            // Class bytecode is missing; let ClasspathPluginFinder report the standard missing-class error.
            return null;
        }
        return evaluateMetadata(pluginName, pluginClassName, metadata, environment, resourceLoader, classLoader, null, false);
    }

    /**
     * Evaluates {@code @Conditional} annotations on a directly registered plugin class, preferring ASM
     * bytecode metadata when available and falling back to reflection for dynamically generated classes.
     */
    static Evaluation evaluate(
            String pluginName,
            Class<?> pluginClass,
            MetadataReaderFactory metadataReaderFactory,
            Environment environment,
            ResourceLoader resourceLoader,
            ClassLoader classLoader) {
        AnnotationMetadata metadata;
        try {
            metadata = metadataReaderFactory.getMetadataReader(pluginClass.getName()).getAnnotationMetadata();
        }
        catch (IOException e) {
            metadata = AnnotationMetadata.introspect(pluginClass);
        }
        return evaluateMetadata(pluginName, pluginClass.getName(), metadata, environment, resourceLoader, classLoader, null, false);
    }

    /**
     * Evaluates deferred plugin-presence conditions ({@code @ConditionalOnPlugin} and
     * {@code @ConditionalOnMissingPlugin}) against the current candidate plugin set.
     */
    static Evaluation evaluatePluginPresence(
            PluginInfo plugin,
            PluginDiscovery activeView,
            MetadataReaderFactory metadataReaderFactory,
            Environment environment,
            ResourceLoader resourceLoader,
            ClassLoader classLoader) {
        AnnotationMetadata metadata;
        try {
            metadata = metadataReaderFactory.getMetadataReader(plugin.getPluginClass().getName()).getAnnotationMetadata();
        }
        catch (IOException e) {
            metadata = AnnotationMetadata.introspect(plugin.getPluginClass());
        }
        return evaluateMetadata(plugin.getName(), plugin.getPluginClass().getName(), metadata,
                environment, resourceLoader, classLoader, activeView, true);
    }

    private static Evaluation evaluateMetadata(
            String pluginName,
            String pluginClassName,
            AnnotationMetadata metadata,
            Environment environment,
            ResourceLoader resourceLoader,
            ClassLoader classLoader,
            @Nullable PluginDiscovery activeView,
            boolean pluginPresenceOnly) {
        if (!metadata.isAnnotated(CONDITIONAL_ANNOTATION)) {
            return Evaluation.MATCHED;
        }
        List<Condition> conditions = instantiateConditions(pluginName, pluginClassName, metadata, classLoader);
        if (conditions.isEmpty()) {
            return Evaluation.MATCHED;
        }
        AnnotationAwareOrderComparator.sort(conditions);
        PluginConditionContext context = new PluginConditionContext(environment, resourceLoader, classLoader, activeView);
        for (Condition condition : conditions) {
            boolean isPluginPresence = ON_PLUGIN_CONDITION.equals(condition.getClass().getName());
            if (pluginPresenceOnly != isPluginPresence) {
                continue;
            }
            if (condition instanceof ConfigurationCondition configCondition &&
                    configCondition.getConfigurationPhase() == ConfigurationCondition.ConfigurationPhase.REGISTER_BEAN) {
                throw new PluginException(
                        "Grails plugin [" + pluginName + "] (" + pluginClassName + ") declares bean-level condition [" +
                                condition.getClass().getName() + "], which cannot be evaluated during plugin " +
                                "discovery before the bean factory is populated. Move bean-level @Conditional " +
                                "annotations to the plugin's beans block or @AutoConfiguration class.");
            }
            if (condition instanceof SpringBootCondition bootCondition) {
                ConditionOutcome outcome = bootCondition.getMatchOutcome(context, metadata);
                if (!outcome.isMatch()) {
                    String message = outcome.getMessage();
                    return new Evaluation(false, message != null && !message.isBlank() ?
                            message : condition.getClass().getName() + " did not match");
                }
            }
            else if (!condition.matches(context, metadata)) {
                return new Evaluation(false, condition.getClass().getName() + " did not match");
            }
        }
        return Evaluation.MATCHED;
    }

    private static List<Condition> instantiateConditions(
            String pluginName,
            String pluginClassName,
            AnnotationMetadata metadata,
            ClassLoader classLoader) {
        MultiValueMap<String, Object> attributes = metadata.getAllAnnotationAttributes(CONDITIONAL_ANNOTATION, true);
        if (attributes == null) {
            return List.of();
        }
        List<Object> values = attributes.get("value");
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<Condition> conditions = new ArrayList<>();
        for (Object value : values) {
            if (value instanceof String[] classNames) {
                for (String className : classNames) {
                    conditions.add(instantiateCondition(pluginName, pluginClassName, className, classLoader));
                }
            }
            else if (value instanceof Class<?>[] classes) {
                for (Class<?> conditionClass : classes) {
                    conditions.add(instantiateCondition(pluginName, pluginClassName, conditionClass.getName(), classLoader));
                }
            }
        }
        return conditions;
    }

    private static Condition instantiateCondition(
            String pluginName,
            String pluginClassName,
            String conditionClassName,
            ClassLoader classLoader) {
        try {
            Class<?> conditionClass = ClassUtils.forName(conditionClassName, classLoader);
            return (Condition) BeanUtils.instantiateClass(conditionClass);
        }
        catch (ClassNotFoundException | LinkageError | RuntimeException e) {
            throw new PluginException(
                    "Grails plugin [" + pluginName + "] (" + pluginClassName + ") declared @Conditional class [" +
                            conditionClassName + "] which could not be instantiated", e);
        }
    }

    private static final class PluginConditionContext implements ConditionContext {

        private final Environment environment;
        private final ResourceLoader resourceLoader;
        private final ClassLoader classLoader;
        private final DefaultListableBeanFactory beanFactory;

        PluginConditionContext(Environment environment, ResourceLoader resourceLoader, ClassLoader classLoader,
                @Nullable PluginDiscovery activeView) {
            this.environment = environment;
            this.resourceLoader = resourceLoader;
            this.classLoader = classLoader;
            this.beanFactory = new DefaultListableBeanFactory();
            this.beanFactory.setBeanClassLoader(classLoader);
            this.beanFactory.setBeanExpressionResolver(new StandardBeanExpressionResolver(classLoader));
            if (activeView != null) {
                this.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, activeView);
            }
        }

        @Override
        public BeanDefinitionRegistry getRegistry() {
            return beanFactory;
        }

        @Override
        public ConfigurableListableBeanFactory getBeanFactory() {
            return beanFactory;
        }

        @Override
        public Environment getEnvironment() {
            return environment;
        }

        @Override
        public ResourceLoader getResourceLoader() {
            return resourceLoader;
        }

        @Override
        public ClassLoader getClassLoader() {
            return classLoader;
        }
    }
}

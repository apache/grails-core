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
package org.grails.orm.hibernate.support.internal;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;

import javax.lang.model.element.Modifier;
import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import org.springframework.aot.generate.GeneratedMethod;
import org.springframework.aot.generate.GenerationContext;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.HierarchicalBeanFactory;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.aot.BeanFactoryInitializationCode;
import org.springframework.beans.factory.aot.BeanRegistrationAotContribution;
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor;
import org.springframework.beans.factory.aot.BeanRegistrationCode;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragments;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragmentsDecorator;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.AliasRegistry;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.ResolvableType;
import org.springframework.core.SimpleAliasRegistry;
import org.springframework.core.env.Environment;
import org.springframework.core.env.EnvironmentCapable;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.io.ResourceLoader;
import org.springframework.javapoet.CodeBlock;

import org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean;
import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory;
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory;
import org.grails.datastore.gorm.jdbc.connections.internal.DataSourceConnectionConfiguration;

/**
 * <p><strong>Internal API. Do not use it from application or plugin code.</strong> It is public only because Spring's
 * AOT service loader and generated initializers invoke it across packages. It is not part of the supported Grails API:
 * it carries no compatibility promise, and it can change or be removed in any release, including a patch release,
 * without a deprecation period.</p>
 *
 * <p>Computes non-instantiating {@link DataSource} product-type metadata for registrar-created
 * {@link InstanceFactoryBean} definitions and emits a generated AOT runtime refresher so that runtime overrides
 * (such as toggling {@code transactionAware}, {@code lazy}, or {@code type}) recompute both {@code targetType} and
 * {@link FactoryBean#OBJECT_TYPE_ATTRIBUTE} before eager dependency resolution without instantiating
 * {@code hibernateDatastore} or {@code dataSourceConnectionSourceFactory}.</p>
 *
 * @since 8.0.3
 */
public class HibernateDataSourceProductTypeAotProcessor
        implements BeanFactoryInitializationAotProcessor, BeanRegistrationAotProcessor, Ordered {

    public static final String DATA_SOURCE_NAME_ATTRIBUTE =
            HibernateDataSourceProductTypeAotProcessor.class.getName() + ".dataSourceName";

    private static final String GENERATED_STANDARD_FACTORY_ATTRIBUTE =
            HibernateDataSourceProductTypeAotProcessor.class.getName() + ".generatedStandardFactory";
    private static final String DATA_SOURCE_CONNECTION_SOURCE_FACTORY_BEAN = "dataSourceConnectionSourceFactory";

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    @Nullable
    public BeanRegistrationAotContribution processAheadOfTime(RegisteredBean registeredBean) {
        RootBeanDefinition beanDefinition = registeredBean.getMergedBeanDefinition();
        Object attribute = beanDefinition.getAttribute(DATA_SOURCE_NAME_ATTRIBUTE);
        if (attribute instanceof String dataSourceName && isInstanceFactoryBeanDefinition(beanDefinition)) {
            BeanDefinitionRegistry registry = registeredBean.getBeanFactory() instanceof BeanDefinitionRegistry definitionRegistry ?
                    definitionRegistry :
                    null;
            if (registry != null) {
                if (!usesStandardDataSourceFactory(registry, false)) {
                    return null;
                }
                if (hasExplicitProductTypeOverride(beanDefinition, resolveDataSourceType(registry, null, dataSourceName))) {
                    return null;
                }
            }
            return BeanRegistrationAotContribution.withCustomCodeFragments(fragments ->
                    new BeanRegistrationCodeFragmentsDecorator(fragments) {
                        @Override
                        public CodeBlock generateSetBeanDefinitionPropertiesCode(
                                GenerationContext generationContext,
                                BeanRegistrationCode beanRegistrationCode,
                                RootBeanDefinition targetBeanDefinition,
                                Predicate<String> attributeFilter) {
                            return super.generateSetBeanDefinitionPropertiesCode(
                                    generationContext,
                                    beanRegistrationCode,
                                    targetBeanDefinition,
                                    attributeName -> DATA_SOURCE_NAME_ATTRIBUTE.equals(attributeName) ||
                                            attributeFilter.test(attributeName));
                        }
                    });
        }
        if (!registeredBean.isInnerBean() && isGeneratedStandardFactoryCandidate(registeredBean, beanDefinition)) {
            return BeanRegistrationAotContribution.withCustomCodeFragments(fragments ->
                    new BeanRegistrationCodeFragmentsDecorator(fragments) {
                        @Override
                        public CodeBlock generateReturnCode(
                                GenerationContext generationContext,
                                BeanRegistrationCode beanRegistrationCode) {
                            CodeBlock.Builder code = CodeBlock.builder();
                            code.addStatement("$T.markGeneratedStandardFactory($L)",
                                    HibernateDataSourceProductTypeAotProcessor.class,
                                    BeanRegistrationCodeFragments.BEAN_DEFINITION_VARIABLE);
                            code.add(super.generateReturnCode(generationContext, beanRegistrationCode));
                            return code.build();
                        }
                    });
        }
        return null;
    }

    @Override
    @Nullable
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beanFactory) {
        Map<String, RegistrarDataSourceEntry> registrarDataSources = collectRegistrarDataSources(beanFactory);
        if (registrarDataSources.isEmpty()) {
            return null;
        }
        return (generationContext, beanFactoryInitializationCode) ->
                contribute(registrarDataSources, beanFactoryInitializationCode);
    }

    /**
     * Resolves the most specific reliably known {@link DataSource} product type for a registrar-created
     * {@code dataSource} or {@code dataSource_<name>} bean definition without instantiating any beans.
     */
    public static Class<? extends DataSource> resolveDataSourceType(
            BeanDefinitionRegistry registry,
            @Nullable PropertyResolver explicitEnvironment,
            String dataSourceName) {
        return resolveDataSourceType(registry, explicitEnvironment, dataSourceName, false);
    }

    private static Class<? extends DataSource> resolveDataSourceType(
            BeanDefinitionRegistry registry,
            @Nullable PropertyResolver explicitEnvironment,
            String dataSourceName,
            boolean allowGeneratedStandardFactory) {
        if (!usesStandardDataSourceFactory(registry, allowGeneratedStandardFactory)) {
            return DataSource.class;
        }
        PropertyResolver environment = explicitEnvironment != null ? explicitEnvironment : resolveEnvironment(registry);
        if (environment == null) {
            return DataSource.class;
        }
        return DataSourceConnectionConfiguration.resolveProductType(
                dataSourceName, environment, resolveClassLoader(registry));
    }

    /**
     * Invoked by generated AOT bean-definition code for the standard {@code dataSourceConnectionSourceFactory}
     * definition to record its exact generated instance supplier so runtime replacements or supplier mutations are
     * detected and fall back conservatively to {@link DataSource}.
     */
    public static void markGeneratedStandardFactory(RootBeanDefinition beanDefinition) {
        if (beanDefinition.getFactoryMethodName() == null &&
                isStandardDataSourceFactoryClass(beanDefinition.getBeanClassName())) {
            beanDefinition.setAttribute(
                    GENERATED_STANDARD_FACTORY_ATTRIBUTE,
                    new TrustedGeneratedFactory(beanDefinition, beanDefinition.getInstanceSupplier()));
        }
    }

    /**
     * Synchronizes both the generic {@link InstanceFactoryBean} target type and
     * {@link FactoryBean#OBJECT_TYPE_ATTRIBUTE} on a registrar-created data source definition.
     */
    public static void applyDataSourceProductType(
            RootBeanDefinition beanDefinition,
            Class<? extends DataSource> productType) {
        beanDefinition.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean.class, productType));
        beanDefinition.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, productType);
    }

    /**
     * Invoked by generated AOT {@code ApplicationContextInitializer} code to refresh registrar-created data source
     * product types against the runtime {@link Environment} before eager dependency resolution.
     */
    public static void registerRuntimeProductTypeRefresher(
            DefaultListableBeanFactory beanFactory,
            Environment environment,
            ResourceLoader resourceLoader,
            Map<String, String> registrarDataSources,
            Map<String, Class<? extends DataSource>> buildTimeTypes) {
        RuntimeRefreshState state = new RuntimeRefreshState(registrarDataSources, buildTimeTypes);
        refreshDataSourceProductTypes(beanFactory, environment, state);
        if (resourceLoader instanceof ConfigurableApplicationContext applicationContext) {
            applicationContext.addBeanFactoryPostProcessor(
                    new RuntimeDataSourceProductTypeRefresher(applicationContext, state));
        }
    }

    private static void refreshDataSourceProductTypes(
            DefaultListableBeanFactory beanFactory,
            @Nullable PropertyResolver fallbackEnvironment,
            RuntimeRefreshState state) {
        PropertyResolver environment = resolveEnvironment(beanFactory);
        if (environment == null) {
            environment = fallbackEnvironment;
        }
        boolean updated = false;
        for (Map.Entry<String, String> entry : state.registrarDataSources.entrySet()) {
            String beanName = entry.getKey();
            String dataSourceName = entry.getValue();
            if (!beanFactory.containsBeanDefinition(beanName) || beanFactory.containsSingleton(beanName)) {
                continue;
            }
            BeanDefinition beanDefinition = beanFactory.getBeanDefinition(beanName);
            if (!(beanDefinition instanceof RootBeanDefinition rootBeanDefinition)) {
                continue;
            }
            if (!isInstanceFactoryBeanDefinition(rootBeanDefinition)) {
                continue;
            }
            if (!dataSourceName.equals(rootBeanDefinition.getAttribute(DATA_SOURCE_NAME_ATTRIBUTE))) {
                continue;
            }
            BeanDefinition trackedDefinition = state.trackedDefinitions.get(beanName);
            if (trackedDefinition != null && trackedDefinition != rootBeanDefinition) {
                continue;
            }
            Class<? extends DataSource> previouslyApplied = state.lastAppliedTypes.get(beanName);
            if (previouslyApplied != null) {
                if (hasExplicitProductTypeOverride(rootBeanDefinition, previouslyApplied)) {
                    continue;
                }
            }
            else {
                if (rootBeanDefinition.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) != null) {
                    continue;
                }
                Class<? extends DataSource> buildTimeType = state.buildTimeTypes.get(beanName);
                if (buildTimeType != null && hasExplicitProductTypeOverride(rootBeanDefinition, buildTimeType)) {
                    continue;
                }
            }
            Class<? extends DataSource> productType = resolveDataSourceType(
                    beanFactory, environment, dataSourceName, true);
            applyDataSourceProductType(rootBeanDefinition, productType);
            state.trackedDefinitions.put(beanName, rootBeanDefinition);
            state.lastAppliedTypes.put(beanName, productType);
            updated = true;
        }
        if (updated) {
            beanFactory.clearMetadataCache();
        }
    }

    private static Map<String, RegistrarDataSourceEntry> collectRegistrarDataSources(
            ConfigurableListableBeanFactory beanFactory) {
        BeanDefinitionRegistry registry = beanFactory instanceof BeanDefinitionRegistry definitionRegistry ?
                definitionRegistry :
                null;
        if (registry != null && !usesStandardDataSourceFactory(registry, false)) {
            return Collections.emptyMap();
        }
        Map<String, RegistrarDataSourceEntry> registrarDataSources = new LinkedHashMap<>();
        for (String beanName : beanFactory.getBeanDefinitionNames()) {
            BeanDefinition beanDefinition = beanFactory.getBeanDefinition(beanName);
            Object attribute = beanDefinition.getAttribute(DATA_SOURCE_NAME_ATTRIBUTE);
            if (attribute instanceof String dataSourceName &&
                    isInstanceFactoryBeanDefinition(beanDefinition)) {
                Class<? extends DataSource> buildTimeType = registry != null ?
                        resolveDataSourceType(registry, null, dataSourceName) :
                        DataSource.class;
                if (registry != null && hasExplicitProductTypeOverride(beanDefinition, buildTimeType)) {
                    continue;
                }
                registrarDataSources.put(beanName, new RegistrarDataSourceEntry(dataSourceName, buildTimeType));
            }
        }
        return registrarDataSources;
    }

    private static boolean hasExplicitProductTypeOverride(
            BeanDefinition beanDefinition,
            Class<? extends DataSource> predictedType) {
        Object declaredObjectType = beanDefinition.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE);
        if (declaredObjectType != null) {
            if (declaredObjectType instanceof Class<?> declaredClass) {
                if (declaredClass != predictedType) {
                    return true;
                }
            }
            else if (declaredObjectType instanceof ResolvableType resolvableType) {
                Class<?> resolved = resolvableType.resolve();
                if (resolved == null || resolved != predictedType) {
                    return true;
                }
            }
            else {
                return true;
            }
        }
        Class<?> targetProductType = beanDefinition.getResolvableType()
                .as(InstanceFactoryBean.class)
                .getGeneric(0)
                .resolve();
        return targetProductType != null && targetProductType != predictedType;
    }

    private static boolean isInstanceFactoryBeanDefinition(BeanDefinition beanDefinition) {
        if (InstanceFactoryBean.class.getName().equals(beanDefinition.getBeanClassName())) {
            return true;
        }
        Class<?> resolved = beanDefinition.getResolvableType().resolve();
        return resolved == InstanceFactoryBean.class;
    }

    private static void contribute(
            Map<String, RegistrarDataSourceEntry> registrarDataSources,
            BeanFactoryInitializationCode beanFactoryInitializationCode) {
        GeneratedMethod method = beanFactoryInitializationCode.getMethods()
                .add("refreshHibernateDataSourceProductTypes", builder -> {
                    builder.addJavadoc("Refresh registrar-created Hibernate data source product types against the runtime environment.");
                    builder.addModifiers(Modifier.PRIVATE, Modifier.STATIC);
                    builder.addParameter(DefaultListableBeanFactory.class,
                            BeanFactoryInitializationCode.BEAN_FACTORY_VARIABLE);
                    builder.addParameter(Environment.class, "environment");
                    builder.addParameter(ResourceLoader.class, "resourceLoader");
                    builder.addStatement("$T<$T, $T> dataSources = new $T<>()",
                            Map.class, String.class, String.class, LinkedHashMap.class);
                    builder.addStatement("$T<$T, $T<? extends $T>> buildTimeTypes = new $T<>()",
                            Map.class, String.class, Class.class, DataSource.class, LinkedHashMap.class);
                    for (Map.Entry<String, RegistrarDataSourceEntry> entry : registrarDataSources.entrySet()) {
                        builder.addStatement("dataSources.put($S, $S)", entry.getKey(), entry.getValue().dataSourceName());
                        builder.addStatement("buildTimeTypes.put($S, $T.class)",
                                entry.getKey(), entry.getValue().buildTimeType());
                    }
                    builder.addStatement("$T.registerRuntimeProductTypeRefresher($L, environment, resourceLoader, dataSources, buildTimeTypes)",
                            HibernateDataSourceProductTypeAotProcessor.class,
                            BeanFactoryInitializationCode.BEAN_FACTORY_VARIABLE);
                });
        beanFactoryInitializationCode.addInitializer(method.toMethodReference());
    }

    private static boolean isGeneratedStandardFactoryCandidate(
            RegisteredBean registeredBean,
            RootBeanDefinition beanDefinition) {
        ConfigurableListableBeanFactory beanFactory = registeredBean.getBeanFactory();
        String canonicalFactoryName = resolveCanonicalBeanName(beanFactory, DATA_SOURCE_CONNECTION_SOURCE_FACTORY_BEAN);
        if (canonicalFactoryName == null || !canonicalFactoryName.equals(registeredBean.getBeanName())) {
            return false;
        }
        if (beanFactory.containsSingleton(canonicalFactoryName)) {
            Object singleton = beanFactory.getSingleton(canonicalFactoryName);
            if (singleton == null || !isStandardDataSourceFactoryClass(singleton.getClass().getName())) {
                return false;
            }
        }
        return isGuaranteedStandardDataSourceFactoryDefinition(
                beanFactory, canonicalFactoryName, beanDefinition, false);
    }

    private static boolean isTrustedGeneratedStandardFactory(
            BeanDefinition definition,
            @Nullable Supplier<?> instanceSupplier) {
        Object marker = definition.getAttribute(GENERATED_STANDARD_FACTORY_ATTRIBUTE);
        return marker instanceof TrustedGeneratedFactory trusted &&
                trusted.matches(definition, instanceSupplier);
    }

    private static boolean usesStandardDataSourceFactory(
            BeanDefinitionRegistry registry,
            boolean allowGeneratedStandardFactory) {
        Object candidate = registry instanceof ConfigurableApplicationContext applicationContext ?
                applicationContext.getBeanFactory() :
                registry;
        String factoryBeanName = DATA_SOURCE_CONNECTION_SOURCE_FACTORY_BEAN;
        while (candidate != null) {
            factoryBeanName = resolveCanonicalBeanName(candidate, factoryBeanName);
            if (factoryBeanName == null) {
                return false;
            }
            if (candidate instanceof SingletonBeanRegistry singletonRegistry &&
                    singletonRegistry.containsSingleton(factoryBeanName)) {
                Object factory = singletonRegistry.getSingleton(factoryBeanName);
                return factory != null && isStandardDataSourceFactoryClass(factory.getClass().getName());
            }
            if (candidate instanceof BeanDefinitionRegistry definitionRegistry &&
                    definitionRegistry.containsBeanDefinition(factoryBeanName)) {
                BeanDefinition definition = definitionRegistry.getBeanDefinition(factoryBeanName);
                return isGuaranteedStandardDataSourceFactoryDefinition(
                        candidate, factoryBeanName, definition, allowGeneratedStandardFactory);
            }
            candidate = candidate instanceof HierarchicalBeanFactory hierarchical ?
                    hierarchical.getParentBeanFactory() :
                    null;
        }
        return true;
    }

    private static boolean isGuaranteedStandardDataSourceFactoryDefinition(
            Object candidate,
            String factoryBeanName,
            BeanDefinition definition,
            boolean allowGeneratedStandardFactory) {
        if (definition.getFactoryMethodName() != null) {
            return false;
        }
        if (definition instanceof AbstractBeanDefinition abstractBeanDefinition &&
                abstractBeanDefinition.getInstanceSupplier() != null &&
                (!allowGeneratedStandardFactory ||
                        !isTrustedGeneratedStandardFactory(definition, abstractBeanDefinition.getInstanceSupplier()))) {
            return false;
        }
        return isStandardDataSourceFactoryClass(resolveFactoryBeanClassName(candidate, factoryBeanName, definition));
    }

    @Nullable
    private static String resolveFactoryBeanClassName(
            Object candidate,
            String factoryBeanName,
            BeanDefinition definition) {
        String className = definition.getBeanClassName();
        if (className == null) {
            Class<?> resolved = definition.getResolvableType().resolve();
            if (resolved != null) {
                className = resolved.getName();
            }
        }
        if (className == null && candidate instanceof BeanFactory beanFactory) {
            try {
                Class<?> predicted = beanFactory.getType(factoryBeanName, false);
                if (predicted != null) {
                    className = predicted.getName();
                }
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return className;
    }

    private static boolean isStandardDataSourceFactoryClass(@Nullable String className) {
        return DataSourceConnectionSourceFactory.class.getName().equals(className) ||
                CachedDataSourceConnectionSourceFactory.class.getName().equals(className);
    }

    @Nullable
    private static PropertyResolver resolveEnvironment(BeanDefinitionRegistry registry) {
        if (registry instanceof EnvironmentCapable environmentCapable) {
            return environmentCapable.getEnvironment();
        }
        Object candidate = resolveSingletonBeanRegistry(registry);
        String environmentBeanName = ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME;
        while (candidate != null) {
            environmentBeanName = resolveCanonicalBeanName(candidate, environmentBeanName);
            if (environmentBeanName == null) {
                return null;
            }
            if (candidate instanceof SingletonBeanRegistry singletonRegistry &&
                    singletonRegistry.containsSingleton(environmentBeanName)) {
                Object environment = singletonRegistry.getSingleton(environmentBeanName);
                if (environment instanceof PropertyResolver propertyResolver) {
                    return propertyResolver;
                }
            }
            candidate = candidate instanceof HierarchicalBeanFactory hierarchical ?
                    hierarchical.getParentBeanFactory() :
                    null;
        }
        return null;
    }

    @Nullable
    private static String resolveCanonicalBeanName(Object candidate, String beanName) {
        if (candidate instanceof SimpleAliasRegistry simpleAliasRegistry) {
            return simpleAliasRegistry.canonicalName(beanName);
        }
        if (candidate instanceof AliasRegistry aliasRegistry && aliasRegistry.isAlias(beanName)) {
            return null;
        }
        return beanName;
    }

    @Nullable
    private static SingletonBeanRegistry resolveSingletonBeanRegistry(BeanDefinitionRegistry registry) {
        if (registry instanceof SingletonBeanRegistry singletonRegistry) {
            return singletonRegistry;
        }
        if (registry instanceof ConfigurableApplicationContext applicationContext) {
            return applicationContext.getBeanFactory();
        }
        return null;
    }

    @Nullable
    private static ClassLoader resolveClassLoader(BeanDefinitionRegistry registry) {
        Object candidate = registry instanceof ConfigurableApplicationContext applicationContext ?
                applicationContext.getBeanFactory() :
                registry;
        if (candidate instanceof ConfigurableBeanFactory configurableBeanFactory) {
            ClassLoader beanClassLoader = configurableBeanFactory.getBeanClassLoader();
            if (beanClassLoader != null) {
                return beanClassLoader;
            }
        }
        if (registry instanceof ResourceLoader resourceLoader) {
            return resourceLoader.getClassLoader();
        }
        return null;
    }

    private record RegistrarDataSourceEntry(String dataSourceName, Class<? extends DataSource> buildTimeType) {
    }

    private record TrustedGeneratedFactory(
            BeanDefinition beanDefinition,
            @Nullable Supplier<?> instanceSupplier) {

        private boolean matches(BeanDefinition definition, @Nullable Supplier<?> supplier) {
            return this.beanDefinition == definition && this.instanceSupplier == supplier;
        }
    }

    private static final class RuntimeRefreshState {

        private final Map<String, String> registrarDataSources;
        private final Map<String, Class<? extends DataSource>> buildTimeTypes;
        private final Map<String, BeanDefinition> trackedDefinitions = new LinkedHashMap<>();
        private final Map<String, Class<? extends DataSource>> lastAppliedTypes = new LinkedHashMap<>();

        private RuntimeRefreshState(
                Map<String, String> registrarDataSources,
                Map<String, Class<? extends DataSource>> buildTimeTypes) {
            this.registrarDataSources = registrarDataSources;
            this.buildTimeTypes = buildTimeTypes;
        }
    }

    private static final class RuntimeDataSourceProductTypeRefresher
            implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

        private final ConfigurableApplicationContext applicationContext;
        private final RuntimeRefreshState state;

        private RuntimeDataSourceProductTypeRefresher(
                ConfigurableApplicationContext applicationContext,
                RuntimeRefreshState state) {
            this.applicationContext = applicationContext;
            this.state = state;
        }

        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            if (registry instanceof DefaultListableBeanFactory defaultListableBeanFactory) {
                refreshDataSourceProductTypes(
                        defaultListableBeanFactory,
                        this.applicationContext.getEnvironment(),
                        this.state);
            }
        }

        @Override
        public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
            if (beanFactory instanceof DefaultListableBeanFactory defaultListableBeanFactory) {
                refreshDataSourceProductTypes(
                        defaultListableBeanFactory,
                        this.applicationContext.getEnvironment(),
                        this.state);
            }
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }
}

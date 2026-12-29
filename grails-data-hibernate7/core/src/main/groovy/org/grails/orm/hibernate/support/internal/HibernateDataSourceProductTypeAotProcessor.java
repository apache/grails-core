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

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.lang.model.element.Modifier;
import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import org.springframework.aot.generate.GeneratedMethod;
import org.springframework.asm.Type;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.HierarchicalBeanFactory;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.aot.BeanFactoryInitializationCode;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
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
import org.springframework.core.type.MethodMetadata;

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
public class HibernateDataSourceProductTypeAotProcessor implements BeanFactoryInitializationAotProcessor, Ordered {

    public static final String DATA_SOURCE_NAME_ATTRIBUTE =
            HibernateDataSourceProductTypeAotProcessor.class.getName() + ".dataSourceName";

    private static final String DATA_SOURCE_CONNECTION_SOURCE_FACTORY_BEAN = "dataSourceConnectionSourceFactory";

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    @Nullable
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beanFactory) {
        Map<String, String> registrarDataSources = collectRegistrarDataSources(beanFactory);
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
            boolean allowAotInstanceSupplier) {
        if (!usesStandardDataSourceFactory(registry, allowAotInstanceSupplier)) {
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
            Map<String, String> registrarDataSources) {
        refreshDataSourceProductTypes(beanFactory, environment, registrarDataSources);
        if (resourceLoader instanceof ConfigurableApplicationContext applicationContext) {
            applicationContext.addBeanFactoryPostProcessor(
                    new RuntimeDataSourceProductTypeRefresher(applicationContext, registrarDataSources));
        }
    }

    private static void refreshDataSourceProductTypes(
            DefaultListableBeanFactory beanFactory,
            @Nullable PropertyResolver fallbackEnvironment,
            Map<String, String> registrarDataSources) {
        PropertyResolver environment = resolveEnvironment(beanFactory);
        if (environment == null) {
            environment = fallbackEnvironment;
        }
        boolean updated = false;
        for (Map.Entry<String, String> entry : registrarDataSources.entrySet()) {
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
            Class<? extends DataSource> productType =
                    resolveDataSourceType(beanFactory, environment, dataSourceName, true);
            applyDataSourceProductType(rootBeanDefinition, productType);
            updated = true;
        }
        if (updated) {
            beanFactory.clearMetadataCache();
        }
    }

    private static Map<String, String> collectRegistrarDataSources(ConfigurableListableBeanFactory beanFactory) {
        BeanDefinitionRegistry registry = beanFactory instanceof BeanDefinitionRegistry definitionRegistry ?
                definitionRegistry :
                null;
        if (registry != null && !usesStandardDataSourceFactory(registry, false)) {
            return Collections.emptyMap();
        }
        Map<String, String> registrarDataSources = new LinkedHashMap<>();
        for (String beanName : beanFactory.getBeanDefinitionNames()) {
            BeanDefinition beanDefinition = beanFactory.getBeanDefinition(beanName);
            Object attribute = beanDefinition.getAttribute(DATA_SOURCE_NAME_ATTRIBUTE);
            if (attribute instanceof String dataSourceName &&
                    isInstanceFactoryBeanDefinition(beanDefinition)) {
                if (registry != null &&
                        hasExplicitProductTypeOverride(beanDefinition, resolveDataSourceType(registry, null, dataSourceName))) {
                    continue;
                }
                registrarDataSources.put(beanName, dataSourceName);
            }
        }
        return registrarDataSources;
    }

    private static boolean hasExplicitProductTypeOverride(
            BeanDefinition beanDefinition,
            Class<? extends DataSource> predictedType) {
        Object declaredObjectType = beanDefinition.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE);
        if (declaredObjectType instanceof Class<?> declaredClass && declaredClass != predictedType) {
            return true;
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
            Map<String, String> registrarDataSources,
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
                    for (Map.Entry<String, String> entry : registrarDataSources.entrySet()) {
                        builder.addStatement("dataSources.put($S, $S)", entry.getKey(), entry.getValue());
                    }
                    builder.addStatement("$T.registerRuntimeProductTypeRefresher($L, environment, resourceLoader, dataSources)",
                            HibernateDataSourceProductTypeAotProcessor.class,
                            BeanFactoryInitializationCode.BEAN_FACTORY_VARIABLE);
                });
        beanFactoryInitializationCode.addInitializer(method.toMethodReference());
    }

    private static boolean usesStandardDataSourceFactory(
            BeanDefinitionRegistry registry,
            boolean allowAotInstanceSupplier) {
        ClassLoader classLoader = resolveClassLoader(registry);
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
                        candidate, definitionRegistry, factoryBeanName, definition, classLoader, allowAotInstanceSupplier);
            }
            candidate = candidate instanceof HierarchicalBeanFactory hierarchical ?
                    hierarchical.getParentBeanFactory() :
                    null;
        }
        return true;
    }

    private static boolean isGuaranteedStandardDataSourceFactoryDefinition(
            Object candidate,
            BeanDefinitionRegistry definitionRegistry,
            String factoryBeanName,
            BeanDefinition definition,
            @Nullable ClassLoader classLoader,
            boolean allowAotInstanceSupplier) {
        String declaredClassName = resolveFactoryBeanClassName(candidate, factoryBeanName, definition);
        if (!isStandardDataSourceFactoryClass(declaredClassName)) {
            return false;
        }
        if (!allowAotInstanceSupplier &&
                definition instanceof AbstractBeanDefinition abstractBeanDefinition &&
                abstractBeanDefinition.getInstanceSupplier() != null) {
            return false;
        }
        String factoryMethodName = definition.getFactoryMethodName();
        if (factoryMethodName == null) {
            return true;
        }
        String ownerBeanName = definition.getFactoryBeanName();
        String declaringClassName = ownerBeanName != null ?
                resolveBeanClassName(candidate, definitionRegistry, ownerBeanName) :
                null;
        String exactMethodDescriptor = null;
        if (definition instanceof RootBeanDefinition root && root.getResolvedFactoryMethod() != null) {
            Method resolvedMethod = root.getResolvedFactoryMethod();
            if (declaringClassName == null) {
                declaringClassName = resolvedMethod.getDeclaringClass().getName();
            }
            exactMethodDescriptor = Type.getMethodDescriptor(resolvedMethod);
        }
        if (declaringClassName == null && definition instanceof AnnotatedBeanDefinition annotated) {
            MethodMetadata metadata = annotated.getFactoryMethodMetadata();
            if (metadata != null) {
                declaringClassName = metadata.getDeclaringClassName();
            }
        }
        if (declaringClassName == null) {
            declaringClassName = definition.getBeanClassName();
        }
        if (declaringClassName == null) {
            return false;
        }
        return StandardDataSourceFactoryMethodVerifier.returnsGuaranteedStandardFactory(
                classLoader,
                declaringClassName,
                factoryMethodName,
                exactMethodDescriptor,
                declaredClassName);
    }

    @Nullable
    private static String resolveBeanClassName(
            Object candidate,
            BeanDefinitionRegistry definitionRegistry,
            String beanName) {
        String canonicalName = resolveCanonicalBeanName(candidate, beanName);
        if (canonicalName == null) {
            return null;
        }
        if (candidate instanceof SingletonBeanRegistry singletonRegistry &&
                singletonRegistry.containsSingleton(canonicalName)) {
            Object singleton = singletonRegistry.getSingleton(canonicalName);
            if (singleton != null) {
                return singleton.getClass().getName();
            }
        }
        if (definitionRegistry.containsBeanDefinition(canonicalName)) {
            BeanDefinition ownerDefinition = definitionRegistry.getBeanDefinition(canonicalName);
            if (ownerDefinition.getBeanClassName() != null) {
                return ownerDefinition.getBeanClassName();
            }
            Class<?> resolved = ownerDefinition.getResolvableType().resolve();
            if (resolved != null) {
                return resolved.getName();
            }
        }
        if (candidate instanceof BeanFactory beanFactory) {
            try {
                Class<?> type = beanFactory.getType(canonicalName, false);
                if (type != null) {
                    return type.getName();
                }
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private static String resolveFactoryBeanClassName(
            Object candidate,
            String factoryBeanName,
            BeanDefinition definition) {
        if (definition.getFactoryMethodName() == null) {
            if (definition.getBeanClassName() != null) {
                return definition.getBeanClassName();
            }
            Class<?> resolved = definition.getResolvableType().resolve();
            if (resolved != null) {
                return resolved.getName();
            }
        } else {
            if (definition instanceof AnnotatedBeanDefinition annotated) {
                MethodMetadata metadata = annotated.getFactoryMethodMetadata();
                if (metadata != null && metadata.getReturnTypeName() != null) {
                    return metadata.getReturnTypeName();
                }
            }
            if (definition instanceof RootBeanDefinition root) {
                Class<?> targetType = root.getTargetType();
                if (targetType != null) {
                    return targetType.getName();
                }
                if (root.getResolvedFactoryMethod() != null) {
                    return root.getResolvedFactoryMethod().getReturnType().getName();
                }
            }
            Class<?> resolved = definition.getResolvableType().resolve();
            if (resolved != null) {
                return resolved.getName();
            }
        }
        if (candidate instanceof BeanFactory beanFactory) {
            try {
                Class<?> predicted = beanFactory.getType(factoryBeanName, false);
                if (predicted != null) {
                    return predicted.getName();
                }
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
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

    private static final class RuntimeDataSourceProductTypeRefresher
            implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

        private final ConfigurableApplicationContext applicationContext;
        private final Map<String, String> registrarDataSources;

        private RuntimeDataSourceProductTypeRefresher(
                ConfigurableApplicationContext applicationContext,
                Map<String, String> registrarDataSources) {
            this.applicationContext = applicationContext;
            this.registrarDataSources = registrarDataSources;
        }

        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            if (registry instanceof DefaultListableBeanFactory defaultListableBeanFactory) {
                refreshDataSourceProductTypes(
                        defaultListableBeanFactory,
                        this.applicationContext.getEnvironment(),
                        this.registrarDataSources);
            }
        }

        @Override
        public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
            if (beanFactory instanceof DefaultListableBeanFactory defaultListableBeanFactory) {
                refreshDataSourceProductTypes(
                        defaultListableBeanFactory,
                        this.applicationContext.getEnvironment(),
                        this.registrarDataSources);
            }
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }
}

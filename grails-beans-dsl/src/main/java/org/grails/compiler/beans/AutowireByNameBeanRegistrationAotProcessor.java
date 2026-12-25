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
package org.grails.compiler.beans;

import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.jspecify.annotations.Nullable;

import org.springframework.aot.generate.GenerationContext;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.ReflectionHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.aot.BeanRegistrationAotContribution;
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor;
import org.springframework.beans.factory.aot.BeanRegistrationCode;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragments;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragmentsDecorator;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.MethodMetadata;
import org.springframework.javapoet.CodeBlock;
import org.springframework.util.ClassUtils;

/**
 * Carries {@link AutowireByName} into ahead-of-time bean registrations and native-image reflection
 * hints, including for standalone Spring Boot AOT consumers that do not include {@code grails-core}.
 *
 * <p>Spring's standard bean-registration AOT generator omits {@code autowireMode} and registers only
 * annotated members for {@code @Bean} factory products. For beans marked with {@link AutowireByName},
 * this processor emits {@code beanDefinition.setAutowireMode(AUTOWIRE_BY_NAME)} and registers public
 * method reflection hints for the declared bean type and any concrete {@link AutowireByName#targetTypes()}
 * so unannotated JavaBean setters remain invocable in native images.</p>
 *
 * @since 9.0
 */
public class AutowireByNameBeanRegistrationAotProcessor implements BeanRegistrationAotProcessor {

    private static final String MARKER = AutowireByName.class.getName();

    @Override
    @Nullable
    public BeanRegistrationAotContribution processAheadOfTime(RegisteredBean registeredBean) {
        if (!handles(registeredBean)) {
            return null;
        }
        Set<Class<?>> hintTypes = new LinkedHashSet<>();
        hintTypes.add(registeredBean.getBeanClass());
        hintTypes.addAll(targetTypesOf(
                registeredBean.getBeanFactory(),
                registeredBean.getBeanName(),
                registeredBean.getMergedBeanDefinition()));
        return new AutowireByNameAotContribution(hintTypes);
    }

    /**
     * Whether this processor handles ahead-of-time {@code AUTOWIRE_BY_NAME} preservation for
     * {@code registeredBean}. Used by {@code grails-core}'s general autowire-mode AOT processor to
     * avoid emitting a duplicate {@code setAutowireMode} statement when both modules are present.
     *
     * @param registeredBean the bean being processed ahead of time
     * @return {@code true} when the bean is autowired by name via {@link AutowireByName}
     */
    public static boolean handles(RegisteredBean registeredBean) {
        RootBeanDefinition definition = registeredBean.getMergedBeanDefinition();
        if (definition.getAutowireMode() != AbstractBeanDefinition.AUTOWIRE_BY_NAME) {
            return false;
        }
        return isMarkedAutowireByName(registeredBean.getBeanFactory(), registeredBean.getBeanName(), definition);
    }

    /**
     * Concrete target types declared via {@link AutowireByName#targetTypes()} on the bean's factory
     * method, when the factory method returns an interface or supertype.
     *
     * @param beanFactory the owning bean factory
     * @param beanName the bean name
     * @param definition the merged bean definition
     * @return resolved concrete target types (possibly empty)
     */
    public static Set<Class<?>> targetTypesOf(ConfigurableListableBeanFactory beanFactory, String beanName,
            AbstractBeanDefinition definition) {
        Set<Class<?>> types = new LinkedHashSet<>();
        ClassLoader classLoader = beanFactory.getBeanClassLoader();
        if (definition instanceof RootBeanDefinition rootDefinition) {
            Method factoryMethod = rootDefinition.getResolvedFactoryMethod();
            if (factoryMethod != null) {
                AutowireByName annotation = AnnotatedElementUtils.findMergedAnnotation(factoryMethod, AutowireByName.class);
                if (annotation != null) {
                    try {
                        for (Class<?> targetType : annotation.targetTypes()) {
                            if (targetType != null) {
                                types.add(targetType);
                            }
                        }
                    }
                    catch (TypeNotPresentException | LinkageError ignored) {
                        // fall through to metadata lookup for individually resolvable names
                    }
                    ClassLoader methodClassLoader = factoryMethod.getDeclaringClass().getClassLoader();
                    resolveTargetTypeNames(
                            annotation.targetTypeNames(),
                            methodClassLoader != null ? methodClassLoader : classLoader,
                            types);
                    if (!types.isEmpty()) {
                        return types;
                    }
                }
            }
        }
        MethodMetadata factoryMethodMetadata = factoryMethodMetadataOf(beanFactory, beanName, definition);
        if (factoryMethodMetadata == null) {
            return types;
        }
        Map<String, Object> attributes = factoryMethodMetadata.getAnnotationAttributes(MARKER, true);
        if (attributes == null) {
            return types;
        }
        Object rawTargets = attributes.get("targetTypes");
        if (rawTargets instanceof String[] classNames) {
            resolveTargetTypeNames(classNames, classLoader, types);
        }
        Object rawTargetNames = attributes.get("targetTypeNames");
        if (rawTargetNames instanceof String[] classNames) {
            resolveTargetTypeNames(classNames, classLoader, types);
        }
        return types;
    }

    private static void resolveTargetTypeNames(String[] classNames, @Nullable ClassLoader classLoader,
            Set<Class<?>> types) {
        for (String className : classNames) {
            if (className == null || className.isEmpty()) {
                continue;
            }
            try {
                types.add(ClassUtils.forName(className, classLoader));
            }
            catch (ClassNotFoundException | LinkageError ignored) {
                // unreachable optional type cannot be wired at runtime either
            }
        }
    }

    private static boolean isMarkedAutowireByName(ConfigurableListableBeanFactory beanFactory, String beanName,
            RootBeanDefinition definition) {
        Method factoryMethod = definition.getResolvedFactoryMethod();
        if (factoryMethod != null && AnnotatedElementUtils.hasAnnotation(factoryMethod, AutowireByName.class)) {
            return true;
        }
        MethodMetadata factoryMethodMetadata = factoryMethodMetadataOf(beanFactory, beanName, definition);
        return factoryMethodMetadata != null && factoryMethodMetadata.isAnnotated(MARKER);
    }

    @Nullable
    private static MethodMetadata factoryMethodMetadataOf(ConfigurableListableBeanFactory beanFactory,
            String beanName, AbstractBeanDefinition definition) {
        if (definition instanceof AnnotatedBeanDefinition annotated && annotated.getFactoryMethodMetadata() != null) {
            return annotated.getFactoryMethodMetadata();
        }
        if (beanFactory.containsBeanDefinition(beanName)) {
            BeanDefinition raw = beanFactory.getBeanDefinition(beanName);
            if (raw instanceof AnnotatedBeanDefinition annotated) {
                return annotated.getFactoryMethodMetadata();
            }
        }
        return null;
    }

    private static final class AutowireByNameAotContribution implements BeanRegistrationAotContribution {

        private final Set<Class<?>> hintTypes;

        private AutowireByNameAotContribution(Set<Class<?>> hintTypes) {
            this.hintTypes = hintTypes;
        }

        @Override
        public BeanRegistrationCodeFragments customizeBeanRegistrationCodeFragments(
                GenerationContext generationContext, BeanRegistrationCodeFragments codeFragments) {
            return new AutowireByNameCodeFragments(codeFragments);
        }

        @Override
        public void applyTo(GenerationContext generationContext, BeanRegistrationCode beanRegistrationCode) {
            ReflectionHints reflection = generationContext.getRuntimeHints().reflection();
            for (Class<?> type : this.hintTypes) {
                TypeReference reference = typeReferenceOf(type);
                if (reference != null) {
                    reflection.registerType(reference, MemberCategory.INVOKE_PUBLIC_METHODS);
                }
            }
        }

        @Nullable
        private static TypeReference typeReferenceOf(Class<?> type) {
            try {
                Class<?> component = type;
                while (component.isArray()) {
                    component = component.getComponentType();
                }
                if (component.isHidden()) {
                    return null;
                }
                if (type.getCanonicalName() != null) {
                    return TypeReference.of(type);
                }
                if (type.isArray()) {
                    return null;
                }
                return TypeReference.of(type.getName());
            }
            catch (LinkageError ex) {
                return null;
            }
        }
    }

    private static final class AutowireByNameCodeFragments extends BeanRegistrationCodeFragmentsDecorator {

        private AutowireByNameCodeFragments(BeanRegistrationCodeFragments delegate) {
            super(delegate);
        }

        @Override
        public CodeBlock generateSetBeanDefinitionPropertiesCode(GenerationContext generationContext,
                BeanRegistrationCode beanRegistrationCode, RootBeanDefinition beanDefinition,
                Predicate<String> attributeFilter) {
            CodeBlock properties = super.generateSetBeanDefinitionPropertiesCode(generationContext,
                    beanRegistrationCode, beanDefinition, attributeFilter);
            return CodeBlock.builder()
                    .add(properties)
                    .addStatement("$L.setAutowireMode($L)", BEAN_DEFINITION_VARIABLE,
                            AbstractBeanDefinition.AUTOWIRE_BY_NAME)
                    .build();
        }
    }

}

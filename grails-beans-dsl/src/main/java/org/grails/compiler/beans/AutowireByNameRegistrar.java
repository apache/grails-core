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

import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.MethodMetadata;

/**
 * Autowires by name the beans whose {@code @Bean} methods carry {@link AutowireByName}.
 *
 * <p>A Grails service is wired by property name: it declares {@code def bookService} and the
 * context fills it, after construction, from the bean of that name. Spring's {@code @Bean} used to
 * say the same with {@code autowire = Autowire.BY_NAME}, which Spring Framework 7 removed. The
 * mode is still a property of the bean definition, and {@code populateBean} still honours it for a
 * bean built by a factory method, so this sets it there.</p>
 *
 * <p>It is imported through {@link Support} on the class declaring the methods, rather than
 * registered as a post-processor or added as a direct {@code @Import} on that class, so it needs
 * nothing from the application it lands in and never shadows composed {@code @Import} annotations
 * on the host class: a Grails application, a plugin's auto-configuration, a unit test's context
 * and a plain Spring Boot application all process interface {@code @Import}s. Spring calls it once
 * that class's own bean methods are registered, and it marks every marked definition registered so
 * far, which includes them; marking one twice changes nothing.</p>
 *
 * @since 9.0
 */
public class AutowireByNameRegistrar implements ImportBeanDefinitionRegistrar {

    private static final String MARKER = AutowireByName.class.getName();

    @Override
    public void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        for (String beanName : registry.getBeanDefinitionNames()) {
            BeanDefinition definition = registry.getBeanDefinition(beanName);
            if (definition instanceof AnnotatedBeanDefinition annotated &&
                    definition instanceof AbstractBeanDefinition abstractDefinition) {
                MethodMetadata factoryMethod = annotated.getFactoryMethodMetadata();
                if (factoryMethod != null && factoryMethod.isAnnotated(MARKER)) {
                    abstractDefinition.setAutowireMode(AbstractBeanDefinition.AUTOWIRE_BY_NAME);
                }
            }
        }
    }

    /**
     * Marker interface implemented by classes whose {@code beans} block uses
     * {@code .autowireByName()}, so Spring imports {@link AutowireByNameRegistrar} through its
     * interface-import lookup without adding a direct {@code @Import} on the host class that would
     * shadow composed {@code @Import} annotations using {@code @AliasFor}.
     *
     * @since 9.0
     */
    @Import(AutowireByNameRegistrar.class)
    public interface Support {
    }

}

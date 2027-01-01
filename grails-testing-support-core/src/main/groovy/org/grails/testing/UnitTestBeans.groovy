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

package org.grails.testing

import groovy.transform.CompileStatic

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.Ordered
import org.springframework.core.PriorityOrdered
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.type.AnnotationMetadata

/**
 * Which beans of a unit test's context are the test's own, and where the unit test traits register their own beans.
 *
 * <p>The bean definitions the test's configuration classes, and the classes the test imports, register while Spring
 * reads them are the test's, however they register them: a {@code @Bean} method, a component class nested in a
 * configuration class or found by its {@code @ComponentScan}, an {@code @Import} of another class, an
 * {@code ImportBeanDefinitionRegistrar} or a {@code BeanRegistrar}. {@link GrailsApplicationBuilder} marks some of them
 * {@link GrailsApplicationBuilder#DECLARED_BY_TEST}: those of a {@code @Bean} method of a configuration class, those of
 * a class the test imports, and those of the test's {@code doWithSpring} and {@code beanRegistrar()}. This marks all of
 * those the configuration classes register with an attribute of its own, which the unit test traits read beside that
 * one. What registers a bean before the configuration classes are read, as the included plugins do, or after them, as
 * the framework's auto-configurations do, is not the test's.</p>
 */
@CompileStatic
final class UnitTestBeans {

    private static final String BEFORE_TEST_CONFIGURATION = UnitTestBeans.name + '.beforeTestConfiguration'

    /** The attribute of the definition of a bean the test's configuration classes registered while Spring read them. */
    private static final String REGISTERED_BY_TEST_CONFIGURATION = UnitTestBeans.name + '.registeredByTestConfiguration'

    /** The attribute of the definition of a bean a unit test trait mocks, naming the class it mocks. */
    private static final String MOCKED = UnitTestBeans.name + '.mocked'

    private UnitTestBeans() {
    }

    /**
     * Whether a unit test trait registers its own bean under a name. It does where no bean is registered under the
     * name. A bean the test registered under it, however it did, is kept, and so is a bean of the framework or of an
     * included plugin, unless the trait replaces that bean: its definition is then removed, so that the trait's bean is
     * registered in its place rather than over it, and the context need not allow a bean definition to be overridden.
     *
     * @param beanFactory the bean factory of the test's context
     * @param name the name, or an alias, of the bean
     * @param replacing whether the trait replaces a bean of the framework or of an included plugin
     * @return whether the trait registers its bean under the name
     */
    static boolean registersOwn(ConfigurableListableBeanFactory beanFactory, String name, boolean replacing) {
        if (isTestsOwn(beanFactory, name)) {
            return false
        }
        if (!beanFactory.containsLocalBean(name)) {
            return true
        }
        if (!replacing || !(beanFactory instanceof BeanDefinitionRegistry)) {
            return false
        }
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory
        if (registry.isAlias(name)) {
            registry.removeAlias(name)
            return true
        }
        if (registry.containsBeanDefinition(name)) {
            registry.removeBeanDefinition(name)
            return true
        }
        // a singleton registered by hand, which has no definition to take the place of
        false
    }

    /**
     * Whether the bean of a name is the test's: one {@link GrailsApplicationBuilder#isDeclaredByTest} finds, or one the
     * test's configuration classes registered, however they registered it.
     */
    private static boolean isTestsOwn(ConfigurableListableBeanFactory beanFactory, String name) {
        if (GrailsApplicationBuilder.isDeclaredByTest(beanFactory, name)) {
            return true
        }
        String beanName = beanFactory instanceof SimpleAliasRegistry ? ((SimpleAliasRegistry) beanFactory).canonicalName(name) : name
        beanFactory.containsBeanDefinition(beanName) &&
                beanFactory.getBeanDefinition(beanName).getAttribute(REGISTERED_BY_TEST_CONFIGURATION) == Boolean.TRUE
    }

    /**
     * Removes whatever is registered under a name, so that a unit test trait that replaces the bean of the name, whoever
     * registered it, registers its own in its place rather than over it, and the context need not allow a bean
     * definition to be overridden: the alias of the name, or the definition under it, whose singleton is destroyed with
     * it, or a singleton registered by hand.
     *
     * @param beanFactory the bean factory of the test's context
     * @param name the name, or an alias, of the bean
     */
    static void remove(ConfigurableListableBeanFactory beanFactory, String name) {
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory
        if (registry.isAlias(name)) {
            registry.removeAlias(name)
        } else if (registry.containsBeanDefinition(name)) {
            registry.removeBeanDefinition(name)
        } else if (beanFactory.containsSingleton(name) && beanFactory instanceof DefaultSingletonBeanRegistry) {
            ((DefaultSingletonBeanRegistry) beanFactory).destroySingleton(name)
        }
    }

    /**
     * Registers the bean of a class a unit test trait mocks, which a test may mock again, as each of its features does
     * when the trait mocks the class it tests. The first time, whatever is registered under the name is removed, as
     * {@link #remove} removes it, and the trait's definition registered in its place. When the class is mocked again
     * under the name, the definition is kept and its singleton, where the bean is one, destroyed instead, so the test
     * gets a new bean, as it would from a new definition, without the context having to allow a bean definition to be
     * overridden; a prototype, such as a controller, gives a new bean for each request from the same definition.
     * Either way the singletons are then created, as {@link GrailsUnitTest#defineBeans(Closure)} creates them.
     *
     * @param test the test
     * @param name the name of the bean
     * @param type the class mocked
     * @param beans the definition of the bean, in the bean builder DSL
     */
    static void defineMock(GrailsUnitTest test, String name, Class<?> type, Closure beans) {
        ConfigurableListableBeanFactory beanFactory = test.applicationContext.beanFactory
        if (beanFactory.containsBeanDefinition(name) && beanFactory.getBeanDefinition(name).getAttribute(MOCKED) == type.name) {
            if (beanFactory.containsSingleton(name) && beanFactory instanceof DefaultSingletonBeanRegistry) {
                ((DefaultSingletonBeanRegistry) beanFactory).destroySingleton(name)
            }
            beanFactory.preInstantiateSingletons()
            return
        }
        remove(beanFactory, name)
        test.defineBeans(beans)
        beanFactory.getBeanDefinition(name).setAttribute(MOCKED, type.name)
    }

    /**
     * Registers what marks the definitions the test's configuration classes register. Called after those classes are
     * registered and before the framework's auto-configurations are, so that it is read after the test's configuration
     * classes and before the auto-configurations.
     */
    static void markTestConfiguration(AnnotationConfigRegistry context, BeanDefinitionRegistry registry) {
        RootBeanDefinition before = new RootBeanDefinition(BeforeTestConfiguration)
        before.role = BeanDefinition.ROLE_INFRASTRUCTURE
        registry.registerBeanDefinition(BEFORE_TEST_CONFIGURATION, before)
        context.register(AfterTestConfiguration)
    }

    private static Map<String, BeanDefinition> definitions(BeanDefinitionRegistry registry) {
        Map<String, BeanDefinition> definitions = [:]
        for (String name : registry.beanDefinitionNames) {
            definitions[name] = registry.getBeanDefinition(name)
        }
        definitions
    }

    /**
     * Takes note of the definitions registered before the configuration classes are read: it runs just before Spring's
     * configuration class post-processor, which has the lowest precedence of the post-processors ordered by priority,
     * and after those the included plugins register, such as the URL mappings plugin's.
     */
    static class BeforeTestConfiguration implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

        Map<String, BeanDefinition> definitions

        @Override
        void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            definitions = definitions(registry)
        }

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        }

        @Override
        int getOrder() {
            Ordered.LOWEST_PRECEDENCE - 1
        }
    }

    /** Read after the test's configuration classes, so its registrar runs once their beans are registered. */
    @Configuration(proxyBeanMethods = false)
    @Import(MarkTestBeans)
    static class AfterTestConfiguration {
    }

    /** Marks each definition registered or replaced since the configuration classes began to be read. */
    static class MarkTestBeans implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            if (!registry.containsBeanDefinition(BEFORE_TEST_CONFIGURATION) || !(registry instanceof BeanFactory)) {
                return
            }
            Map<String, BeanDefinition> before = ((BeanFactory) registry)
                    .getBean(BEFORE_TEST_CONFIGURATION, BeforeTestConfiguration).definitions
            registry.removeBeanDefinition(BEFORE_TEST_CONFIGURATION)
            definitions(registry).each { String name, BeanDefinition definition ->
                if (definition.beanClassName == AfterTestConfiguration.name) {
                    registry.removeBeanDefinition(name)
                } else if (before != null && !before[name].is(definition)) {
                    definition.setAttribute(REGISTERED_BY_TEST_CONFIGURATION, Boolean.TRUE)
                }
            }
        }
    }
}

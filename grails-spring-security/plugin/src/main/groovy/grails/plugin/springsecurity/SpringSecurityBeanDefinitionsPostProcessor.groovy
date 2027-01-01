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
package grails.plugin.springsecurity

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.beans.factory.support.ManagedList
import org.springframework.beans.factory.support.ManagedMap
import org.springframework.context.annotation.Lazy
import org.springframework.core.Ordered
import org.springframework.core.PriorityOrdered

/**
 * Registers the beans a Spring Security plugin defines, from the plugin's
 * {@link grails.plugins.Plugin#beanRegistrar() bean registrar}. The beans hold references to other beans,
 * constructor arguments, property values, factory methods and classes the application may configure in
 * place of the default ones, which the {@link BeanRegistry} API cannot express, so the plugin describes
 * them here and this post-processor registers them as bean definitions.
 *
 * <p>A bean is not registered when another definition, or an alias, already has its name: a plugin
 * {@code doWithSpring} closure runs before every bean registrar, and a plugin that defines a bean of one
 * of these plugins there means its own to stand. A definition this post-processor registered for the
 * same plugin before is replaced.</p>
 *
 * <p>The post-processors of the plugins that extend the core plugin run first, with
 * {@link #EXTENSION_ORDER}, and the one of the core plugin runs last, with {@link #CORE_ORDER}, so a
 * bean an extension plugin provides in place of a core one is the only definition of its name. Both run
 * before Spring parses the configuration classes, so the conditions of the auto-configurations see the
 * plugin beans.</p>
 *
 * @since 10.0
 */
@Slf4j
@CompileStatic
class SpringSecurityBeanDefinitionsPostProcessor implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

    /** The order of the post-processor of a plugin that extends the core plugin. */
    public static final int EXTENSION_ORDER = Ordered.HIGHEST_PRECEDENCE

    /**
     * The order of the post-processor of the core plugin: after every other priority-ordered post-processor
     * and before Spring's configuration class post-processor, which has {@link Ordered#LOWEST_PRECEDENCE}.
     */
    public static final int CORE_ORDER = Ordered.LOWEST_PRECEDENCE - 1

    /** The attribute of a registered bean definition that names the plugin that defined it. */
    public static final String DEFINED_BY_ATTRIBUTE = SpringSecurityBeanDefinitionsPostProcessor.name + '.definedBy'

    private final String pluginName
    private final int order
    private final Map<String, Bean> beans = new LinkedHashMap<>()
    private final Map<String, String> aliases = new LinkedHashMap<>()

    /**
     * @param pluginName the name of the plugin whose beans these are
     * @param order the order of the post-processor, {@link #CORE_ORDER} or {@link #EXTENSION_ORDER}
     */
    SpringSecurityBeanDefinitionsPostProcessor(String pluginName, int order) {
        this.pluginName = pluginName
        this.order = order
    }

    /**
     * A reference to another bean, as the value of a constructor argument or property.
     *
     * @param beanName the name of the bean
     * @return the reference
     */
    static RuntimeBeanReference ref(String beanName) {
        new RuntimeBeanReference(beanName)
    }

    /**
     * A bean of its own for the value of one property, which only that property refers to.
     *
     * @param type the class of the bean
     * @return the definition of the bean
     */
    static BeanDefinition innerBean(Class<?> type) {
        new Bean(type).toBeanDefinition()
    }

    /**
     * Defines a bean.
     *
     * @param name the name of the bean
     * @param type the class of the bean, or the class with the static factory method that creates it
     * @return the bean, to add its constructor arguments and properties to
     */
    Bean bean(String name, Class<?> type) {
        Bean bean = new Bean(type)
        beans.put(name, bean)
        bean
    }

    /**
     * Gives a bean another name.
     *
     * @param alias the other name
     * @param beanName the name of the bean
     */
    void alias(String alias, String beanName) {
        aliases.put(alias, beanName)
    }

    /**
     * Registers this post-processor as a bean, which Spring calls before it parses the configuration classes.
     *
     * @param registry the registry of the bean registrar
     * @param beanName the name of the post-processor bean
     */
    void registerWith(BeanRegistry registry, String beanName) {
        SpringSecurityBeanDefinitionsPostProcessor postProcessor = this
        registry.registerBean(beanName, SpringSecurityBeanDefinitionsPostProcessor) { BeanRegistry.Spec<SpringSecurityBeanDefinitionsPostProcessor> spec ->
            spec.infrastructure().supplier { BeanRegistry.SupplierContext context -> postProcessor }
        }
    }

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        beans.each { String name, Bean bean ->
            if (isDefinedElsewhere(registry, name)) {
                log.debug('Not registering the bean {} of {}: the application already has a definition of it', name, pluginName)
                return
            }
            BeanDefinition definition = bean.toBeanDefinition()
            definition.setAttribute(DEFINED_BY_ATTRIBUTE, pluginName)
            registry.registerBeanDefinition(name, definition)
        }
        aliases.each { String alias, String beanName ->
            if (!registry.containsBeanDefinition(alias) && !registry.isAlias(alias)) {
                registry.registerAlias(beanName, alias)
            }
        }
    }

    @Override
    int getOrder() {
        order
    }

    private boolean isDefinedElsewhere(BeanDefinitionRegistry registry, String name) {
        if (registry.isAlias(name)) {
            return true
        }
        registry.containsBeanDefinition(name) && registry.getBeanDefinition(name).getAttribute(DEFINED_BY_ATTRIBUTE) != pluginName
    }

    /**
     * The definition of one bean, in the form the bean builder of {@code doWithSpring} gives one: the
     * constructor arguments are generic ones, a list or a map that holds a bean reference is a managed one,
     * properties whose value is a list or a map are set after the others, the bean is lazy only when its
     * class is annotated {@link Lazy}, and its scope is singleton.
     */
    @CompileStatic
    static class Bean {

        private final Class<?> type
        private final List<Object> constructorArgs = []
        private final Map<String, Object> properties = new LinkedHashMap<>()
        private final Map<String, Object> deferredProperties = new LinkedHashMap<>()
        private String factoryMethod
        private Boolean lazyInit
        private boolean autowireCandidate = true
        private int autowireMode = AbstractBeanDefinition.AUTOWIRE_NO

        Bean(Class<?> type) {
            this.type = type
        }

        /**
         * Adds a constructor argument, after those added before.
         *
         * @param value the value, or a {@link #ref(String) reference} to another bean
         * @return this bean
         */
        Bean constructorArg(Object value) {
            constructorArgs << managed(value)
            this
        }

        /**
         * Sets a property.
         *
         * @param name the name of the property
         * @param value the value, or a {@link #ref(String) reference} to another bean
         * @return this bean
         */
        Bean property(String name, Object value) {
            Object managedValue = managed(value)
            if (value instanceof List || value instanceof Map) {
                deferredProperties.put(name, managedValue)
            }
            else {
                properties.put(name, managedValue)
            }
            this
        }

        /**
         * Creates the bean with a static method of its {@link #bean(String, Class) class}, which takes the
         * constructor arguments.
         *
         * @param methodName the name of the method
         * @return this bean
         */
        Bean factoryMethod(String methodName) {
            factoryMethod = methodName
            this
        }

        /** @return this bean, which is created when it is first needed */
        Bean lazy() {
            lazyInit = Boolean.TRUE
            this
        }

        /** @return this bean, which is only injected by its name */
        Bean notAutowireCandidate() {
            autowireCandidate = false
            this
        }

        /** @return this bean, which is given the beans whose names its properties have */
        Bean autowireByName() {
            autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
            this
        }

        GenericBeanDefinition toBeanDefinition() {
            GenericBeanDefinition definition = new GenericBeanDefinition()
            if (constructorArgs) {
                ConstructorArgumentValues values = new ConstructorArgumentValues()
                for (Object value : constructorArgs) {
                    values.addGenericArgumentValue(value)
                }
                definition.constructorArgumentValues = values
            }
            definition.lazyInit = lazyInit != null ? lazyInit : type.getAnnotation(Lazy) != null
            definition.beanClass = type
            definition.scope = BeanDefinition.SCOPE_SINGLETON
            if (factoryMethod != null) {
                definition.factoryMethodName = factoryMethod
            }
            definition.autowireCandidate = autowireCandidate
            definition.autowireMode = autowireMode
            properties.each { String name, Object value -> definition.propertyValues.addPropertyValue(name, value) }
            deferredProperties.each { String name, Object value -> definition.propertyValues.addPropertyValue(name, value) }
            definition
        }

        private static Object managed(Object value) {
            if (value instanceof GString) {
                return value.toString()
            }
            if (value instanceof List && ((List) value).any { it instanceof RuntimeBeanReference }) {
                ManagedList<Object> list = new ManagedList<>()
                list.addAll((List) value)
                return list
            }
            if (value instanceof Map && ((Map) value).values().any { it instanceof RuntimeBeanReference }) {
                ManagedMap<Object, Object> map = new ManagedMap<>()
                map.putAll((Map) value)
                return map
            }
            value
        }
    }
}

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
package grails.plugin.scaffolding

import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.EnvironmentAware
import org.springframework.core.Ordered
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.env.Environment
import org.springframework.util.ClassUtils

import grails.util.Metadata
import org.grails.plugins.web.GroovyPagesPostProcessor

/**
 * Registers the {@code jspViewResolver} bean definition as a
 * {@link ScaffoldingViewResolver} unless a definition already exists, replacing
 * the registration the plugin previously performed through the
 * {@code doWithSpring()} bean DSL. Registering a definition (with the same
 * {@code abstractViewResolver} parent the GSP plugin's default uses) rather
 * than building the resolver directly keeps the view-resolver configuration in
 * one place and preserves the established post-processor pipeline.
 *
 * <p>An existing definition of a {@link ScaffoldingViewResolver} by class, such as the one a
 * template override plugin registers in {@code doWithSpring()}, is kept, and gets
 * {@code grails.scaffolding.enableNamespaceViewDefaults} when the application sets it, unless the
 * definition sets {@code enableNamespaceViewDefaults} itself. A resolver built by a factory
 * method or an instance supplier is left as its code configures it.</p>
 */
@CompileStatic
class ScaffoldingViewResolverDefinitionPostProcessor implements BeanDefinitionRegistryPostProcessor, EnvironmentAware, Ordered {

    /**
     * Runs before the SiteMesh 2 module's {@code GrailsLayoutViewResolverPostProcessor}
     * ({@code GroovyPagesPostProcessor.ORDER - 1}), which embeds the definition
     * registered here as its inner view resolver, and before
     * {@link GroovyPagesPostProcessor} itself, which contributes the plain GSP
     * resolver only when no definition exists by then.
     */
    public static final int ORDER = GroovyPagesPostProcessor.ORDER - 2

    private static final String JSP_VIEW_RESOLVER_BEAN_NAME = 'jspViewResolver'

    private static final String NAMESPACE_VIEW_DEFAULTS = 'grails.scaffolding.enableNamespaceViewDefaults'

    private static final String NAMESPACE_VIEW_DEFAULTS_PROPERTY = 'enableNamespaceViewDefaults'

    private static final Logger LOG = LoggerFactory.getLogger(ScaffoldingViewResolverDefinitionPostProcessor)

    private Environment environment

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        if (registry.containsBeanDefinition(JSP_VIEW_RESOLVER_BEAN_NAME)) {
            // Any existing definition wins, whether the application's or another
            // plugin's. Note this is stricter than the old doWithSpring()
            // registration, which overwrote definitions from earlier-loading
            // plugins: scaffolding now stands down for those too, matching how
            // GroovyPagesPostProcessor contributes its default. A scaffolding
            // resolver registered by class, such as a template override plugin's,
            // still gets the application's setting when it sets one.
            applyNamespaceViewDefaults(registry, registry.getBeanDefinition(JSP_VIEW_RESOLVER_BEAN_NAME))
            return
        }
        GenericBeanDefinition definition = new GenericBeanDefinition()
        definition.beanClass = ScaffoldingViewResolver
        definition.parentName = 'abstractViewResolver'
        definition.lazyInit = true
        MutablePropertyValues properties = definition.propertyValues
        properties.addPropertyValue('enableReload', isReloadEnabled())
        properties.addPropertyValue(NAMESPACE_VIEW_DEFAULTS_PROPERTY, isNamespaceViewDefaultsEnabled())
        registry.registerBeanDefinition(JSP_VIEW_RESOLVER_BEAN_NAME, definition)
    }

    /**
     * Gives an existing definition of a {@link ScaffoldingViewResolver} the setting when the
     * application sets it, unless the definition, or a parent definition it inherits from, sets the
     * property itself. When the application does not set it, the resolver keeps its own value, the
     * field default or what a subclass sets. A definition of another class is left as it is, and so
     * is one built by a factory method, a factory bean or an instance supplier (such as a
     * {@code BeanRegistrar}'s), which configures the resolver it builds and whose class does not
     * say what it builds.
     */
    private void applyNamespaceViewDefaults(BeanDefinitionRegistry registry, BeanDefinition definition) {
        if (this.environment == null || !isEligibleForNamespaceViewDefaults(registry, definition)) {
            return
        }
        Boolean configured = this.environment.getProperty(NAMESPACE_VIEW_DEFAULTS, Boolean)
        if (configured == null) {
            return
        }
        if (!configured) {
            warnNamespaceViewDefaultsOff()
        }
        definition.propertyValues.addPropertyValue(NAMESPACE_VIEW_DEFAULTS_PROPERTY, configured)
    }

    /**
     * Whether an existing {@code jspViewResolver} definition is a class-based
     * {@link ScaffoldingViewResolver} (directly or via a parent definition, resolving bean aliases)
     * that is not built by code and does not set {@code enableNamespaceViewDefaults} itself or on
     * any ancestor definition.
     */
    private static boolean isEligibleForNamespaceViewDefaults(BeanDefinitionRegistry registry, BeanDefinition definition) {
        Class<?> beanClass = null
        Set<String> visited = new HashSet<>()
        visited.add(resolveCanonicalName(registry, JSP_VIEW_RESOLVER_BEAN_NAME))
        BeanDefinition current = definition
        while (current != null) {
            if (isBuiltByCode(current) || current.propertyValues.contains(NAMESPACE_VIEW_DEFAULTS_PROPERTY)) {
                return false
            }
            if (beanClass == null && current.beanClassName != null) {
                beanClass = resolveBeanClass(registry, current)
                if (beanClass == null) {
                    return false
                }
            }
            String parentName = current.parentName
            if (parentName == null) {
                current = null
            } else {
                String canonicalParentName = resolveCanonicalName(registry, parentName)
                current = visited.add(canonicalParentName) && registry.containsBeanDefinition(canonicalParentName) ?
                        registry.getBeanDefinition(canonicalParentName) : null
            }
        }
        return beanClass != null && ScaffoldingViewResolver.isAssignableFrom(beanClass)
    }

    private static String resolveCanonicalName(BeanDefinitionRegistry registry, String name) {
        if (registry instanceof SimpleAliasRegistry) {
            return ((SimpleAliasRegistry) registry).canonicalName(name)
        }
        if (registry instanceof ConfigurableApplicationContext) {
            ConfigurableListableBeanFactory beanFactory = ((ConfigurableApplicationContext) registry).beanFactory
            if (beanFactory instanceof SimpleAliasRegistry) {
                return ((SimpleAliasRegistry) beanFactory).canonicalName(name)
            }
        }
        return name
    }

    /** Whether the bean is built by code, whose properties Spring would set over what the code chose. */
    private static boolean isBuiltByCode(BeanDefinition definition) {
        definition.factoryMethodName != null || definition.factoryBeanName != null ||
                (definition instanceof AbstractBeanDefinition && ((AbstractBeanDefinition) definition).instanceSupplier != null)
    }

    private static Class<?> resolveBeanClass(BeanDefinitionRegistry registry, BeanDefinition definition) {
        if (definition instanceof AbstractBeanDefinition && ((AbstractBeanDefinition) definition).hasBeanClass()) {
            return ((AbstractBeanDefinition) definition).beanClass
        }
        ClassLoader classLoader = registry instanceof ConfigurableBeanFactory ?
                ((ConfigurableBeanFactory) registry).beanClassLoader : null
        try {
            return ClassUtils.forName(definition.beanClassName, classLoader)
        } catch (ClassNotFoundException | LinkageError ignored) {
            return null
        }
    }

    /**
     * Whether namespace view defaults are on: they are unless the application sets
     * {@code grails.scaffolding.enableNamespaceViewDefaults} to {@code false}, which keeps the
     * earlier view resolution and is warned about, since Grails 10 removes the setting.
     */
    private boolean isNamespaceViewDefaultsEnabled() {
        Boolean enabled = this.environment?.getProperty(NAMESPACE_VIEW_DEFAULTS, Boolean)
        if (enabled == Boolean.FALSE) {
            warnNamespaceViewDefaultsOff()
            return false
        }
        return true
    }

    private static void warnNamespaceViewDefaultsOff() {
        LOG.warn('{} is explicitly false. Grails 10 removes this compatibility setting; remove it and check ' +
                'the views of scaffolded controllers with a namespace before upgrading.', NAMESPACE_VIEW_DEFAULTS)
    }

    private static boolean isReloadEnabled() {
        grails.util.Environment env = grails.util.Environment.current
        env.isReloadEnabled() ||
                (Metadata.current.isDevelopmentEnvironmentAvailable() && env == grails.util.Environment.DEVELOPMENT)
    }

    @Override
    void setEnvironment(Environment environment) {
        this.environment = environment
    }

    @Override
    int getOrder() {
        ORDER
    }
}

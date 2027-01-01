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
package grails.boot.config;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.core.Ordered;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.util.ClassUtils;

import grails.core.GrailsApplication;
import grails.plugins.GrailsPluginManager;

/**
 * Runs the plugin phase of the Grails lifecycle, the one {@link GrailsEarlyPluginRegistrationPostProcessor} runs,
 * for a Grails application whose context did not run it before reading its configuration classes.
 *
 * <p>{@link GrailsPluginLifecycleInitializer} adds that phase to every context {@code SpringApplication} starts, and
 * it runs there for a Grails application: one {@code GrailsApp} launched, or one with the application class among
 * its sources. Two kinds of context are left without it: a context assembled by hand from the application class,
 * which no initializer is applied to, and a Spring Boot application whose sources are configuration classes of its
 * own that import the application class. Before this selector, their {@link GrailsApplicationPostProcessor} ran the
 * plugin lifecycle once every configuration class had been read, so no auto-configuration saw the plugins: one
 * conditional on a loaded plugin was left out, one conditional on a missing bean did not see the plugins' beans, and
 * the core plugin's beans, which need the {@link GrailsApplication}, were missing.</p>
 *
 * <p>{@link GrailsAutoConfiguration} imports this selector, so Spring finds it while it reads the application class,
 * in every context, whoever started it. Nothing can run before Spring reads the configuration classes of a context
 * nothing was applied to, so the phase runs here, at the latest point that is still before the auto-configurations:
 * the selector is deferred, as Spring Boot's auto-configuration selector is, and ordered ahead of it, so Spring calls
 * it once the configuration classes of the context have been read and before it reads any auto-configuration. The
 * conditions of the auto-configurations, and those of the {@code @Bean} methods of every configuration class, which
 * Spring evaluates as it registers their beans, after this, therefore see the plugins as they do in an application
 * {@code GrailsApp} starts. A condition that Spring evaluates as it reads a configuration class of the application
 * itself does not.</p>
 *
 * <p>In a context that has already run the phase, or where something else has built the Grails application or its
 * plugin manager, this selector does nothing, so the phase runs once per context, and an application
 * {@code GrailsApp} starts is unchanged by it. It imports nothing either way.</p>
 */
final class GrailsEarlyPluginRegistrationImportSelector implements DeferredImportSelector, Ordered {

    private static final String[] NO_IMPORTS = new String[0];

    private final ResourceLoader resourceLoader;
    private final BeanFactory beanFactory;

    /**
     * Spring gives an import selector the resource loader and the bean factory of the configuration class
     * processor, which are the application context and its bean factory.
     */
    GrailsEarlyPluginRegistrationImportSelector(ResourceLoader resourceLoader, BeanFactory beanFactory) {
        this.resourceLoader = resourceLoader;
        this.beanFactory = beanFactory;
    }

    @Override
    public String[] selectImports(AnnotationMetadata importingClassMetadata) {
        if (!(this.resourceLoader instanceof ConfigurableApplicationContext applicationContext) ||
                applicationContext.getBeanFactory() != this.beanFactory ||
                !(this.beanFactory instanceof BeanDefinitionRegistry registry) ||
                hasGrailsApplication(applicationContext.getBeanFactory())) {
            return NO_IMPORTS;
        }
        Class<?> applicationClass = ClassUtils.resolveClassName(importingClassMetadata.getClassName(),
                applicationContext.getClassLoader());
        new GrailsEarlyPluginRegistrationPostProcessor(applicationContext, applicationClass)
                .postProcessBeanDefinitionRegistry(registry);
        return NO_IMPORTS;
    }

    /**
     * Whether the phase has run in this context, or something else built the Grails application or its plugin
     * manager here, such as the context of a unit test. Only this context's own singletons count: a parent holding
     * a Grails application is for the phase to refuse, as it does wherever it runs.
     */
    private static boolean hasGrailsApplication(ConfigurableListableBeanFactory beanFactory) {
        return beanFactory.containsSingleton(GrailsEarlyPluginRegistrationPostProcessor.EARLY_REGISTRATION_COMPLETE_BEAN_NAME) ||
                beanFactory.containsSingleton(GrailsApplication.APPLICATION_ID) ||
                beanFactory.containsSingleton(GrailsPluginManager.BEAN_NAME);
    }

    /**
     * Ahead of Spring Boot's auto-configuration selector, so the phase has run before any auto-configuration is read.
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}

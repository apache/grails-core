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

import java.lang.reflect.Method
import java.lang.reflect.Modifier

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.context.ApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.MessageSource
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.util.ClassUtils

import grails.compiler.beans.GrailsBeans
import grails.config.Config
import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.spring.BeanBuilder
import grails.util.Holders
import grails.validation.DeferredBindingActions
import org.grails.core.lifecycle.ShutdownOperations

@CompileStatic
trait GrailsUnitTest {

    private static GrailsApplication _grailsApplication
    private static Object _servletContext

    boolean getLocalOverride() {
        false
    }

    /**
     * @return the servlet context
     */
    Object getOptionalServletContext() {
        _servletContext
    }

    /**
     *
     * @return grailsApplication.mainContext
     */
    ConfigurableApplicationContext getApplicationContext() {
        (ConfigurableApplicationContext) grailsApplication.mainContext
    }

    /**
     *
     * @return The GrailsApplication instance
     */
    GrailsApplication getGrailsApplication() {
        if (_grailsApplication == null) {
            def builder = new GrailsApplicationBuilder(
                    doWithSpring: doWithSpring(),
                    beanRegistrar: beanRegistrar(),
                    configurationClasses: getConfigurationClasses(),
                    doWithConfig: doWithConfig(),
                    includePlugins: getIncludePlugins(),
                    testClass: getClass(),
                    loadExternalBeans: loadExternalBeans(),
                    localOverride: localOverride
            ).build()
            _grailsApplication = builder.grailsApplication
            _servletContext = builder.servletContext
        }
        _grailsApplication
    }

    /**
     *
     * @return grailsApplication.config
     */
    Config getConfig() {
        grailsApplication.config
    }

    /**
     *
     * @return the MessageSource bean from the application context
     */
    MessageSource getMessageSource() {
        applicationContext.getBean('messageSource', MessageSource)
    }

    void defineBeans(Closure closure) {
        def binding = new Binding()
        def bb = new BeanBuilder(null, null, grailsApplication.getClassLoader())
        binding.setVariable('application', grailsApplication)
        bb.setBinding(binding)
        bb.beans(closure)
        bb.registerBeans((BeanDefinitionRegistry) applicationContext)
        applicationContext.beanFactory.preInstantiateSingletons()
    }

    /**
     * Applies a {@link BeanRegistrar} to the test application context, the same way a plugin's
     * {@code beanRegistrar()} hook is applied by the framework at boot time.
     */
    void defineBeans(BeanRegistrar registrar) {
        ConfigurableApplicationContext context = applicationContext
        new BeanRegistryAdapter((BeanDefinitionRegistry) context, context.beanFactory,
                context.environment, registrar.getClass()).register(registrar)
        context.beanFactory.preInstantiateSingletons()
    }

    /**
     * Applies a plugin's {@code doWithSpring()} and {@code beanRegistrar()} to the test application
     * context. A plugin's {@code beans} block is not among them: it compiles to an auto-configuration,
     * which is registered before the context refreshes - include the plugin through
     * {@link #getIncludePlugins()} for that.
     */
    void defineBeans(Object plugin) {
        Class clazz = plugin.getClass()
        // Mirror the boot order: the doWithSpring() DSL is applied first and the beanRegistrar()
        // second, so a plugin defining both hooks (e.g. one that is mid-migration) gets both sets
        // of beans and registrar beans win any name conflicts with the deprecated DSL
        Closure dsl = null
        try {
            dsl = (Closure) clazz.getMethod('doWithSpring').invoke(plugin)
        } catch (NoSuchMethodException ignored) {}
        if (dsl == null) {
            try {
                dsl = (Closure) clazz.getMethod('getDoWithSpring').invoke(plugin)
            } catch (NoSuchMethodException ignored) {}
        }
        if (dsl != null) {
            defineBeans(dsl)
        }

        try {
            Method beanRegistrarMethod = clazz.getMethod('beanRegistrar')
            BeanRegistrar registrar = (BeanRegistrar) beanRegistrarMethod.invoke(plugin)
            if (registrar != null) {
                defineBeans(registrar)
            }
        } catch (NoSuchMethodException ignored) {}
    }

    /**
     * Beans for the test application context in the bean builder DSL.
     *
     * @deprecated since 8.0, as {@code doWithSpring()} is on plugins and applications, in favour of a
     * {@code beans} block, {@link #beanRegistrar()} or a configuration class (see
     * {@link #getConfigurationClasses()}). The DSL keeps working but receives no fixes for new issues.
     */
    @Deprecated(since = '8.0')
    Closure doWithSpring() {
        null
    }

    /**
     * Registers beans in the test application context, the way an application's or a plugin's
     * {@code beanRegistrar()} does at boot and at the same point: after {@link #doWithSpring()}, so a
     * registrar bean wins a name conflict with the deprecated DSL.
     *
     * @return the registrar, or {@code null} (the default) to register nothing
     * @since 8.0
     */
    BeanRegistrar beanRegistrar() {
        null
    }

    /**
     * Configuration classes for the test application context. They are registered ahead of the
     * framework's auto-configurations, as an application's own configuration is, so an
     * auto-configuration's {@code @ConditionalOnMissingBean} backs off from the beans they declare.
     *
     * <p>By default, the static nested classes of the test, and of any test it extends, annotated
     * {@code @Configuration} directly or through another annotation such as {@code @AutoConfiguration}
     * - the convention Spring's own test support follows. A test's {@code beans} block compiles into
     * one of them, {@code BeansConfiguration}. Override to register other classes instead (note that
     * if the test also uses {@code @Import} and is annotated with {@code @Component} or
     * {@code @Configuration}, Spring still discovers nested configuration classes directly).</p>
     *
     * <p>The classes named by {@code @Import} on the test, on a test it extends or on a trait either
     * implements are imported by Spring following its rules for a {@code @Configuration} class,
     * whatever this returns: an override replaces the nested classes only, so importing a class adds
     * it while keeping the nested ones. As in Spring Boot, an importing test class (and any class it
     * extends or interface it implements) cannot declare {@code @Bean} methods — declare them in a
     * nested {@code @Configuration} class or the {@code beans} block instead. Ordinary imported
     * configurations are read before the classes this returns (even when a nested class is annotated
     * {@code @Order}), so a {@code @Bean} method of a nested class or the {@code beans} block wins a
     * bean name it shares with an imported configuration's {@code @Bean} method. Beans declared by
     * ordinary test imports replace harness stand-ins such as {@code messageSource} (beans
     * discovered by {@code @ComponentScan} on an imported configuration do not replace stand-ins,
     * just as scanned components on a nested configuration do not — use {@code @Bean}, {@code beans}
     * or {@link #beanRegistrar()} to replace a stand-in); a configuration
     * imported by both the test and a nested class counts as the test's import even when a condition
     * skips the test's path to it. Ordinary {@code @Configuration} classes returned by a
     * {@code DeferredImportSelector} load last, after auto-configurations, as in Spring (while an
     * {@code ImportBeanDefinitionRegistrar} or {@code BeanRegistrar} it returns is attached by Spring
     * to the importing configuration). A {@code @Configuration} class registered dynamically by an
     * imported {@code ImportBeanDefinitionRegistrar} or {@code BeanRegistrar} is discovered by Spring
     * in a subsequent configuration-processing round (after the initial round's configuration classes,
     * as in Spring): its beans do not replace harness stand-ins (use {@link #beanRegistrar()} to
     * replace a stand-in) and can be overridden with {@link #doWithSpring()} or
     * {@link #beanRegistrar()}. A {@code ROLE_APPLICATION} bean definition registered directly by an
     * imported {@code ImportBeanDefinitionRegistrar} or {@code BeanRegistrar} keeps Spring's override
     * rules over {@code @Bean} methods (whereas a {@code ROLE_SUPPORT} or {@code ROLE_INFRASTRUCTURE}
     * definition can be replaced by a {@code @Bean} method) and can be overridden with
     * {@link #doWithSpring()} or {@link #beanRegistrar()}.</p>
     *
     * <p>Because Spring parses an importing test class itself as a configuration source (as in Spring
     * Boot), three limits apply when a test carries {@code @Import}: (1) Spring processes
     * {@code @ComponentScan}, {@code @PropertySource} and {@code @ImportResource} declared on any
     * importing test class, and annotating the test with {@code @Component} or a meta-annotated
     * stereotype such as {@code @Configuration} also lets Spring discover its nested
     * {@code @Configuration} classes even when this method excludes them; (2) a directly imported
     * {@code ImportBeanDefinitionRegistrar} or {@code BeanRegistrar} runs before Grails removes the
     * temporary test-class bean definition, so an importing test class should not implement a
     * collaborator interface checked by such a registrar; and (3) the test class, its non-JDK
     * superclasses and its implemented interfaces/traits must have compiled {@code .class} resources
     * on the classpath (in-memory {@code GroovyClassLoader} specs or interfaces without
     * {@code .class} resources are refused with {@code IllegalStateException}).</p>
     *
     * @since 8.0
     */
    Set<Class<?>> getConfigurationClasses() {
        nestedConfigurationClasses(getClass())
    }

    Closure doWithConfig() {
        null
    }

    Set<String> getIncludePlugins() {
        new HashSet<String>()
    }

    boolean loadExternalBeans() {
        false
    }

    void cleanupGrailsApplication() {
        if (_grailsApplication != null) {
            if (_grailsApplication instanceof DefaultGrailsApplication) {
                ((DefaultGrailsApplication) _grailsApplication).clear()
            }

            ApplicationContext applicationContext = _grailsApplication.getParentContext()
            if (applicationContext instanceof ConfigurableApplicationContext) {
                if (((ConfigurableApplicationContext) applicationContext).isActive()) {
                    if (_grailsApplication.mainContext instanceof Closeable) {
                        ((Closeable) _grailsApplication.mainContext).close()
                    }
                    if (applicationContext instanceof Closeable) {
                        ((Closeable) applicationContext).close()
                    }
                }
            }

            ShutdownOperations.runOperations()
            DeferredBindingActions.clear()

            this._grailsApplication = null
            this._servletContext = null

            cleanupPromiseFactory()
            Holders.clear()
        }
    }

    /**
     * Outermost test class first, so a nested class in a subclass is registered later and wins a
     * bean name the two share. Within one class the one its {@code beans} block compiles to comes
     * last, so the block wins a name it shares with a hand-written nested class; the order of the
     * hand-written ones is {@code getDeclaredClasses()}'s, which Java does not specify.
     */
    private Set<Class<?>> nestedConfigurationClasses(Class<?> testClass) {
        List<Class<?>> hierarchy = []
        for (Class<?> type = testClass; type != null && type != Object; type = type.superclass) {
            hierarchy.add(0, type)
        }
        Set<Class<?>> found = new LinkedHashSet<>()
        for (Class<?> type : hierarchy) {
            List<Class<?>> declared = type.declaredClasses.findAll { Class<?> nested ->
                int modifiers = nested.modifiers
                Modifier.isStatic(modifiers) && !Modifier.isPrivate(modifiers) && !Modifier.isFinal(modifiers) &&
                        AnnotatedElementUtils.hasAnnotation(nested, Configuration)
            }
            // stable, so only the generated class moves
            found.addAll(declared.sort(false) { Class<?> nested ->
                nested.simpleName == GrailsBeans.UNIT_TEST_CONFIGURATION_NAME ? 1 : 0
            })
        }
        found
    }

    @CompileDynamic
    private void cleanupPromiseFactory() {
        ClassLoader classLoader = getClass().classLoader
        if (ClassUtils.isPresent('grails.async.Promises', classLoader)) {
            getClass().classLoader.loadClass('grails.async.Promises')['promiseFactory'] = null
        }
    }
}

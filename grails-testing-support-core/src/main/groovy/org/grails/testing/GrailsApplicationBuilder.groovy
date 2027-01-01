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

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.servlet.ServletContext

import org.springframework.aop.scope.ScopedProxyFactoryBean
import org.springframework.aop.scope.ScopedProxyUtils
import org.springframework.asm.AnnotationVisitor
import org.springframework.asm.ClassReader
import org.springframework.asm.ClassVisitor
import org.springframework.asm.SpringAsmInfo
import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanReference
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanNameGenerator
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.AnnotationBeanNameGenerator
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationBeanNameGenerator
import org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.annotation.ScannedGenericBeanDefinition
import org.springframework.context.support.ConversionServiceFactoryBean
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.Ordered
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.annotation.MergedAnnotations
import org.springframework.core.annotation.Order
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.ResourceLoader
import org.springframework.core.type.AnnotationMetadata
import org.springframework.core.type.MethodMetadata
import org.springframework.util.ClassUtils
import org.springframework.util.ReflectionUtils
import org.springframework.web.context.ConfigurableWebApplicationContext

import grails.boot.config.GrailsApplicationPostProcessor
import grails.config.Settings
import grails.core.GrailsApplication
import grails.core.GrailsApplicationLifeCycle
import grails.core.support.proxy.DefaultProxyHandler
import grails.plugins.GrailsPluginManager
import grails.spring.BeanBuilder
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.plugins.PluginInfo
import org.apache.grails.core.plugins.filters.IncludingPluginFilter
import org.grails.core.support.GrailsApplicationDiscoveryStrategy
import org.grails.spring.DefaultRuntimeSpringConfiguration
import org.grails.spring.context.support.GrailsPlaceholderConfigurer
import org.grails.spring.context.support.MapBasedSmartPropertyOverrideConfigurer
import org.grails.transaction.TransactionManagerPostProcessor

/**
 * Created by jameskleeh on 5/31/17.
 */
@CompileStatic
class GrailsApplicationBuilder {

    public static final boolean isServletApiPresent = ClassUtils.isPresent(
            'jakarta.servlet.ServletContext',
            GrailsApplicationBuilder.classLoader
    )

    static final Set DEFAULT_INCLUDED_PLUGINS = ['core', 'eventBus'] as Set

    static final String POST_PROCESSOR_BEAN_NAME = 'grailsApplicationPostProcessor'
    /** The property source {@link #publishToEnvironment} adds. */
    static final String DO_WITH_CONFIG_PROPERTY_SOURCE = 'doWithConfig'
    static final String GRAILS_PLUGIN_SUFFIX = 'GrailsPlugin'
    static final String AUTO_CONFIGURATION_SUFFIX = 'AutoConfiguration'

    /**
     * The attribute of the definition of a bean the test declares itself, in its {@code doWithSpring}, its
     * {@code beanRegistrar()}, one of its configuration classes or a class it imports, rather than a plugin or the
     * framework. The web test traits keep such a bean where they otherwise define one of their own.
     */
    static final String DECLARED_BY_TEST = GrailsApplicationBuilder.name + '.declaredByTest'

    private static final String GRAILS_BEANS_DESCRIPTOR = 'Lgrails/compiler/beans/GrailsBeans;'
    private static final String AUTO_CONFIGURATION_NAME_ATTRIBUTE = 'autoConfigurationName'
    private static final String TEST_IMPORTS_BEAN_NAME = TestImports.name
    private static final String TEST_CLASS_NAME_ATTRIBUTE = GrailsApplicationBuilder.name + '.testClassName'
    private static final String BEFORE_TEST_BEANS_ATTRIBUTE = GrailsApplicationBuilder.name + '.beforeTestBeans'
    private static final String TEMPORARY_TEST_BEAN_NAME_PREFIX = GrailsApplicationBuilder.name + '.temporaryTestClass.'

    Closure doWithSpring
    BeanRegistrar beanRegistrar
    Set<Class<?>> configurationClasses
    Closure doWithConfig
    Set<String> includePlugins
    Class<?> testClass
    boolean loadExternalBeans
    boolean localOverride = false

    GrailsApplication grailsApplication
    Object servletContext

    /** What the included plugins registered, which the harness's own defaults give way to. */
    private Map<String, BeanDefinition> pluginBeanDefinitions = [:]

    GrailsApplicationBuilder build() {

        servletContext = createServletContext()
        def mainContext = createMainContext(servletContext)

        if (isServletApiPresent) {
            // NOTE: The following dynamic class loading hack is temporary so the
            // compile time dependency on the servlet api can be removed from this
            // sub project.  This whole GrailsApplicationTestPlugin class will soon
            // be removed so rather than implement a real solution, this hack will
            // do for now to keep the build healthy.
            try {
                def appDiscoveryStrategyClass = Class.forName(
                        'org.grails.web.context.ServletEnvironmentGrailsApplicationDiscoveryStrategy'
                )
                def appDiscoveryStrategy = appDiscoveryStrategyClass
                        .getDeclaredConstructor(ServletContext)
                        .newInstance(servletContext)
                Holders.addApplicationDiscoveryStrategy(
                        (GrailsApplicationDiscoveryStrategy) appDiscoveryStrategy
                )
            }
            catch (Throwable ignored) {}

            try {
                def gcu = Class.forName('org.grails.web.servlet.context.GrailsConfigUtils')
                def method = gcu.methods.find { it.name == 'configureServletContextAttributes' }
                method?.invoke(
                        null,
                        servletContext,
                        grailsApplication,
                        mainContext.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager),
                        mainContext
                )
            }
            catch (Throwable ignored) {}
        }

        grailsApplication = mainContext.getBean('grailsApplication') as GrailsApplication

        if (!grailsApplication.initialised) {
            grailsApplication.initialise()
        }

        return this
    }

    protected Object createServletContext() {

        def context = null

        if (isServletApiPresent) {
            context = ClassUtils.forName('org.springframework.mock.web.MockServletContext').getDeclaredConstructor().newInstance()
            Holders.servletContext = context
        }

        return context
    }

    protected ConfigurableApplicationContext createMainContext(Object servletContext) {
        ConfigurableApplicationContext context
        if (isServletApiPresent && servletContext != null) {
            // Spring Boot 4.0: AnnotationConfigServletWebApplicationContext relocated from
            // org.springframework.boot.web.servlet.context to org.springframework.boot.web.context.servlet
            context = (ConfigurableApplicationContext) ClassUtils
                    .forName('org.springframework.boot.web.context.servlet.AnnotationConfigServletWebApplicationContext')
                    .getDeclaredConstructor()
                    .newInstance()
            ((ConfigurableWebApplicationContext) context).setServletContext((ServletContext) servletContext)
        } else {
            context = (ConfigurableApplicationContext) ClassUtils
                    .forName('org.springframework.context.annotation.AnnotationConfigApplicationContext')
                    .getDeclaredConstructor()
                    .newInstance()
        }

        def beanFactory = context.beanFactory as DefaultListableBeanFactory
        // Initialize the environment before any bean definitions are registered so that the spring.main.*
        // bean definition overriding and circular reference settings govern the whole context lifecycle
        // rather than being applied after beans have already been defined. Both default to true (the
        // historical Grails behavior) and can be turned off via the standard spring.main.* properties.
        new ConfigDataApplicationContextInitializer().initialize(context)
        def environment = context.environment
        beanFactory.allowBeanDefinitionOverriding = environment.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, Boolean, Boolean.TRUE)
        beanFactory.allowCircularReferences = environment.getProperty(Settings.SPRING_MAIN_ALLOW_CIRCULAR_REFERENCES, Boolean, Boolean.TRUE)

        def classLoader = this.class.classLoader
        if (hasImports(testClass)) {
            assertImportableTestClass(testClass, context)
            // Read ahead of the test's own configuration classes so a nested @Configuration or beans
            // block wins a bean name it shares with an imported configuration, even when annotated @Order.
            registerTestImports(beanFactory, environment, testClass.name)
        }
        // The test's own configuration first, as an application's comes before auto-configuration:
        // parsed ahead of them, its beans are what an auto-configuration's @ConditionalOnMissingBean sees.
        configurationClasses?.each { Class<?> configurationClass ->
            ((AnnotationConfigRegistry) context).register(configurationClass)
        }

        Set<String> includedPluginAutoConfigurations = generatedAutoConfigurationNames(
                registerPluginDiscoveryBean(context, beanFactory))
        ImportCandidates.load(AutoConfiguration, classLoader).asList().findAll {
            (it.startsWith('org.grails')
                    && !it.contains('UrlMappingsAutoConfiguration')) // this currently is causing an issue with tests
            || includedPluginAutoConfigurations.contains(it)
        }.each {
            ((AnnotationConfigRegistry) context).register(ClassUtils.forName(it, classLoader))
        }

        if (isWebTest()) {
            // Boot's mapper, and the message converter customizers the web test traits apply as Spring MVC does
            [
                    'org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration',
                    'org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration'
            ].each { String autoConfiguration ->
                if (ClassUtils.isPresent(autoConfiguration, classLoader)) {
                    ((AnnotationConfigRegistry) context).register(ClassUtils.forName(autoConfiguration, classLoader))
                }
            }
        }
        prepareContext(context, beanFactory)
        if (hasImports(testClass)) {
            installTemporaryBeanNameGenerator(beanFactory, testClass.name)
        }
        // Added by hand, so it runs before the configuration classes are read, as an application's
        // early phase does
        context.addBeanFactoryPostProcessor(new IncludedPluginBeansPostProcessor(this, context))
        context.refresh()
        context.registerShutdownHook()
        return context
    }

    private static boolean hasImports(Class<?> testClass) {
        testClass != null && MergedAnnotations.from(testClass, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY).isPresent(Import)
    }

    private static void assertImportableTestClass(Class<?> testClass, ResourceLoader resourceLoader) {
        Set<Class<?>> visited = new HashSet<>()
        assertClassResourcesPresent(testClass, resourceLoader, visited)
        assertHasNoBeanMethods(testClass)
    }

    private static void assertClassResourcesPresent(Class<?> type, ResourceLoader resourceLoader, Set<Class<?>> visited) {
        if (type == null || type.name.startsWith('java.') || !visited.add(type)) {
            return
        }
        String resourcePath = ClassUtils.convertClassNameToResourcePath(type.name) + ClassUtils.CLASS_FILE_SUFFIX
        if (!resourceLoader.getResource(ResourceLoader.CLASSPATH_URL_PREFIX + resourcePath).exists()) {
            throw new IllegalStateException(
                    'A test that has @Import must have compiled .class resources on the classpath, ' +
                            "but ${resourcePath} was not found for ${type.name}"
            )
        }
        for (Class<?> iface : type.interfaces) {
            assertClassResourcesPresent(iface, resourceLoader, visited)
        }
        assertClassResourcesPresent(type.superclass, resourceLoader, visited)
    }

    private static void assertHasNoBeanMethods(Class<?> testClass) {
        ReflectionUtils.doWithMethods(testClass, { Method method ->
            if (MergedAnnotations.from(method, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY).isPresent(Bean)) {
                throw new IllegalStateException(
                        "A test that has @Import cannot declare @Bean methods, but ${method} is one: " +
                                'declare it in a nested configuration class or the beans block'
                )
            }
        } as ReflectionUtils.MethodCallback)
    }

    private static void registerTestImports(
            BeanDefinitionRegistry registry, ConfigurableEnvironment environment, String testClassName) {
        new AnnotatedBeanDefinitionReader(registry, environment).registerBean(TestImports, TEST_IMPORTS_BEAN_NAME)
        BeanDefinition definition = registry.getBeanDefinition(TEST_IMPORTS_BEAN_NAME)
        definition.role = BeanDefinition.ROLE_INFRASTRUCTURE
        definition.autowireCandidate = false
        if (definition instanceof AbstractBeanDefinition) {
            ((AbstractBeanDefinition) definition).defaultCandidate = false
        }
        definition.setAttribute(TEST_CLASS_NAME_ATTRIBUTE, testClassName)
    }

    private static void installTemporaryBeanNameGenerator(BeanDefinitionRegistry registry, String testClassName) {
        BeanNameGenerator singletonGenerator = null
        if (registry instanceof DefaultSingletonBeanRegistry &&
                ((DefaultSingletonBeanRegistry) registry)
                        .containsSingleton(AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR)) {
            Object existing = ((DefaultSingletonBeanRegistry) registry)
                    .getSingleton(AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR)
            if (existing instanceof TemporaryTestImportBeanNameGenerator) {
                return
            }
            if (existing instanceof ConfigurationBeanNameGenerator) {
                // ConfigurationClassPostProcessor refuses a separate local BeanNameGenerator when a
                // ConfigurationBeanNameGenerator singleton is present, so wrap the singleton itself.
                ((DefaultSingletonBeanRegistry) registry)
                        .destroySingleton(AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR)
                ((DefaultSingletonBeanRegistry) registry).registerSingleton(
                        AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR,
                        new TemporaryTestImportConfigurationBeanNameGenerator(
                                testClassName, (ConfigurationBeanNameGenerator) existing
                        )
                )
                return
            }
            if (existing instanceof BeanNameGenerator) {
                singletonGenerator = (BeanNameGenerator) existing
            }
        }
        if (registry.containsBeanDefinition(AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME)) {
            BeanDefinition processorDefinition = registry
                    .getBeanDefinition(AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME)
            Object existing = processorDefinition.propertyValues.get('beanNameGenerator')
            if (existing instanceof TemporaryTestImportBeanNameGenerator) {
                return
            }
            BeanNameGenerator delegate = existing instanceof BeanNameGenerator
                    ? (BeanNameGenerator) existing
                    : singletonGenerator
            String delegateBeanName = existing instanceof BeanReference ? ((BeanReference) existing).beanName : null
            BeanFactory beanFactory = registry instanceof BeanFactory ? (BeanFactory) registry : null
            processorDefinition.propertyValues.add(
                    'beanNameGenerator',
                    new TemporaryTestImportBeanNameGenerator(testClassName, delegate, beanFactory, delegateBeanName)
            )
        }
    }

    private static void restoreTemporaryBeanNameGeneratorIfPresent(BeanDefinitionRegistry registry) {
        if (registry instanceof DefaultSingletonBeanRegistry) {
            Object current = ((DefaultSingletonBeanRegistry) registry)
                    .getSingleton(AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR)
            if (current instanceof TemporaryTestImportBeanNameGenerator) {
                BeanNameGenerator delegate = ((TemporaryTestImportBeanNameGenerator) current).delegate
                ((DefaultSingletonBeanRegistry) registry)
                        .destroySingleton(AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR)
                if (delegate != null) {
                    ((DefaultSingletonBeanRegistry) registry).registerSingleton(
                            AnnotationConfigUtils.CONFIGURATION_BEAN_NAME_GENERATOR, delegate
                    )
                }
            }
        }
    }

    private static void removeBeanDefinitionIfPresent(BeanDefinitionRegistry registry, String beanName) {
        if (beanName && registry.containsBeanDefinition(beanName)) {
            registry.removeBeanDefinition(beanName)
        }
    }

    private static boolean isTemporaryTestClassDefinition(BeanDefinition definition, String testClassName) {
        testClassName != null && definition != null &&
                definition.factoryMethodName == null &&
                definition.beanClassName == testClassName
    }

    private static boolean isTemporaryTestBeanDefinition(BeanDefinition definition, String testClassName) {
        if (isTemporaryTestClassDefinition(definition, testClassName)) {
            return true
        }
        if (definition != null &&
                definition.factoryMethodName == null &&
                definition.beanClassName == ScopedProxyFactoryBean.name) {
            BeanDefinition decorated = definition instanceof RootBeanDefinition
                    ? ((RootBeanDefinition) definition).decoratedDefinition?.beanDefinition
                    : null
            return isTemporaryTestClassDefinition(decorated, testClassName) ||
                    isTemporaryTestClassDefinition(definition.originatingBeanDefinition, testClassName)
        }
        false
    }

    private static void removeTemporaryTestBeanDefinitions(BeanDefinitionRegistry registry, String testClassName) {
        if (!testClassName) {
            return
        }
        for (String name : registry.beanDefinitionNames) {
            if (isTemporaryTestBeanDefinition(registry.getBeanDefinition(name), testClassName)) {
                registry.removeBeanDefinition(name)
            }
        }
    }

    /**
     * A web test gets the beans of the converters and XML plugins without including the plugins,
     * whose controllers and urlMappings dependencies would be discovered too: Jackson and data
     * binding read them during the refresh. They are registered after the test's post-processor has
     * registered the plugin beans: creating the default one applies the test's {@code doWithConfig}
     * to the environment, which their registrars read.
     */
    protected void registerWebPluginBeans(ConfigurableApplicationContext context, BeanDefinitionRegistry registry) {
        if (!isWebTest()) {
            return
        }
        ClassLoader classLoader = this.class.classLoader
        PluginDiscovery discovery = context.beanFactory.getBean(PluginDiscovery.BEAN_NAME, PluginDiscovery)
        String convertersPlugin = 'org.grails.plugins.converters.ConvertersGrailsPlugin'
        if (discovery.findPlugin('converters') == null && ClassUtils.isPresent(convertersPlugin, classLoader)) {
            registerPluginBeans(context, registry, convertersPlugin)
        }
        String xmlPlugin = 'org.grails.plugins.xml.XmlGrailsPlugin'
        if (discovery.findPlugin('xml') == null && ClassUtils.isPresent(xmlPlugin, classLoader)) {
            registerPluginBeans(context, registry, xmlPlugin)
        }
    }

    private static void registerPluginBeans(ConfigurableApplicationContext context,
            BeanDefinitionRegistry registry, String className) {
        Class<?> pluginClass = ClassUtils.forName(className, GrailsApplicationBuilder.classLoader)
        Object plugin = pluginClass.getDeclaredConstructor().newInstance()
        BeanRegistrar registrar = (BeanRegistrar) pluginClass.getMethod('beanRegistrar').invoke(plugin)
        new BeanRegistryAdapter(registry, context.beanFactory, context.environment, registrar.getClass()).register(registrar)
    }

    protected void prepareContext(ConfigurableApplicationContext applicationContext, ConfigurableBeanFactory beanFactory) {
        def discovery = registerPluginDiscoveryBean(applicationContext, beanFactory)
        registerGrailsAppPostProcessorBean(beanFactory, discovery)
        AnnotationConfigUtils.registerAnnotationConfigProcessors((BeanDefinitionRegistry) beanFactory)
    }

    private boolean isWebTest() {
        // Resolve the optional web trait without making core testing support depend on it.
        // Inspect the test type so trait ordering with DataTest cannot discard web setup.
        String webTrait = 'grails.testing.web.GrailsWebUnitTest'
        return testClass != null && ClassUtils.isPresent(webTrait, testClass.classLoader) &&
                ClassUtils.forName(webTrait, testClass.classLoader).isAssignableFrom(testClass)
    }

    protected PluginDiscovery registerPluginDiscoveryBean(ConfigurableApplicationContext applicationContext, ConfigurableBeanFactory beanFactory) {
        // Registered while the auto-configurations are chosen, which is before prepareContext asks
        if (beanFactory.containsSingleton(PluginDiscovery.BEAN_NAME)) {
            return (PluginDiscovery) beanFactory.getSingleton(PluginDiscovery.BEAN_NAME)
        }
        def discovery = new DefaultPluginDiscovery()
        // we must load the classpath since the plugin manager needs to find the default plugins
        Set<String> plugins = new HashSet<String>(includePlugins ?: DEFAULT_INCLUDED_PLUGINS)
        if (isWebTest()) {
            plugins.add('restResponder')
        }
        discovery.pluginFilter = new IncludingPluginFilter(plugins)
        discovery.init(applicationContext.getEnvironment())
        beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        discovery
    }

    /**
     * The class each included plugin's {@code beans} block compiles to. Only classes the build listed
     * as auto-configurations are registered, so a name that merely matches is never picked up. The
     * framework's own are registered regardless, with every {@code org.grails} auto-configuration.
     */
    protected static Set<String> generatedAutoConfigurationNames(PluginDiscovery discovery) {
        Set<String> names = new LinkedHashSet<>()
        for (PluginInfo plugin : discovery.pluginsInLoadOrder) {
            if (plugin.pluginClass != null) {
                names << generatedAutoConfigurationName(plugin.pluginClass)
            }
        }
        names
    }

    /**
     * The class a plugin's {@code beans} block compiles to, named as {@code @GrailsBeans} names it:
     * the plugin's {@code autoConfigurationName}, in the plugin's package unless it names one; else
     * {@code FooGrailsPlugin} gives {@code FooAutoConfiguration}, and any other name has
     * {@code AutoConfiguration} appended, in the plugin's package.
     */
    protected static String generatedAutoConfigurationName(Class<?> pluginClass) {
        String packageName = pluginClass.packageName
        String simpleName = pluginClass.simpleName
        String name = declaredAutoConfigurationName(pluginClass)
        if (name == null) {
            String base = simpleName.endsWith(GRAILS_PLUGIN_SUFFIX) && simpleName.length() > GRAILS_PLUGIN_SUFFIX.length()
                    ? simpleName.substring(0, simpleName.length() - GRAILS_PLUGIN_SUFFIX.length())
                    : simpleName
            name = base + AUTO_CONFIGURATION_SUFFIX
        }
        name.contains('.') || !packageName ? name : packageName + '.' + name
    }

    /**
     * {@code @GrailsBeans(autoConfigurationName = ...)} as the plugin wrote it, or {@code null}. The
     * annotation has CLASS retention, so it is read off the plugin's class file rather than through
     * reflection; a plugin can only rename the class by writing it out, so one without it uses the
     * default name.
     */
    private static String declaredAutoConfigurationName(Class<?> pluginClass) {
        InputStream input = pluginClass.classLoader?.getResourceAsStream(pluginClass.name.replace('.', '/') + '.class')
        if (input == null) {
            return null
        }
        String[] declared = new String[1]
        try {
            new ClassReader(input).accept(new ClassVisitor(SpringAsmInfo.ASM_VERSION) {
                @Override
                AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                    if (descriptor != GRAILS_BEANS_DESCRIPTOR) {
                        return null
                    }
                    new AnnotationVisitor(SpringAsmInfo.ASM_VERSION) {
                        @Override
                        void visit(String attribute, Object value) {
                            if (attribute == AUTO_CONFIGURATION_NAME_ATTRIBUTE && value instanceof String) {
                                declared[0] = (String) value
                            }
                        }
                    }
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        }
        catch (IOException ignored) {
            // unreadable here: the default name still finds a plugin that did not rename the class
        }
        finally {
            input.close()
        }
        declared[0]
    }

    void executeDoWithSpringCallback(GrailsApplication grailsApplication) {
        if (!doWithSpring) return
        declareByTest((BeanDefinitionRegistry) grailsApplication.mainContext) { defineBeans(grailsApplication, doWithSpring) }
    }

    /**
     * @param beanFactory the bean factory of a test's application context
     * @param name the name of a bean, or an alias of it
     * @return whether the test declares the bean of the name itself
     */
    static boolean isDeclaredByTest(ConfigurableListableBeanFactory beanFactory, String name) {
        String beanName = beanFactory instanceof SimpleAliasRegistry ? ((SimpleAliasRegistry) beanFactory).canonicalName(name) : name
        beanFactory.containsBeanDefinition(beanName) &&
                beanFactory.getBeanDefinition(beanName).getAttribute(DECLARED_BY_TEST) == Boolean.TRUE
    }

    /** Runs a registration of the test's own beans, marking each definition it adds or replaces. */
    static void declareByTest(BeanDefinitionRegistry registry, Closure<?> registration) {
        Map<String, BeanDefinition> before = [:]
        for (String name : registry.beanDefinitionNames) {
            before[name] = registry.getBeanDefinition(name)
        }
        registration.call()
        for (String name : registry.beanDefinitionNames) {
            BeanDefinition definition = registry.getBeanDefinition(name)
            if (!before[name].is(definition)) {
                definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE)
            }
        }
    }

    void defineBeans(Closure callable) {
        defineBeans(grailsApplication, callable)
    }

    void defineBeans(GrailsApplication grailsApplication, Closure callable) {
        def binding = new Binding()
        def bb = new BeanBuilder(null, null, grailsApplication.classLoader)
        binding.setVariable('application', grailsApplication)
        bb.binding = binding
        bb.beans(callable)
        bb.registerBeans((BeanDefinitionRegistry) grailsApplication.mainContext)
    }

    @CompileDynamic
    void registerBeans(GrailsApplication grailsApplication) {
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) grailsApplication.mainContext
        removeBeanDefinitionIfPresent(registry, TEST_IMPORTS_BEAN_NAME)
        restoreTemporaryBeanNameGeneratorIfPresent(registry)
        // These stand in for framework beans that give way to an application's own configuration (an
        // auto-configuration's @ConditionalOnMissingBean backs off from it) and to a plugin's beans,
        // so what the test's configuration and the included plugins registered under one of their
        // names is kept.
        Map<String, BeanDefinition> keep = [:]
        pluginBeanDefinitions.each { String name, BeanDefinition definition ->
            if (registry.containsBeanDefinition(name) && registry.getBeanDefinition(name).is(definition)) {
                keep[name] = definition
            }
        }
        for (String name : registry.beanDefinitionNames) {
            BeanDefinition definition = registry.getBeanDefinition(name)
            if (definition.getAttribute(DECLARED_BY_TEST) == Boolean.TRUE) {
                keep[name] = definition
            }
        }
        Map<String, BeanDefinition> declared = beanDefinitionsDeclaredBy(configurationClasses, registry)
        declared.values().each { BeanDefinition definition -> definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE) }
        keep.putAll(declared)

        defineBeans(grailsApplication) { ->

            conversionService(ConversionServiceFactoryBean)

            xmlns(context: 'http://www.springframework.org/schema/context')
            // adds AutowiredAnnotationBeanPostProcessor, CommonAnnotationBeanPostProcessor and others
            // see org.springframework.context.annotation.AnnotationConfigUtils.registerAnnotationConfigProcessors method
            context.'annotation-config'()

            proxyHandler(DefaultProxyHandler)
            messageSource(StaticMessageSource)
            transactionManagerAwarePostProcessor(TransactionManagerPostProcessor)
            grailsPlaceholderConfigurer(GrailsPlaceholderConfigurer, '${', grailsApplication.config.toProperties())
            mapBasedSmartPropertyOverrideConfigurer(MapBasedSmartPropertyOverrideConfigurer) {
                setGrailsApplication(grailsApplication)
            }
        }

        keep.each { String name, BeanDefinition definition ->
            if (!registry.getBeanDefinition(name).is(definition)) {
                registry.registerBeanDefinition(name, definition)
            }
        }
    }

    /**
     * The bean definitions the test's configuration classes declared, a {@code group(...)} nested in
     * one included, read off the {@code @Bean} method each came from, which the class may inherit.
     */
    protected static Map<String, BeanDefinition> beanDefinitionsDeclaredBy(Collection<Class<?>> configurationClasses,
                                                                         BeanDefinitionRegistry registry) {
        Map<String, BeanDefinition> declared = [:]
        if (!configurationClasses) {
            return declared
        }
        Set<String> owners = configurationClasses*.name as Set<String>
        for (String name : registry.beanDefinitionNames) {
            BeanDefinition definition = registry.getBeanDefinition(name)
            // the bean of a @Bean method, not a class such as a @Component nested in a configuration class
            if (!(definition instanceof AnnotatedBeanDefinition) || ((AnnotatedBeanDefinition) definition).factoryMethodMetadata == null) {
                continue
            }
            String declaringClass = ((AnnotatedBeanDefinition) definition).factoryMethodMetadata.declaringClassName
            // the class of the configuration bean whose method creates it, which declares the method or inherits it, or,
            // for a static method, the configuration class itself
            String factoryName = definition.factoryBeanName
            String factoryClass = factoryName ? (registry.containsBeanDefinition(factoryName) ?
                    registry.getBeanDefinition(factoryName).beanClassName : null) : definition.beanClassName
            if ([declaringClass, factoryClass].any { String type ->
                type && owners.any { String owner -> type == owner || type.startsWith(owner + '$') }
            }) {
                declared[name] = definition
            }
        }
        declared
    }

    /**
     * Puts what the test's {@code doWithConfig} changed into the Spring {@code Environment} too, ahead
     * of every other property source. {@code grailsApplication.config} alone reaches placeholders but
     * not conditions: {@code @ConditionalOnProperty} and a {@code beans} block's
     * {@code .conditionalOnProperty(...)} read the environment. This runs before the configuration
     * classes are read, so their conditions see it.
     */
    protected static void publishToEnvironment(Properties before, GrailsApplication grailsApplication) {
        def environment = grailsApplication.mainContext?.environment
        if (!(environment instanceof ConfigurableEnvironment)) {
            return
        }
        Map<String, Object> changed = [:]
        grailsApplication.config.toProperties().each { Object key, Object value ->
            if (before.get(key) != value) {
                changed[key as String] = value
            }
        }
        if (changed) {
            ((ConfigurableEnvironment) environment).propertySources
                    .addFirst(new MapPropertySource(DO_WITH_CONFIG_PROPERTY_SOURCE, changed))
        }
    }

    protected void registerGrailsAppPostProcessorBean(ConfigurableBeanFactory beanFactory, PluginDiscovery pluginDiscovery) {

        GrailsApplication grailsApp

        Closure doWithSpringClosure = {
            registerBeans(grailsApp)
            executeDoWithSpringCallback(grailsApp)
        }

        Closure customizeGrailsApplicationClosure = { GrailsApplication grailsApplication ->
            grailsApp = grailsApplication
            if (doWithConfig) {
                Properties before = grailsApplication.config.toProperties()
                doWithConfig.call(grailsApplication.config)
                // reset flatConfig
                grailsApplication.configChanged()
                publishToEnvironment(before, grailsApplication)
            }
            Holders.config = grailsApplication.config
        }

        def constructorArgumentValues = new ConstructorArgumentValues()
        constructorArgumentValues.addIndexedArgumentValue(0, doWithSpringClosure)
        constructorArgumentValues.addIndexedArgumentValue(1, pluginDiscovery)

        def values = new MutablePropertyValues()
        values.add('localOverride', localOverride)
        values.add('beanRegistrar', beanRegistrar)
        values.add('loadExternalBeans', loadExternalBeans)
        values.add('customizeGrailsApplicationClosure', customizeGrailsApplicationClosure)

        def beanDef = new RootBeanDefinition(TestRuntimeGrailsApplicationPostProcessor, constructorArgumentValues, values)
        beanDef.role = BeanDefinition.ROLE_INFRASTRUCTURE
        (beanFactory as BeanDefinitionRegistry).registerBeanDefinition(POST_PROCESSOR_BEAN_NAME, beanDef)
    }

    /**
     * Configuration class registered ahead of the test's own configuration classes so Spring reads
     * {@code @Import} annotations on the test class, its superclasses and its traits using Spring's
     * own configuration-class rules.
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @Configuration(proxyBeanMethods = false)
    @Import([TestImportsSelector, TestImportsRegistrar])
    static class TestImports {
    }

    static class TestImportsSelector implements ImportSelector {

        private final ConfigurableListableBeanFactory beanFactory

        TestImportsSelector(BeanFactory beanFactory) {
            this.beanFactory = (ConfigurableListableBeanFactory) beanFactory
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            BeanDefinition definition = beanFactory.getBeanDefinition(TEST_IMPORTS_BEAN_NAME)
            String testClassName = (String) definition.getAttribute(TEST_CLASS_NAME_ATTRIBUTE)
            testClassName ? [BeforeTestImports.name, testClassName] as String[] : new String[0]
        }
    }

    /**
     * Imported ahead of the test class so the pre-import bean snapshot is captured at definition-loading
     * time, after configuration-parsing {@code @ComponentScan} passes have completed across all
     * configurations, and before the test's imported configurations and registrars load their beans.
     */
    @Configuration(proxyBeanMethods = false)
    @Import(BeforeTestImportsRegistrar)
    static class BeforeTestImports {
    }

    static class BeforeTestImportsRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            removeBeanDefinitionIfPresent(registry, BeforeTestImports.name)
            if (!registry.containsBeanDefinition(TEST_IMPORTS_BEAN_NAME)) {
                return
            }
            Map<String, BeanDefinition> before = [:]
            for (String name : registry.beanDefinitionNames) {
                before[name] = registry.getBeanDefinition(name)
            }
            registry.getBeanDefinition(TEST_IMPORTS_BEAN_NAME).setAttribute(BEFORE_TEST_BEANS_ATTRIBUTE, before)
        }
    }

    static class TestImportsRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            if (!registry.containsBeanDefinition(TEST_IMPORTS_BEAN_NAME)) {
                return
            }
            BeanDefinition importsDefinition = registry.getBeanDefinition(TEST_IMPORTS_BEAN_NAME)
            String testClassName = (String) importsDefinition.getAttribute(TEST_CLASS_NAME_ATTRIBUTE)
            Map<String, BeanDefinition> before =
                    (Map<String, BeanDefinition>) importsDefinition.getAttribute(BEFORE_TEST_BEANS_ATTRIBUTE)
            importsDefinition.removeAttribute(BEFORE_TEST_BEANS_ATTRIBUTE)
            if (before == null) {
                removeTemporaryTestBeanDefinitions(registry, testClassName)
                restoreTemporaryBeanNameGeneratorIfPresent(registry)
                return
            }
            for (String name : registry.beanDefinitionNames) {
                BeanDefinition definition = registry.getBeanDefinition(name)
                if (!before[name].is(definition)) {
                    if (isTemporaryTestBeanDefinition(definition, testClassName)) {
                        registry.removeBeanDefinition(name)
                    } else {
                        definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE)
                    }
                }
            }
            restoreTemporaryBeanNameGeneratorIfPresent(registry)
        }
    }

    /**
     * Gives the temporary importing test class a unique synthetic bean name when Spring registers
     * it as an imported configuration class, so an explicit stereotype name on the test (such as
     * {@code @Component("greeting")}) cannot displace an imported bean or scoped target of the same
     * name before {@link TestImportsRegistrar} removes the temporary test definition.
     */
    @CompileStatic
    static class TemporaryTestImportBeanNameGenerator implements BeanNameGenerator {

        private final String testClassName
        private final String temporaryBeanName
        final BeanNameGenerator delegate
        private final BeanFactory beanFactory
        private final String delegateBeanName

        TemporaryTestImportBeanNameGenerator(String testClassName, BeanNameGenerator delegate = null,
                BeanFactory beanFactory = null, String delegateBeanName = null) {
            this.testClassName = testClassName
            this.temporaryBeanName = TEMPORARY_TEST_BEAN_NAME_PREFIX + testClassName
            this.delegate = delegate
            this.beanFactory = beanFactory
            this.delegateBeanName = delegateBeanName
        }

        @Override
        String generateBeanName(BeanDefinition definition, BeanDefinitionRegistry registry) {
            BeanNameGenerator resolvedDelegate = resolveDelegate()
            if (definition instanceof ScannedGenericBeanDefinition) {
                return (resolvedDelegate ?: AnnotationBeanNameGenerator.INSTANCE).generateBeanName(definition, registry)
            }
            if (isTemporaryTestClassDefinition(definition, testClassName)) {
                return uniqueTemporaryBeanName(registry)
            }
            (resolvedDelegate ?: FullyQualifiedAnnotationBeanNameGenerator.INSTANCE).generateBeanName(definition, registry)
        }

        private BeanNameGenerator resolveDelegate() {
            if (delegate != null) {
                return delegate
            }
            if (beanFactory != null && delegateBeanName) {
                return beanFactory.getBean(delegateBeanName, BeanNameGenerator)
            }
            null
        }

        private String uniqueTemporaryBeanName(BeanDefinitionRegistry registry) {
            String candidate = temporaryBeanName
            int suffix = 0
            while (registry.isBeanNameInUse(candidate) ||
                    registry.isBeanNameInUse(ScopedProxyUtils.getTargetBeanName(candidate))) {
                candidate = "${temporaryBeanName}#${++suffix}"
            }
            candidate
        }
    }

    @CompileStatic
    static class TemporaryTestImportConfigurationBeanNameGenerator extends TemporaryTestImportBeanNameGenerator
            implements ConfigurationBeanNameGenerator {

        private final ConfigurationBeanNameGenerator configurationDelegate

        TemporaryTestImportConfigurationBeanNameGenerator(String testClassName,
                ConfigurationBeanNameGenerator delegate) {
            super(testClassName, delegate)
            this.configurationDelegate = delegate
        }

        @Override
        String deriveBeanName(MethodMetadata beanMethod, String beanName) {
            configurationDelegate.deriveBeanName(beanMethod, beanName)
        }
    }

    /**
     * Registers the included plugins' {@code doWithSpring} and {@code beanRegistrar} beans before the
     * configuration classes are read, where an application's early phase registers them, so a
     * {@code @ConditionalOnMissingBean} bean - the framework's, a plugin's own or the test's - backs
     * off from them. The plugins are those the test's {@link TestRuntimeGrailsApplicationPostProcessor}
     * loads, with the test's {@code doWithConfig} already applied.
     */
    @CompileStatic
    static class IncludedPluginBeansPostProcessor implements BeanDefinitionRegistryPostProcessor {

        private final GrailsApplicationBuilder builder
        private final ConfigurableApplicationContext context

        IncludedPluginBeansPostProcessor(GrailsApplicationBuilder builder, ConfigurableApplicationContext context) {
            this.builder = builder
            this.context = context
        }

        @Override
        void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            // A subclass whose registerGrailsAppPostProcessorBean registers another post-processor, or
            // none, is left to register plugin beans the way that post-processor does
            ConfigurableListableBeanFactory beanFactory = context.beanFactory
            if (beanFactory.containsBean(POST_PROCESSOR_BEAN_NAME) &&
                    beanFactory.isTypeMatch(POST_PROCESSOR_BEAN_NAME, TestRuntimeGrailsApplicationPostProcessor)) {
                // Creating the processor applies the test's doWithConfig
                def processor = beanFactory.getBean(POST_PROCESSOR_BEAN_NAME, TestRuntimeGrailsApplicationPostProcessor)
                Map<String, BeanDefinition> before = [:]
                for (String name : registry.beanDefinitionNames) {
                    before[name] = registry.getBeanDefinition(name)
                }
                processor.registerPluginBeans(registry)
                for (String name : registry.beanDefinitionNames) {
                    BeanDefinition definition = registry.getBeanDefinition(name)
                    if (!before[name].is(definition)) {
                        builder.pluginBeanDefinitions[name] = definition
                    }
                }
            }
            builder.registerWebPluginBeans(context, registry)
        }

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        }
    }

    static class TestRuntimeGrailsApplicationPostProcessor extends GrailsApplicationPostProcessor {

        Closure customizeGrailsApplicationClosure
        boolean localOverride = false
        BeanRegistrar beanRegistrar
        private boolean pluginBeansRegistered

        TestRuntimeGrailsApplicationPostProcessor(Closure doWithSpringClosure, PluginDiscovery pluginDiscovery) {
            super([doWithSpring: { -> doWithSpringClosure }] as GrailsApplicationLifeCycle, null, pluginDiscovery)
            loadExternalBeans = false
            reloadingEnabled = false
        }

        /**
         * The plugins' {@code doWithSpring} and {@code beanRegistrar} beans, as
         * {@link #postProcessBeanDefinitionRegistry} would have registered them after the
         * configuration classes; see {@link IncludedPluginBeansPostProcessor}.
         */
        void registerPluginBeans(BeanDefinitionRegistry registry) {
            Holders.setGrailsApplication(grailsApplication)
            def springConfig = new DefaultRuntimeSpringConfiguration()
            pluginManager.doRuntimeConfiguration(springConfig)
            springConfig.registerBeansWithRegistry(registry)
            applyPluginBeanRegistrars(registry)
            pluginBeansRegistered = true
        }

        @Override
        protected boolean isPluginBeanRegistrationDone() {
            pluginBeansRegistered || super.isPluginBeanRegistrationDone()
        }

        @Override
        protected void customizeGrailsApplication(GrailsApplication grailsApplication) {
            customizeGrailsApplicationClosure?.call(grailsApplication)
        }

        @Override
        void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            super.postProcessBeanDefinitionRegistry(registry)
            // Where an application's registrar drains: after the DSL, so it wins a name conflict with doWithSpring
            if (beanRegistrar != null) {
                declareByTest(registry) {
                    new BeanRegistryAdapter(registry, applicationContext, applicationContext.environment, beanRegistrar.getClass())
                            .register(beanRegistrar)
                }
            }
            PropertySourcesPlaceholderConfigurer propertySourcePlaceholderConfigurer  = (PropertySourcesPlaceholderConfigurer) grailsApplication.mainContext.getBean('grailsPlaceholderConfigurer')
            propertySourcePlaceholderConfigurer.order = Ordered.HIGHEST_PRECEDENCE
            propertySourcePlaceholderConfigurer.localOverride = localOverride
        }
    }
}

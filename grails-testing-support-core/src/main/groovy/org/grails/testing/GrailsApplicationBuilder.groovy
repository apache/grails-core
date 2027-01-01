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
import org.springframework.asm.AnnotationVisitor
import org.springframework.asm.ClassReader
import org.springframework.asm.ClassVisitor
import org.springframework.asm.SpringAsmInfo
import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.BeanDefinitionStoreException
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.annotation.Configurations
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportSelector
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
import org.springframework.util.ClassUtils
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
        DefaultListableBeanFactory customBeanFactory = hasImports(testClass)
                ? new TemporaryTestImportFilteringBeanFactory(testClass.name)
                : null
        ConfigurableApplicationContext context
        if (isServletApiPresent && servletContext != null) {
            // Spring Boot 4.0: AnnotationConfigServletWebApplicationContext relocated from
            // org.springframework.boot.web.servlet.context to org.springframework.boot.web.context.servlet
            Class<?> webContextClass = ClassUtils.forName(
                    'org.springframework.boot.web.context.servlet.AnnotationConfigServletWebApplicationContext',
                    GrailsApplicationBuilder.classLoader
            )
            context = (ConfigurableApplicationContext) (customBeanFactory != null
                    ? webContextClass.getDeclaredConstructor(DefaultListableBeanFactory).newInstance(customBeanFactory)
                    : webContextClass.getDeclaredConstructor().newInstance())
            ((ConfigurableWebApplicationContext) context).setServletContext((ServletContext) servletContext)
        } else {
            Class<?> appContextClass = ClassUtils.forName(
                    'org.springframework.context.annotation.AnnotationConfigApplicationContext',
                    GrailsApplicationBuilder.classLoader
            )
            context = (ConfigurableApplicationContext) (customBeanFactory != null
                    ? appContextClass.getDeclaredConstructor(DefaultListableBeanFactory).newInstance(customBeanFactory)
                    : appContextClass.getDeclaredConstructor().newInstance())
        }

        def beanFactory = context.beanFactory as DefaultListableBeanFactory
        // Initialize the environment before any bean definitions are registered so that the spring.main.*
        // bean definition overriding and circular reference settings govern the whole context lifecycle
        // rather than being applied after beans have already been defined. They default as in a Grails
        // application: bean definition overriding allowed, circular references disallowed.
        new ConfigDataApplicationContextInitializer().initialize(context)
        def environment = context.environment
        beanFactory.allowBeanDefinitionOverriding = environment.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, Boolean, Boolean.TRUE)
        beanFactory.allowCircularReferences = environment.getProperty(Settings.SPRING_MAIN_ALLOW_CIRCULAR_REFERENCES, Boolean, Boolean.FALSE)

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
        // Read after them and before the auto-configurations, to mark whatever they register as the test's; see UnitTestBeans
        UnitTestBeans.markTestConfiguration((AnnotationConfigRegistry) context, beanFactory)

        Set<String> includedPluginAutoConfigurations = generatedAutoConfigurationNames(
                registerPluginDiscoveryBean(context, beanFactory))
        List<Class<?>> autoConfigurations = []
        ImportCandidates.load(AutoConfiguration, classLoader).asList().findAll {
            (it.startsWith('org.grails')
                    && !it.contains('UrlMappingsAutoConfiguration')) // this currently is causing an issue with tests
            || includedPluginAutoConfigurations.contains(it)
        }.each {
            autoConfigurations << ClassUtils.forName(it, classLoader)
        }

        if (isWebTest()) {
            // Boot's mapper, and the message converter customizers the web test traits apply as Spring MVC does
            [
                    'org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration',
                    'org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration'
            ].each { String autoConfiguration ->
                if (ClassUtils.isPresent(autoConfiguration, classLoader)) {
                    autoConfigurations << ClassUtils.forName(autoConfiguration, classLoader)
                }
            }
        }
        prepareContext(context, beanFactory)
        // Added by hand, so it runs before the configuration classes are read, as an application's
        // early phase does. It registers the auto-configurations once the plugin manager exists.
        context.addBeanFactoryPostProcessor(new IncludedPluginBeansPostProcessor(this, context, autoConfigurations))
        try {
            context.refresh()
        } finally {
            if (beanFactory instanceof TemporaryTestImportFilteringBeanFactory) {
                ((TemporaryTestImportFilteringBeanFactory) beanFactory).filtering = false
            }
        }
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
        assertHasNoBeanMethods(testClass, new HashSet<Class<?>>())
    }

    private static void assertHasNoBeanMethods(Class<?> type, Set<Class<?>> visited) {
        if (type == null || type.name.startsWith('java.') || !visited.add(type)) {
            return
        }
        for (Method method : type.declaredMethods) {
            if (MergedAnnotations.from(method, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY).isPresent(Bean)) {
                throw new IllegalStateException(
                        "A test that has @Import cannot declare @Bean methods, but ${method} is one: " +
                                'declare it in a nested configuration class or the beans block'
                )
            }
        }
        for (Class<?> iface : type.interfaces) {
            assertHasNoBeanMethods(iface, visited)
        }
        assertHasNoBeanMethods(type.superclass, visited)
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

    private static boolean isTemporaryImportedTestClassDefinition(BeanDefinition definition, String testClassName) {
        definition instanceof AnnotatedGenericBeanDefinition &&
                isTemporaryTestClassDefinition(definition, testClassName)
    }

    private static boolean isTemporaryImportedTestBeanDefinition(BeanDefinition definition, String testClassName) {
        if (isTemporaryImportedTestClassDefinition(definition, testClassName)) {
            return true
        }
        if (definition != null &&
                definition.factoryMethodName == null &&
                definition.beanClassName == ScopedProxyFactoryBean.name) {
            BeanDefinition decorated = definition instanceof RootBeanDefinition
                    ? ((RootBeanDefinition) definition).decoratedDefinition?.beanDefinition
                    : null
            return isTemporaryImportedTestClassDefinition(decorated, testClassName) ||
                    isTemporaryImportedTestClassDefinition(definition.originatingBeanDefinition, testClassName)
        }
        false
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
        Map<String, BeanDefinition> declared = beanDefinitionsDeclaredBy(configurationClasses, registry)
        declared.values().each { BeanDefinition definition -> definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE) }

        // Adds AutowiredAnnotationBeanPostProcessor, CommonAnnotationBeanPostProcessor and others
        // only when absent, so a context can start with bean definition overriding disabled.
        AnnotationConfigUtils.registerAnnotationConfigProcessors(registry)

        // Stand in for framework beans only when the bean name is not already occupied in the local
        // application context (by an existing bean definition, alias, or singleton), avoiding
        // overwrites regardless of how the test, an @Import, an included plugin, or an
        // auto-configuration registered it.
        defineBeans(grailsApplication) { ->
            if (!isBeanNameInUse(registry, 'conversionService')) {
                conversionService(ConversionServiceFactoryBean)
            }
            if (!isBeanNameInUse(registry, 'proxyHandler')) {
                proxyHandler(DefaultProxyHandler)
            }
            if (!isBeanNameInUse(registry, 'messageSource')) {
                messageSource(StaticMessageSource)
            }
            if (!isBeanNameInUse(registry, 'transactionManagerAwarePostProcessor')) {
                transactionManagerAwarePostProcessor(TransactionManagerPostProcessor)
            }
            if (!isBeanNameInUse(registry, 'grailsPlaceholderConfigurer')) {
                grailsPlaceholderConfigurer(GrailsPlaceholderConfigurer, '${', grailsApplication.config.toProperties())
            }
            if (!isBeanNameInUse(registry, 'mapBasedSmartPropertyOverrideConfigurer')) {
                mapBasedSmartPropertyOverrideConfigurer(MapBasedSmartPropertyOverrideConfigurer) {
                    setGrailsApplication(grailsApplication)
                }
            }
        }
    }

    // Intentionally checks definitions, aliases, and local singletons rather than delegating to
    // BeanDefinitionRegistry.isBeanNameInUse, which also checks registered dependent-bean
    // relationships (hasDependentBean) that do not establish that a bean of that name exists.
    private static boolean isBeanNameInUse(BeanDefinitionRegistry registry, String name) {
        if (registry.containsBeanDefinition(name) || registry.isAlias(name)) {
            return true
        }
        if (registry instanceof ConfigurableApplicationContext) {
            return ((ConfigurableApplicationContext) registry).beanFactory.containsLocalBean(name)
        }
        registry instanceof ConfigurableBeanFactory && ((ConfigurableBeanFactory) registry).containsLocalBean(name)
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
     * Explicitly registered ahead of the test's own configuration classes so Spring reads
     * {@code @Import} annotations on the test class, its superclasses and its traits using Spring's
     * own configuration-class rules. Intentionally carries {@code @Import} without
     * {@code @Configuration} so component scanning {@code org.grails.testing} never discovers it
     * outside the test harness.
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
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
            if (!beanFactory.containsBeanDefinition(TEST_IMPORTS_BEAN_NAME)) {
                return new String[0]
            }
            BeanDefinition definition = beanFactory.getBeanDefinition(TEST_IMPORTS_BEAN_NAME)
            String testClassName = (String) definition.getAttribute(TEST_CLASS_NAME_ATTRIBUTE)
            testClassName ? [BeforeTestImports.name, testClassName] as String[] : new String[0]
        }
    }

    /**
     * Imported ahead of the test class so the pre-import bean snapshot is captured at definition-loading
     * time, after configuration-parsing {@code @ComponentScan} passes have completed across all
     * configurations, and before the test's imported configurations and registrars load their beans.
     * Intentionally carries {@code @Import} without {@code @Configuration} so component scanning
     * {@code org.grails.testing} never discovers it outside the test harness.
     */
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
            if (registry instanceof TemporaryTestImportFilteringBeanFactory) {
                ((TemporaryTestImportFilteringBeanFactory) registry).filtering = true
            }
        }
    }

    static class TestImportsRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            if (registry instanceof TemporaryTestImportFilteringBeanFactory) {
                ((TemporaryTestImportFilteringBeanFactory) registry).filtering = false
            }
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
        }
    }

    /**
     * Suppresses Spring's temporary registration of the importing test class (and any scoped proxy
     * created for it) while {@link TestImports} is loading definitions, so an explicit stereotype
     * name or scoped proxy on the test class never displaces an imported bean of the same name and
     * pre-existing {@code BeanNameGenerator} or {@code ConfigurationBeanNameGenerator} registrations
     * remain untouched.
     */
    @CompileStatic
    static class TemporaryTestImportFilteringBeanFactory extends DefaultListableBeanFactory {

        private final String testClassName
        boolean filtering

        TemporaryTestImportFilteringBeanFactory(String testClassName) {
            this.testClassName = testClassName
        }

        @Override
        void registerBeanDefinition(String beanName, BeanDefinition beanDefinition) throws BeanDefinitionStoreException {
            if (filtering && isTemporaryImportedTestBeanDefinition(beanDefinition, testClassName)) {
                return
            }
            super.registerBeanDefinition(beanName, beanDefinition)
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
        private final List<Class<?>> autoConfigurations

        IncludedPluginBeansPostProcessor(GrailsApplicationBuilder builder, ConfigurableApplicationContext context) {
            this(builder, context, [])
        }

        /**
         * @param autoConfigurations the auto-configurations the test reads, which are registered once the plugin
         * manager is, in the order Spring Boot reads them in
         */
        IncludedPluginBeansPostProcessor(GrailsApplicationBuilder builder, ConfigurableApplicationContext context,
                                         List<Class<?>> autoConfigurations) {
            this.builder = builder
            this.context = context
            this.autoConfigurations = autoConfigurations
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
                processor.registerPluginBeans(registry)
            }
            builder.registerWebPluginBeans(context, registry)
            registerAutoConfigurations(registry)
        }

        /**
         * Registers the auto-configurations after the test's own configuration classes, as an application reads them
         * after its own, and once the plugin manager is registered, so that one conditional on a loaded plugin with
         * {@code @ConditionalOnGrailsPlugin} on its class finds it. They are registered in the order Spring Boot reads
         * them in, by their {@code @AutoConfigureOrder}, {@code @AutoConfigureBefore} and {@code @AutoConfigureAfter},
         * so that one that declares it is read before or after another is, as in an application.
         */
        private void registerAutoConfigurations(BeanDefinitionRegistry registry) {
            if (!autoConfigurations) {
                return
            }
            AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, context.environment)
            for (Class<?> autoConfiguration : Configurations.getClasses(AutoConfigurations.of(autoConfigurations as Class<?>[]))) {
                reader.registerBean(autoConfiguration)
            }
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
         * configuration classes; see {@link IncludedPluginBeansPostProcessor}. The plugin manager is
         * registered with them, as an application's early phase registers it, so a configuration
         * class conditional on a loaded plugin, such as the {@code beans} block of an included plugin
         * that carries {@code @ConditionalOnGrailsPlugin}, finds it.
         */
        void registerPluginBeans(BeanDefinitionRegistry registry) {
            Holders.setGrailsApplication(grailsApplication)
            def springConfig = new DefaultRuntimeSpringConfiguration()
            pluginManager.doRuntimeConfiguration(springConfig)
            springConfig.registerBeansWithRegistry(registry)
            applyPluginBeanRegistrars(registry)
            ConfigurableListableBeanFactory beanFactory = ((ConfigurableApplicationContext) applicationContext).beanFactory
            if (!beanFactory.containsSingleton(GrailsPluginManager.BEAN_NAME)) {
                beanFactory.registerSingleton(GrailsPluginManager.BEAN_NAME, pluginManager)
            }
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

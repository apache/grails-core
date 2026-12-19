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

import java.lang.annotation.Annotation
import java.lang.annotation.Repeatable
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.function.Function
import java.util.stream.Stream

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.servlet.ServletContext

import org.springframework.aop.framework.AopInfrastructureBean
import org.springframework.asm.AnnotationVisitor
import org.springframework.asm.ClassReader
import org.springframework.asm.ClassVisitor
import org.springframework.asm.SpringAsmInfo
import org.springframework.beans.BeanUtils
import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.parsing.ProblemReporter
import org.springframework.beans.factory.parsing.SourceExtractor
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanNameGenerator
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.context.annotation.ConfigurationCondition
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportResource
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.event.EventListenerFactory
import org.springframework.context.support.ConversionServiceFactoryBean
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.Conventions
import org.springframework.core.Ordered
import org.springframework.core.ResolvableType
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.AnnotationAwareOrderComparator
import org.springframework.core.annotation.MergedAnnotation
import org.springframework.core.annotation.MergedAnnotations
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy
import org.springframework.core.annotation.Order
import org.springframework.core.annotation.OrderUtils
import org.springframework.core.env.CompositePropertySource
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.Resource
import org.springframework.core.io.ResourceLoader
import org.springframework.core.io.support.ResourcePropertySource
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.core.type.AnnotatedTypeMetadata
import org.springframework.core.type.AnnotationMetadata
import org.springframework.core.type.ClassMetadata
import org.springframework.core.type.MethodMetadata
import org.springframework.core.type.StandardAnnotationMetadata
import org.springframework.core.type.classreading.CachingMetadataReaderFactory
import org.springframework.core.type.classreading.MetadataReader
import org.springframework.core.type.classreading.MetadataReaderFactory
import org.springframework.stereotype.Component
import org.springframework.util.ClassUtils
import org.springframework.util.LinkedMultiValueMap
import org.springframework.util.MultiValueMap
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
import org.grails.core.support.GrailsApplicationDiscoveryStrategy
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginInfo
import org.apache.grails.core.plugins.filters.IncludingPluginFilter
import org.apache.grails.core.plugins.PluginDiscovery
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
     * {@code beanRegistrar()} or one of its configuration classes, rather than a plugin or the framework. The web test
     * traits keep such a bean where they otherwise define one of their own.
     */
    static final String DECLARED_BY_TEST = GrailsApplicationBuilder.name + '.declaredByTest'
    private static final String GRAILS_BEANS_DESCRIPTOR = 'Lgrails/compiler/beans/GrailsBeans;'
    private static final String AUTO_CONFIGURATION_NAME_ATTRIBUTE = 'autoConfigurationName'
    /** The bean-name prefix of the synthetic holders that import what the test's {@code @Import} annotations name. */
    static final String TEST_IMPORTS_BEAN_NAME = GrailsApplicationBuilder.name + '.testImports'
    private static final String IMPORT_REGISTRY_BEAN_NAME = ConfigurationClassPostProcessor.name + '.importRegistry'
    private static final String CONFIGURATION_CLASS_ATTRIBUTE =
            Conventions.getQualifiedAttributeName(ConfigurationClassPostProcessor, 'configurationClass')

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

    /** Bean definitions present before the test's imports and configuration classes are processed. */
    private Map<String, BeanDefinition> preTestConfigurationDefinitions = [:]

    /** Bean definitions contributed by the test's {@code @Import}s and configuration classes. */
    private Map<String, BeanDefinition> testDeclaredBeanDefinitions = [:]

    /** Originating import sources collected from the test class hierarchy. */
    private List<ImportSource> importSources = []

    /** Import sources active during the current Phase 1 batch. */
    private List<ImportSource> activeImportSources = []

    /** Callback classes (ImportSelector, ImportBeanDefinitionRegistrar, BeanRegistrar) already applied. */
    private Set<Class<?>> appliedCallbacks = new LinkedHashSet<>()

    /** Distinct non-empty composed metadata chains already applied per callback class. */
    private Map<Class<?>, Set<List<Annotation>>> appliedCallbackMetadata = [:]

    /** Test configuration classes deferred until Phase 2 (after Phase 1 test imports finish). */
    private List<Class<?>> deferredConfigurationClasses = []

    /** Non-callback test configuration class names stubbed during Phase 1 so their bodies run once in Phase 2. */
    private Set<String> deferredStubClassNames = new LinkedHashSet<>()

    /** Framework and included-plugin auto-configurations deferred until Phase 3 (after test configuration). */
    private List<Class<?>> deferredAutoConfigurations = []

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
        ConfigurationParsingBeanFactory customBeanFactory = new ConfigurationParsingBeanFactory()
        ConfigurableApplicationContext context
        if (isServletApiPresent && servletContext != null) {
            // Spring Boot 4.0: AnnotationConfigServletWebApplicationContext relocated from
            // org.springframework.boot.web.servlet.context to org.springframework.boot.web.context.servlet
            context = (ConfigurableApplicationContext) ClassUtils
                    .forName('org.springframework.boot.web.context.servlet.AnnotationConfigServletWebApplicationContext')
                    .getDeclaredConstructor(DefaultListableBeanFactory)
                    .newInstance(customBeanFactory)
            ((ConfigurableWebApplicationContext) context).setServletContext((ServletContext) servletContext)
        } else {
            context = (ConfigurableApplicationContext) ClassUtils
                    .forName('org.springframework.context.annotation.AnnotationConfigApplicationContext')
                    .getDeclaredConstructor(DefaultListableBeanFactory)
                    .newInstance(customBeanFactory)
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
        // The test's own configuration first, as an application's comes before auto-configuration:
        // parsed ahead of them, its beans are what an auto-configuration's @ConditionalOnMissingBean sees.
        // What it imports comes first of all, in its own pass ahead of the test's nested configuration
        // classes (including @Order-annotated ones and any DeferredImportSelectors), through Spring's
        // import handling with each declaring type's real AnnotationMetadata.
        importSources = importSourcesOf(testClass, this)
        activeImportSources = []
        appliedCallbacks.clear()
        appliedCallbackMetadata.clear()
        deferredConfigurationClasses = configurationClasses ? new ArrayList<>(configurationClasses) : []
        deferredStubClassNames.clear()
        for (Class<?> configurationClass : deferredConfigurationClasses) {
            if (!isImportCallbackClass(configurationClass)) {
                deferredStubClassNames.add(configurationClass.name)
            }
        }

        Set<String> includedPluginAutoConfigurations = generatedAutoConfigurationNames(
                registerPluginDiscoveryBean(context, beanFactory))
        List<Class<?>> autoConfigurations = []
        ImportCandidates.load(AutoConfiguration, classLoader).asList().findAll {
            (it.startsWith('org.grails')
                    && !it.contains('UrlMappingsAutoConfiguration')) // this currently is causing an issue with tests
            || includedPluginAutoConfigurations.contains(it)
        }.each {
            autoConfigurations.add(ClassUtils.forName(it, classLoader))
        }

        if (isWebTest()) {
            // Boot's mapper, and the message converter customizers the web test traits apply as Spring MVC does
            [
                    'org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration',
                    'org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration'
            ].each { String autoConfiguration ->
                if (ClassUtils.isPresent(autoConfiguration, classLoader)) {
                    autoConfigurations.add(ClassUtils.forName(autoConfiguration, classLoader))
                }
            }
        }
        if (hasTestConfigurations()) {
            deferredAutoConfigurations = autoConfigurations
        } else {
            deferredAutoConfigurations = []
            autoConfigurations.each { Class<?> autoConfiguration ->
                ((AnnotationConfigRegistry) context).register(autoConfiguration)
            }
        }
        prepareContext(context, beanFactory)
        // Added by hand, so it runs before the configuration classes are read, as an application's
        // early phase does
        context.addBeanFactoryPostProcessor(new IncludedPluginBeansPostProcessor(this, context))
        context.refresh()
        context.registerShutdownHook()
        return context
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
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory
        AnnotationConfigUtils.registerAnnotationConfigProcessors(registry)
        if (hasTestConfigurations()) {
            Map<String, ImportSource> sourcesByName = new LinkedHashMap<>()
            for (ImportSource source : importSources) {
                sourcesByName[source.declaringType.name] = source
            }
            ImportSourceMetadataReaderFactory testMetadataReaderFactory = new ImportSourceMetadataReaderFactory(
                    new CachingMetadataReaderFactory(applicationContext),
                    sourcesByName,
                    deferredStubClassNames,
                    testClass?.classLoader ?: this.class.classLoader
            )
            String processorName = AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME
            if (registry.containsBeanDefinition(processorName)) {
                registry.removeBeanDefinition(processorName)
            }
            RootBeanDefinition processorDef = new RootBeanDefinition(TestConfigurationClassPostProcessor)
            processorDef.role = BeanDefinition.ROLE_INFRASTRUCTURE
            processorDef.propertyValues.add('builder', this)
            processorDef.propertyValues.add('metadataReaderFactory', testMetadataReaderFactory)
            processorDef.propertyValues.add('testMetadataReaderFactory', testMetadataReaderFactory)
            registry.registerBeanDefinition(processorName, processorDef)
        }
    }

    private boolean hasTestConfigurations() {
        !importSources.isEmpty() || (configurationClasses != null && !configurationClasses.isEmpty())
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
        testDeclaredBeanDefinitions.each { String name, BeanDefinition definition ->
            if (registry.containsBeanDefinition(name) && registry.getBeanDefinition(name).is(definition)) {
                keep[name] = definition
            }
        }
        Set<Class<?>> testConfigClasses = new LinkedHashSet<>(configurationClasses ?: Collections.<Class<?>>emptySet())
        testDeclaredBeanDefinitions.values().each { BeanDefinition definition ->
            String className = definition.beanClassName
            if (className && ClassUtils.isPresent(className, grailsApplication.classLoader)) {
                testConfigClasses.add(ClassUtils.forName(className, grailsApplication.classLoader))
            }
        }
        Map<String, BeanDefinition> declared = beanDefinitionsDeclaredBy(testConfigClasses, registry)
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
     * The classes named by the {@code @Import} annotations, directly present or meta-present, of the test
     * class, the classes it extends and the interfaces, traits among them, that any of those implement.
     * A base class's come first, and within one class those of its interfaces, each after the ones it
     * extends, before its own, so a class's own import is read later and wins a bean name it shares with
     * an inherited one. A class imported more than once keeps its first place.
     */
    static Set<Class<?>> importsOf(Class<?> testClass) {
        Set<Class<?>> imported = new LinkedHashSet<>()
        for (Class<?> type : importDeclaringTypesOf(testClass)) {
            for (MergedAnnotation<Import> annotation : orderedImportAnnotationsOf(type)) {
                imported.addAll(annotation.getClassArray(MergedAnnotation.VALUE))
            }
        }
        imported
    }

    /**
     * Collects {@code @Import} annotations on {@code declaringType} in Spring's recursive
     * {@code collectImports} post-order: each annotation's meta-annotations in declaration order
     * before its own direct {@code @Import}, while retaining {@code MergedAnnotations} attribute
     * resolution.
     */
    private static List<MergedAnnotation<Import>> orderedImportAnnotationsOf(Class<?> declaringType) {
        List<MergedAnnotation<Import>> allImports = MergedAnnotations.from(declaringType, SearchStrategy.DIRECT)
                .stream(Import)
                .toList()
        if (allImports.size() <= 1) {
            return allImports
        }
        Map<List<Class<? extends Annotation>>, List<MergedAnnotation<Import>>> byPath = new LinkedHashMap<>()
        for (MergedAnnotation<Import> annotation : allImports) {
            byPath.computeIfAbsent(metaAnnotationPathOf(annotation)) { [] }.add(annotation)
        }
        List<MergedAnnotation<Import>> directOnRoot = byPath.remove(Collections.<Class<? extends Annotation>>emptyList())
        List<MergedAnnotation<Import>> ordered = []
        collectOrderedImports(declaringType, [], new LinkedHashSet<>(), byPath, ordered)
        for (List<MergedAnnotation<Import>> remaining : byPath.values()) {
            ordered.addAll(remaining)
        }
        if (directOnRoot != null) {
            ordered.addAll(directOnRoot)
        }
        ordered
    }

    private static List<Class<? extends Annotation>> metaAnnotationPathOf(MergedAnnotation<Import> annotation) {
        List<Class<? extends Annotation>> path = []
        MergedAnnotation<?> current = annotation.metaSource
        while (current != null) {
            path.add(current.type)
            current = current.metaSource
        }
        Collections.reverse(path)
        path
    }

    private static void collectOrderedImports(AnnotatedElement element,
                                              List<Class<? extends Annotation>> currentPath,
                                              Set<Class<? extends Annotation>> visitedOnPath,
                                              Map<List<Class<? extends Annotation>>, List<MergedAnnotation<Import>>> byPath,
                                              List<MergedAnnotation<Import>> ordered) {
        for (Annotation declared : element.declaredAnnotations) {
            Annotation[] repeated = findRepeatedAnnotations(declared)
            if (repeated != null && repeated.length > 0) {
                Set<Class<? extends Annotation>> seenRepeatedTypes = new LinkedHashSet<>()
                for (Annotation rep : repeated) {
                    Class<? extends Annotation> repeatedType = rep.annotationType()
                    if (seenRepeatedTypes.add(repeatedType)) {
                        visitComposedAnnotation(repeatedType, currentPath, visitedOnPath, byPath, ordered)
                    }
                }
                continue
            }
            visitComposedAnnotation(declared.annotationType(), currentPath, visitedOnPath, byPath, ordered)
        }
        List<MergedAnnotation<Import>> directAtPath = byPath.remove(currentPath)
        if (directAtPath != null) {
            ordered.addAll(directAtPath)
        }
    }

    private static Annotation[] findRepeatedAnnotations(Annotation annotation) {
        Class<? extends Annotation> containerType = annotation.annotationType()
        try {
            Method valueMethod = containerType.getDeclaredMethod('value')
            Class<?> returnType = valueMethod.returnType
            if (returnType.array && Annotation.isAssignableFrom(returnType.componentType)) {
                Repeatable repeatable = returnType.componentType.getAnnotation(Repeatable)
                if (repeatable != null && repeatable.value() == containerType) {
                    return (Annotation[]) valueMethod.invoke(annotation)
                }
            }
        } catch (NoSuchMethodException | ReflectiveOperationException ignored) {
            return null
        }
        null
    }

    private static void visitComposedAnnotation(Class<? extends Annotation> annotationType,
                                                List<Class<? extends Annotation>> currentPath,
                                                Set<Class<? extends Annotation>> visitedOnPath,
                                                Map<List<Class<? extends Annotation>>, List<MergedAnnotation<Import>>> byPath,
                                                List<MergedAnnotation<Import>> ordered) {
        if (annotationType == Import || annotationType.name.startsWith('java.lang.annotation.')) {
            return
        }
        if (visitedOnPath.add(annotationType)) {
            List<Class<? extends Annotation>> childPath = new ArrayList<>(currentPath)
            childPath.add(annotationType)
            collectOrderedImports(annotationType, childPath, visitedOnPath, byPath, ordered)
            visitedOnPath.remove(annotationType)
        }
    }

    /**
     * Whether any {@code @Conditional} on {@code declaringType} can still change outcome during
     * {@code REGISTER_BEAN} after passing {@code PARSE_CONFIGURATION}: either a
     * {@link ConfigurationCondition} in {@code REGISTER_BEAN} phase or a non-profile ordinary
     * {@link org.springframework.context.annotation.Condition} (which Spring evaluates in both phases).
     * {@code ProfileCondition} depends only on the {@code Environment} and cannot flip between phases.
     */
    private static boolean canBeSkippedAtRegisterBean(Class<?> declaringType) {
        MergedAnnotations.from(declaringType, SearchStrategy.DIRECT)
                .stream(Conditional)
                .anyMatch { MergedAnnotation<Conditional> annotation ->
                    annotation.getClassArray(MergedAnnotation.VALUE).any { Class<?> conditionClass ->
                        if (conditionClass.name == 'org.springframework.context.annotation.ProfileCondition') {
                            return false
                        }
                        if (!ConfigurationCondition.isAssignableFrom(conditionClass)) {
                            return true
                        }
                        ConfigurationCondition condition = (ConfigurationCondition) BeanUtils.instantiateClass(conditionClass)
                        condition.configurationPhase != ConfigurationCondition.ConfigurationPhase.PARSE_CONFIGURATION
                    }
                }
    }

    private static boolean isImportCallbackClass(Class<?> candidate) {
        ImportSelector.isAssignableFrom(candidate) ||
                BeanRegistrar.isAssignableFrom(candidate) ||
                ImportBeanDefinitionRegistrar.isAssignableFrom(candidate)
    }

    private static List<ImportSource> importSourcesOf(Class<?> testClass, GrailsApplicationBuilder builder) {
        List<ImportSource> sources = []
        for (Class<?> type : importDeclaringTypesOf(testClass)) {
            boolean hasAnyImport = MergedAnnotations.from(type, SearchStrategy.DIRECT).stream(Import).anyMatch {
                MergedAnnotation<Import> annotation -> annotation.getClassArray(MergedAnnotation.VALUE).length > 0
            }
            if (hasAnyImport) {
                sources.add(new ImportSource(type, builder))
            }
        }
        sources
    }

    private static List<Class<?>> importDeclaringTypesOf(Class<?> testClass) {
        List<Class<?>> hierarchy = []
        for (Class<?> type = testClass; type != null && type != Object; type = type.superclass) {
            hierarchy.add(0, type)
        }
        List<Class<?>> declaringTypes = []
        Set<Class<?>> visitedInterfaces = new HashSet<>()
        for (Class<?> type : hierarchy) {
            collectInterfaces(type.interfaces, visitedInterfaces, declaringTypes)
            declaringTypes.add(type)
        }
        declaringTypes
    }

    private static void collectInterfaces(Class<?>[] interfaces, Set<Class<?>> visited, List<Class<?>> result) {
        for (Class<?> type : interfaces) {
            if (visited.add(type)) {
                collectInterfaces(type.interfaces, visited, result)
                result.add(type)
            }
        }
    }

    private static boolean hasNonImportAttributes(Class<? extends Annotation> annotationType) {
        annotationType.declaredMethods.any { Method method ->
            AliasFor aliasFor = method.getAnnotation(AliasFor)
            aliasFor == null || aliasFor.annotation() != Import
        }
    }

    private static List<Annotation> effectiveComposedMetadataOf(MergedAnnotation<Import> annotation) {
        List<Annotation> metadata = []
        MergedAnnotation<?> current = annotation.metaSource
        while (current != null) {
            if (hasNonImportAttributes(current.type)) {
                metadata.add(current.synthesize())
            }
            current = current.metaSource
        }
        metadata
    }

    private boolean wouldApplyCallback(Class<?> callbackClass, List<Annotation> effectiveMetadata) {
        if (!appliedCallbacks.contains(callbackClass)) {
            return true
        }
        if (effectiveMetadata.isEmpty()) {
            return false
        }
        Set<List<Annotation>> seenMetadata = appliedCallbackMetadata[callbackClass]
        if (seenMetadata == null || seenMetadata.isEmpty()) {
            return false
        }
        !seenMetadata.contains(effectiveMetadata)
    }

    private boolean shouldApplyCallback(Class<?> callbackClass, List<Annotation> effectiveMetadata) {
        if (appliedCallbacks.add(callbackClass)) {
            if (!effectiveMetadata.isEmpty()) {
                appliedCallbackMetadata.computeIfAbsent(callbackClass) { new LinkedHashSet<>() }.add(effectiveMetadata)
            }
            return true
        }
        if (effectiveMetadata.isEmpty()) {
            return false
        }
        Set<List<Annotation>> seenMetadata = appliedCallbackMetadata[callbackClass]
        if (seenMetadata == null || seenMetadata.isEmpty()) {
            return false
        }
        seenMetadata.add(effectiveMetadata)
    }

    private void restoreAllActiveImportSourceMetadata() {
        for (ImportSource source : activeImportSources) {
            source.metadata.restoreFullMetadata()
        }
    }

    private static void configureSyntheticHolder(AnnotatedGenericBeanDefinition definition) {
        definition.setAbstract(true)
        definition.autowireCandidate = false
        definition.defaultCandidate = false
        definition.role = BeanDefinition.ROLE_INFRASTRUCTURE
    }

    private static Map<String, BeanDefinition> snapshotDefinitions(BeanDefinitionRegistry registry) {
        Map<String, BeanDefinition> snapshot = new LinkedHashMap<>()
        for (String name : registry.beanDefinitionNames) {
            snapshot[name] = registry.getBeanDefinition(name)
        }
        snapshot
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
            if (builder.hasTestConfigurations()) {
                builder.preTestConfigurationDefinitions.clear()
                builder.preTestConfigurationDefinitions.putAll(snapshotDefinitions(registry))
            }
        }

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        }
    }

    /**
     * Drives Spring's {@link ConfigurationClassPostProcessor} in three explicit phases when a test
     * declares {@code @Import}s or configuration classes:
     * <ol>
     *   <li>Phase 1: the test hierarchy's {@code @Import} sources, partitioned into sequential batches
     *       only after a {@code REGISTER_BEAN}-conditional source that shares a callback with a later
     *       source so no source is split and trait-before-spec ordering, exclusion filters, and
     *       {@code DeferredImportSelector.Group} sets remain intact. Non-callback test configuration
     *       classes are served through a {@code REGISTER_BEAN}-skipped placeholder so Spring's own
     *       {@code ImportRegistry} records their surviving importer without making them visible as beans
     *       before Phase 2.</li>
     *   <li>Phase 2: the test's own {@code configurationClasses} (stably sorted by {@code @Order}),
     *       parsed with full real metadata so their {@code @Bean} methods override imported definitions
     *       regardless of {@code @Order}.</li>
     *   <li>Phase 3: marks all test-contributed definitions as {@link #DECLARED_BY_TEST}, then parses
     *       the framework and included-plugin auto-configurations.</li>
     * </ol>
     * Preserves already-parsed configuration identity and Spring's {@code @PropertySource} ordering
     * across all phases, drains multi-hop registrars even when removed definitions offset added ones,
     * and installs a composite {@code ImportRegistry} (last phase wins) for Spring's own
     * {@code ImportAwareBeanPostProcessor}.
     */
    @CompileStatic
    static class TestConfigurationClassPostProcessor extends ConfigurationClassPostProcessor {

        private GrailsApplicationBuilder builder
        private ImportSourceMetadataReaderFactory testMetadataReaderFactory
        private Environment phaseEnvironment
        private ResourceLoader phaseResourceLoader
        private ClassLoader phaseBeanClassLoader
        private ApplicationStartup phaseApplicationStartup
        private BeanNameGenerator phaseBeanNameGenerator
        private ProblemReporter phaseProblemReporter
        private SourceExtractor phaseSourceExtractor

        void setBuilder(GrailsApplicationBuilder builder) {
            this.builder = builder
        }

        void setTestMetadataReaderFactory(ImportSourceMetadataReaderFactory testMetadataReaderFactory) {
            this.testMetadataReaderFactory = testMetadataReaderFactory
        }

        @Override
        void setEnvironment(Environment environment) {
            this.phaseEnvironment = environment
            super.setEnvironment(environment)
        }

        @Override
        void setResourceLoader(ResourceLoader resourceLoader) {
            this.phaseResourceLoader = resourceLoader
            super.setResourceLoader(resourceLoader)
        }

        @Override
        void setBeanClassLoader(ClassLoader classLoader) {
            this.phaseBeanClassLoader = classLoader
            super.setBeanClassLoader(classLoader)
        }

        @Override
        void setApplicationStartup(ApplicationStartup applicationStartup) {
            this.phaseApplicationStartup = applicationStartup
            super.setApplicationStartup(applicationStartup)
        }

        @Override
        void setBeanNameGenerator(BeanNameGenerator beanNameGenerator) {
            this.phaseBeanNameGenerator = beanNameGenerator
            super.setBeanNameGenerator(beanNameGenerator)
        }

        @Override
        void setProblemReporter(ProblemReporter problemReporter) {
            this.phaseProblemReporter = problemReporter
            super.setProblemReporter(problemReporter)
        }

        @Override
        void setSourceExtractor(SourceExtractor sourceExtractor) {
            this.phaseSourceExtractor = sourceExtractor
            super.setSourceExtractor(sourceExtractor)
        }

        @Override
        void processConfigBeanDefinitions(BeanDefinitionRegistry registry) {
            if (builder == null || testMetadataReaderFactory == null) {
                super.processConfigBeanDefinitions(registry)
                return
            }
            Environment rawEnvironment = phaseEnvironment ?: new StandardEnvironment()
            Environment orderedEnvironment = createOrderedPropertySourceEnvironment(rawEnvironment)
            DefaultListableBeanFactory beanFactory = registry instanceof DefaultListableBeanFactory ?
                    (DefaultListableBeanFactory) registry : null
            List<Object> harvestedImportRegistries = []

            try {
                // Phase 1: Test @Import sources. Any REGISTER_BEAN-conditional source that shares a
                // callback with a later source starts a batch (after any earlier sources finish) and
                // has its conditions evaluated against the current registry so it either runs confirmed
                // alongside the later sources in one pass or is omitted cleanly—keeping exclusion
                // filters, direct and indirect DeferredImportSelector groups, registrar phases, and
                // @ImportResource/@PropertySource processing intact in a single cycle.
                if (!builder.importSources.isEmpty()) {
                    testMetadataReaderFactory.deferTestConfigurations = true
                    List<List<ImportSource>> batches = partitionImportSourceBatches(builder.importSources)
                    batches.eachWithIndex { List<ImportSource> batch, int batchIndex ->
                        List<ImportSource> activeBatch = new ArrayList<>(batch)
                        if (!activeBatch.isEmpty() && activeBatch[0].metadata.deferDeduplication &&
                                sharesCallbackWithLaterSource(builder.importSources, builder.importSources.indexOf(activeBatch[0]))) {
                            if (shouldSkipImportSource(activeBatch[0], registry, orderedEnvironment)) {
                                activeBatch.remove(0)
                            } else {
                                activeBatch[0].metadata.confirmedActive = true
                            }
                        }
                        if (!activeBatch.isEmpty()) {
                            String prefix = batches.size() == 1 ?
                                    TEST_IMPORTS_BEAN_NAME + '#' :
                                    "${TEST_IMPORTS_BEAN_NAME}#batch${batchIndex}#"
                            runImportSourcesBatch(registry, activeBatch, prefix, orderedEnvironment, harvestedImportRegistries)
                        }
                    }
                    testMetadataReaderFactory.deferTestConfigurations = false
                    testMetadataReaderFactory.clearSources()
                }

                // Phase 2: Test's own configurationClasses (nested @Configuration, BeansConfiguration, etc.)
                if (!builder.deferredConfigurationClasses.isEmpty()) {
                    List<Class<?>> ordered = new ArrayList<>(builder.deferredConfigurationClasses)
                    if (!builder.importSources.isEmpty()) {
                        ordered.sort(Comparator.comparingInt { Class<?> cls ->
                            OrderUtils.getOrder(cls, Ordered.LOWEST_PRECEDENCE)
                        })
                    }
                    AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, orderedEnvironment)
                    for (Class<?> configurationClass : ordered) {
                        if (!isConfigurationClassRegistered(registry, configurationClass)) {
                            reader.register(configurationClass)
                        }
                    }
                    runConfigurationPhase(registry, orderedEnvironment, harvestedImportRegistries)
                }

                // Phase 3: Finalize DECLARED_BY_TEST, then parse framework and included-plugin auto-configurations
                finalizeTestDefinitions(registry)
                if (!builder.deferredAutoConfigurations.isEmpty()) {
                    AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, orderedEnvironment)
                    boolean registeredAny = false
                    for (Class<?> autoConfiguration : builder.deferredAutoConfigurations) {
                        if (!isConfigurationClassRegistered(registry, autoConfiguration)) {
                            reader.register(autoConfiguration)
                            registeredAny = true
                        }
                    }
                    if (registeredAny) {
                        runConfigurationPhase(registry, orderedEnvironment, harvestedImportRegistries)
                    }
                }

                // Install the composite ImportRegistry for Spring's own ImportAwareBeanPostProcessor
                if (beanFactory != null && !harvestedImportRegistries.isEmpty()) {
                    if (beanFactory.containsSingleton(IMPORT_REGISTRY_BEAN_NAME)) {
                        beanFactory.destroySingleton(IMPORT_REGISTRY_BEAN_NAME)
                    }
                    beanFactory.registerSingleton(
                            IMPORT_REGISTRY_BEAN_NAME,
                            compositeImportRegistry(harvestedImportRegistries)
                    )
                }
            } finally {
                testMetadataReaderFactory.deferTestConfigurations = false
                testMetadataReaderFactory.clearSources()
                testMetadataReaderFactory.clearKnownClasses()
                testMetadataReaderFactory.clearCache()
            }
        }

        private boolean shouldSkipImportSource(ImportSource source,
                                               BeanDefinitionRegistry registry,
                                               Environment orderedEnvironment) {
            AnnotationMetadata metadata = AnnotationMetadata.introspect(source.declaringType)
            if (!metadata.isAnnotated(Conditional.name)) {
                return false
            }
            ClassLoader classLoader = phaseBeanClassLoader ?: builder.testClass?.classLoader ?: this.class.classLoader
            ResourceLoader resourceLoader = phaseResourceLoader ?: new DefaultResourceLoader(classLoader)
            ConfigurableListableBeanFactory beanFactory = registry instanceof ConfigurableListableBeanFactory ?
                    (ConfigurableListableBeanFactory) registry : null
            ConditionContext context = new ImportSourceConditionContext(
                    registry, beanFactory, orderedEnvironment, resourceLoader, classLoader)
            List<Condition> conditions = collectConditions(metadata, classLoader)
            for (ConfigurationCondition.ConfigurationPhase phase : [
                    ConfigurationCondition.ConfigurationPhase.PARSE_CONFIGURATION,
                    ConfigurationCondition.ConfigurationPhase.REGISTER_BEAN
            ]) {
                for (Condition condition : conditions) {
                    ConfigurationCondition.ConfigurationPhase requiredPhase = condition instanceof ConfigurationCondition ?
                            ((ConfigurationCondition) condition).configurationPhase : null
                    boolean matchesPhase = (phase == ConfigurationCondition.ConfigurationPhase.PARSE_CONFIGURATION &&
                            (requiredPhase == null || requiredPhase == phase)) ||
                            (phase == ConfigurationCondition.ConfigurationPhase.REGISTER_BEAN && requiredPhase == phase)
                    if (matchesPhase && !condition.matches(context, metadata)) {
                        return true
                    }
                }
            }
            false
        }

        private static List<Condition> collectConditions(AnnotationMetadata metadata, ClassLoader classLoader) {
            MultiValueMap<String, Object> attrs = metadata.getAllAnnotationAttributes(Conditional.name, true)
            List<Object> values = attrs?.get('value')
            if (values == null) {
                return Collections.<Condition>emptyList()
            }
            List<Condition> conditions = []
            for (Object value : values) {
                if (value instanceof String[]) {
                    for (String conditionClassName : (String[]) value) {
                        Class<?> conditionClass = ClassUtils.forName(conditionClassName, classLoader)
                        conditions.add((Condition) BeanUtils.instantiateClass(conditionClass))
                    }
                }
            }
            AnnotationAwareOrderComparator.sort(conditions)
            conditions
        }

        private static List<List<ImportSource>> partitionImportSourceBatches(List<ImportSource> sources) {
            List<List<ImportSource>> batches = []
            List<ImportSource> currentBatch = []
            for (int i = 0; i < sources.size(); i++) {
                if (!currentBatch.isEmpty() && sharesCallbackWithLaterSource(sources, i)) {
                    batches.add(currentBatch)
                    currentBatch = []
                }
                currentBatch.add(sources[i])
            }
            if (!currentBatch.isEmpty()) {
                batches.add(currentBatch)
            }
            batches
        }

        private static boolean sharesCallbackWithLaterSource(List<ImportSource> sources, int index) {
            ImportSource current = sources[index]
            if (!current.metadata.deferDeduplication) {
                return false
            }
            List<PendingImportEntry> currentCallbacks = collectImportEntries(current.declaringType).findAll {
                PendingImportEntry entry -> isImportCallbackClass(entry.imported)
            }
            if (currentCallbacks.isEmpty()) {
                return false
            }
            for (int j = index + 1; j < sources.size(); j++) {
                for (PendingImportEntry later : collectImportEntries(sources[j].declaringType)) {
                    if (!isImportCallbackClass(later.imported)) {
                        continue
                    }
                    if (currentCallbacks.any { PendingImportEntry earlier ->
                        earlier.imported == later.imported &&
                                (earlier.effectiveMetadata.isEmpty() ||
                                        later.effectiveMetadata.isEmpty() ||
                                        earlier.effectiveMetadata == later.effectiveMetadata)
                    }) {
                        return true
                    }
                }
            }
            false
        }

        private void runImportSourcesBatch(BeanDefinitionRegistry registry,
                                           List<ImportSource> sources,
                                           String beanNamePrefix,
                                           Environment orderedEnvironment,
                                           List<Object> harvestedImportRegistries) {
            builder.activeImportSources = sources
            testMetadataReaderFactory.setSources(sources)
            List<String> holderNames = []
            try {
                sources.eachWithIndex { ImportSource source, int index ->
                    String beanName = beanNamePrefix + index
                    AnnotatedGenericBeanDefinition holder = new AnnotatedGenericBeanDefinition(source.metadata)
                    configureSyntheticHolder(holder)
                    holderNames.add(beanName)
                    registry.registerBeanDefinition(beanName, holder)
                }
                runConfigurationPhase(registry, orderedEnvironment, harvestedImportRegistries)
            } finally {
                for (String holderName : holderNames) {
                    if (registry.containsBeanDefinition(holderName)) {
                        registry.removeBeanDefinition(holderName)
                    }
                }
                builder.activeImportSources = []
            }
        }

        private void runConfigurationPhase(BeanDefinitionRegistry registry,
                                           Environment orderedEnvironment,
                                           List<Object> harvestedImportRegistries) {
            DefaultListableBeanFactory beanFactory = registry instanceof DefaultListableBeanFactory ?
                    (DefaultListableBeanFactory) registry : null
            ConfigurationParsingBeanFactory parsingBeanFactory = registry instanceof ConfigurationParsingBeanFactory ?
                    (ConfigurationParsingBeanFactory) registry : null
            Set<BeanDefinition> processedDefinitions = Collections.newSetFromMap(new IdentityHashMap<>())
            while (true) {
                boolean hasUnseenUnmarked = false
                for (String name : registry.beanDefinitionNames) {
                    BeanDefinition definition = registry.getBeanDefinition(name)
                    if (definition.factoryMethodName != null ||
                            !definition.beanClassName ||
                            definition.getAttribute(CONFIGURATION_CLASS_ATTRIBUTE) != null) {
                        continue
                    }
                    if (testMetadataReaderFactory.isDeferredStub(definition.beanClassName)) {
                        continue
                    }
                    if (testMetadataReaderFactory.isAlreadyParsed(definition.beanClassName)) {
                        markAlreadyParsedLiveDefinition(definition, testMetadataReaderFactory)
                        continue
                    }
                    if (processedDefinitions.add(definition)) {
                        hasUnseenUnmarked = true
                    }
                }
                if (!hasUnseenUnmarked) {
                    break
                }
                if (beanFactory != null && beanFactory.containsSingleton(IMPORT_REGISTRY_BEAN_NAME)) {
                    beanFactory.destroySingleton(IMPORT_REGISTRY_BEAN_NAME)
                }
                ConfigurationClassPostProcessor phaseProcessor = createPhaseProcessor(orderedEnvironment)
                Map<String, BeanDefinition> importedConfigDefinitions = [:]
                if (parsingBeanFactory != null) {
                    parsingBeanFactory.beginConfigurationParsing(testMetadataReaderFactory, importedConfigDefinitions)
                }
                try {
                    phaseProcessor.processConfigBeanDefinitions(registry)
                } finally {
                    if (parsingBeanFactory != null) {
                        parsingBeanFactory.endConfigurationParsing()
                    }
                    testMetadataReaderFactory.clearKnownClasses()
                }
                Object phaseImportRegistry = null
                if (beanFactory != null && beanFactory.containsSingleton(IMPORT_REGISTRY_BEAN_NAME)) {
                    phaseImportRegistry = beanFactory.getSingleton(IMPORT_REGISTRY_BEAN_NAME)
                    harvestedImportRegistries.add(phaseImportRegistry)
                    beanFactory.destroySingleton(IMPORT_REGISTRY_BEAN_NAME)
                }
                markAndRecordParsedConfigurations(registry, importedConfigDefinitions)
                if (phaseImportRegistry == null) {
                    break
                }
            }
        }

        private void markAndRecordParsedConfigurations(BeanDefinitionRegistry registry,
                                                       Map<String, BeanDefinition> importedConfigDefinitions) {
            ClassLoader classLoader = phaseBeanClassLoader ?: builder.testClass?.classLoader ?: this.class.classLoader
            Set<String> parsedClassNames = new LinkedHashSet<>()
            importedConfigDefinitions.each { String name, BeanDefinition definition ->
                if (registry.containsBeanDefinition(name) && registry.getBeanDefinition(name).is(definition)) {
                    if (definition.factoryMethodName == null &&
                            definition instanceof AnnotatedBeanDefinition &&
                            definition.beanClassName &&
                            !testMetadataReaderFactory.isDeferredStub(definition.beanClassName)) {
                        markAlreadyParsedConfiguration(definition)
                        if (definition.getAttribute(CONFIGURATION_CLASS_ATTRIBUTE) != null) {
                            parsedClassNames.add(definition.beanClassName)
                        }
                    }
                }
            }
            for (String name : registry.beanDefinitionNames) {
                if (name.startsWith(TEST_IMPORTS_BEAN_NAME)) {
                    continue
                }
                BeanDefinition definition = registry.getBeanDefinition(name)
                if (definition.factoryMethodName == null &&
                        definition.getAttribute(CONFIGURATION_CLASS_ATTRIBUTE) != null &&
                        definition.beanClassName) {
                    parsedClassNames.add(definition.beanClassName)
                }
            }
            for (String className : parsedClassNames) {
                if (testMetadataReaderFactory.isImportSource(className) ||
                        testMetadataReaderFactory.isDeferredStub(className)) {
                    continue
                }
                if (ClassUtils.isPresent(className, classLoader)) {
                    Class<?> resolved = ClassUtils.forName(className, classLoader)
                    if (isImportCallbackClass(resolved)) {
                        continue
                    }
                }
                testMetadataReaderFactory.recordAlreadyParsed(className)
            }
        }

        private static void markAlreadyParsedConfiguration(BeanDefinition definition, AnnotationMetadata metadata = null) {
            if (definition.getAttribute(CONFIGURATION_CLASS_ATTRIBUTE) != null) {
                return
            }
            AnnotationMetadata resolvedMetadata = metadata ?: (definition instanceof AnnotatedBeanDefinition ?
                    ((AnnotatedBeanDefinition) definition).metadata : null)
            if (resolvedMetadata == null) {
                return
            }
            Map<String, Object> configAttrs = resolvedMetadata.getAnnotationAttributes(Configuration.name)
            if (configAttrs != null && !Boolean.FALSE.equals(configAttrs['proxyBeanMethods'])) {
                boolean hasEnhancableBeanMethods = !resolvedMetadata.final && (
                        hasNonStaticBeanMethods(resolvedMetadata) ||
                        (resolvedMetadata.hasSuperClass() && resolvedMetadata.superClassName != Object.name) ||
                        resolvedMetadata.interfaceNames.length > 0
                )
                definition.setAttribute(CONFIGURATION_CLASS_ATTRIBUTE, hasEnhancableBeanMethods ? 'full' : 'lite')
            } else if (configAttrs != null ||
                    resolvedMetadata.isAnnotated(Component.name) ||
                    resolvedMetadata.isAnnotated(ComponentScan.name) ||
                    resolvedMetadata.isAnnotated(Import.name) ||
                    resolvedMetadata.isAnnotated(ImportResource.name) ||
                    hasAnyBeanMethods(resolvedMetadata)) {
                definition.setAttribute(CONFIGURATION_CLASS_ATTRIBUTE, 'lite')
            }
        }

        private static boolean hasNonStaticBeanMethods(AnnotationMetadata metadata) {
            try {
                return metadata.getAnnotatedMethods(Bean.name).any { MethodMetadata m -> !m.static }
            } catch (Throwable ignored) {
                return false
            }
        }

        private static boolean hasAnyBeanMethods(AnnotationMetadata metadata) {
            try {
                return metadata.hasAnnotatedMethods(Bean.name)
            } catch (Throwable ignored) {
                return false
            }
        }

        private static Environment createOrderedPropertySourceEnvironment(Environment environment) {
            if (!(environment instanceof ConfigurableEnvironment)) {
                return environment
            }
            ConfigurableEnvironment configurable = (ConfigurableEnvironment) environment
            OrderedMutablePropertySources orderedSources = new OrderedMutablePropertySources(configurable.propertySources)
            Class<?>[] interfaces = ClassUtils.getAllInterfaces(configurable)
            InvocationHandler handler = { Object proxy, Method method, Object[] args ->
                if (method.name == 'getPropertySources' && (args == null || args.length == 0)) {
                    return orderedSources
                }
                try {
                    return method.invoke(configurable, args)
                } catch (InvocationTargetException ex) {
                    throw ex.targetException
                }
            } as InvocationHandler
            (Environment) Proxy.newProxyInstance(configurable.class.classLoader, interfaces, handler)
        }

        private ConfigurationClassPostProcessor createPhaseProcessor(Environment orderedEnvironment) {
            ConfigurationClassPostProcessor delegate = new ConfigurationClassPostProcessor()
            delegate.environment = orderedEnvironment
            if (phaseResourceLoader != null) {
                delegate.resourceLoader = phaseResourceLoader
            }
            if (phaseBeanClassLoader != null) {
                delegate.beanClassLoader = phaseBeanClassLoader
            }
            if (phaseApplicationStartup != null) {
                delegate.applicationStartup = phaseApplicationStartup
            }
            if (phaseBeanNameGenerator != null) {
                delegate.beanNameGenerator = phaseBeanNameGenerator
            }
            if (phaseProblemReporter != null) {
                delegate.problemReporter = phaseProblemReporter
            }
            if (phaseSourceExtractor != null) {
                delegate.sourceExtractor = phaseSourceExtractor
            }
            delegate.metadataReaderFactory = testMetadataReaderFactory
            delegate
        }

        private void finalizeTestDefinitions(BeanDefinitionRegistry registry) {
            builder.testDeclaredBeanDefinitions.clear()
            for (String name : registry.beanDefinitionNames) {
                BeanDefinition definition = registry.getBeanDefinition(name)
                if (!builder.preTestConfigurationDefinitions[name].is(definition) &&
                        !isNestedComponentOfConfiguration(definition, registry)) {
                    definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE)
                    builder.testDeclaredBeanDefinitions[name] = definition
                }
            }
        }

        private static Object compositeImportRegistry(List<Object> registries) {
            if (registries.size() == 1) {
                return registries[0]
            }
            Class<?> importRegistryType = registries[0].class.interfaces.find { Class<?> itf ->
                itf.simpleName == 'ImportRegistry'
            }
            if (importRegistryType == null) {
                return registries.last()
            }
            Method getImportingClassFor = importRegistryType.getMethod('getImportingClassFor', String)
            Method removeImportingClass = importRegistryType.getMethod('removeImportingClass', String)
            ReflectionUtils.makeAccessible(getImportingClassFor)
            ReflectionUtils.makeAccessible(removeImportingClass)
            InvocationHandler handler = { Object proxy, Method method, Object[] args ->
                try {
                    if (method.name == 'getImportingClassFor' && args != null && args.length == 1) {
                        for (int i = registries.size() - 1; i >= 0; i--) {
                            Object found = getImportingClassFor.invoke(registries[i], args[0])
                            if (found != null) {
                                return found
                            }
                        }
                        return null
                    }
                    if (method.name == 'removeImportingClass' && args != null && args.length == 1) {
                        for (Object reg : registries) {
                            removeImportingClass.invoke(reg, args[0])
                        }
                        return null
                    }
                    if (method.name == 'equals' && args != null && args.length == 1) {
                        return proxy.is(args[0])
                    }
                    if (method.name == 'hashCode' && (args == null || args.length == 0)) {
                        return System.identityHashCode(proxy)
                    }
                    if (method.name == 'toString' && (args == null || args.length == 0)) {
                        return 'CompositeImportRegistry'
                    }
                    return null
                } catch (InvocationTargetException ex) {
                    throw ex.targetException
                }
            } as InvocationHandler
            Proxy.newProxyInstance(importRegistryType.classLoader, [importRegistryType] as Class<?>[], handler)
        }
    }

    private static StackWalker.StackFrame immediateExternalCaller() {
        StackWalker.getInstance().walk { Stream<StackWalker.StackFrame> frames ->
            frames.dropWhile { StackWalker.StackFrame frame ->
                frame.className.startsWith(GrailsApplicationBuilder.name)
            }.findFirst().orElse(null)
        }
    }

    private static boolean isConfigurationCandidateMetadata(AnnotationMetadata metadata) {
        if (metadata.interface) {
            return false
        }
        if (metadata.isAnnotated(Configuration.name) ||
                metadata.isAnnotated(Component.name) ||
                metadata.isAnnotated(ComponentScan.name) ||
                metadata.isAnnotated(Import.name) ||
                metadata.isAnnotated(ImportResource.name)) {
            return true
        }
        try {
            return metadata.hasAnnotatedMethods(Bean.name)
        } catch (Throwable ignored) {
            return false
        }
    }

    private static void markAlreadyParsedLiveDefinition(BeanDefinition definition,
                                                        ImportSourceMetadataReaderFactory metadataReaderFactory) {
        if (definition.getAttribute(CONFIGURATION_CLASS_ATTRIBUTE) != null ||
                definition.factoryMethodName != null ||
                !definition.beanClassName) {
            return
        }
        AnnotationMetadata metadata = null
        if (definition instanceof AnnotatedBeanDefinition) {
            metadata = ((AnnotatedBeanDefinition) definition).metadata
        } else if (definition instanceof AbstractBeanDefinition && ((AbstractBeanDefinition) definition).hasBeanClass()) {
            Class<?> originalClass = ((AbstractBeanDefinition) definition).beanClass
            if (BeanFactoryPostProcessor.isAssignableFrom(originalClass) ||
                    BeanPostProcessor.isAssignableFrom(originalClass) ||
                    AopInfrastructureBean.isAssignableFrom(originalClass) ||
                    EventListenerFactory.isAssignableFrom(originalClass)) {
                return
            }
            metadata = metadataReaderFactory.readRealMetadata(originalClass)
        } else {
            metadata = metadataReaderFactory.readClassFileMetadata(definition.beanClassName)
        }
        if (metadata != null) {
            TestConfigurationClassPostProcessor.markAlreadyParsedConfiguration(definition, metadata)
        }
    }

    @CompileStatic
    private static final class ImportSourceConditionContext implements ConditionContext {

        private final BeanDefinitionRegistry registry
        private final ConfigurableListableBeanFactory beanFactory
        private final Environment environment
        private final ResourceLoader resourceLoader
        private final ClassLoader classLoader

        ImportSourceConditionContext(BeanDefinitionRegistry registry,
                                     ConfigurableListableBeanFactory beanFactory,
                                     Environment environment,
                                     ResourceLoader resourceLoader,
                                     ClassLoader classLoader) {
            this.registry = registry
            this.beanFactory = beanFactory
            this.environment = environment
            this.resourceLoader = resourceLoader
            this.classLoader = classLoader
        }

        @Override BeanDefinitionRegistry getRegistry() { registry }
        @Override ConfigurableListableBeanFactory getBeanFactory() { beanFactory }
        @Override Environment getEnvironment() { environment }
        @Override ResourceLoader getResourceLoader() { resourceLoader }
        @Override ClassLoader getClassLoader() { classLoader }
    }

    /**
     * {@link DefaultListableBeanFactory} subclass that supplies read-through metadata views to
     * {@link ConfigurationClassPostProcessor} during candidate discovery without mutating resolved
     * {@code beanClass} values, reordering definitions, or losing {@code parentName} on live
     * {@link BeanDefinition}s, and records definitions actually registered by Spring's imported
     * configuration class registration.
     */
    @CompileStatic
    private static final class ConfigurationParsingBeanFactory extends DefaultListableBeanFactory {

        private ImportSourceMetadataReaderFactory parsingMetadataReaderFactory
        private Map<String, BeanDefinition> importedConfigDefinitions

        void beginConfigurationParsing(ImportSourceMetadataReaderFactory metadataReaderFactory,
                                       Map<String, BeanDefinition> importedConfigDefinitions) {
            this.parsingMetadataReaderFactory = metadataReaderFactory
            this.importedConfigDefinitions = importedConfigDefinitions
        }

        void endConfigurationParsing() {
            this.parsingMetadataReaderFactory = null
            this.importedConfigDefinitions = null
        }

        @Override
        void registerBeanDefinition(String beanName, BeanDefinition beanDefinition) {
            super.registerBeanDefinition(beanName, beanDefinition)
            if (importedConfigDefinitions != null && isImportedConfigurationClassRegistration()) {
                importedConfigDefinitions[beanName] = beanDefinition
            }
        }

        @Override
        BeanDefinition getBeanDefinition(String beanName) throws NoSuchBeanDefinitionException {
            BeanDefinition definition = super.getBeanDefinition(beanName)
            if (parsingMetadataReaderFactory != null &&
                    definition.factoryMethodName == null &&
                    definition.beanClassName != null &&
                    definition.getAttribute(CONFIGURATION_CLASS_ATTRIBUTE) == null &&
                    isConfigurationClassPostProcessorCandidateScan()) {
                return adaptDefinitionForParsing(definition)
            }
            definition
        }

        private BeanDefinition adaptDefinitionForParsing(BeanDefinition definition) {
            String className = definition.beanClassName
            if (parsingMetadataReaderFactory.isDeferredStub(className)) {
                return new SkipCandidateBeanDefinitionView(definition)
            }
            if (parsingMetadataReaderFactory.isAlreadyParsed(className)) {
                markAlreadyParsedLiveDefinition(definition, parsingMetadataReaderFactory)
                return new SkipCandidateBeanDefinitionView(definition)
            }
            if (definition instanceof AnnotatedBeanDefinition) {
                AnnotationMetadata metadata = ((AnnotatedBeanDefinition) definition).metadata
                if (metadata instanceof StandardAnnotationMetadata) {
                    Class<?> introspected = ((StandardAnnotationMetadata) metadata).introspectedClass
                    AnnotationMetadata realMetadata = parsingMetadataReaderFactory.readRealMetadata(introspected, metadata)
                    if (!isConfigurationCandidateMetadata(realMetadata)) {
                        return definition
                    }
                    parsingMetadataReaderFactory.registerKnownClass(introspected)
                    return new MetadataReaderBackedBeanDefinitionView(definition, realMetadata)
                }
                return definition
            }
            if (definition instanceof AbstractBeanDefinition && ((AbstractBeanDefinition) definition).hasBeanClass()) {
                Class<?> originalClass = ((AbstractBeanDefinition) definition).beanClass
                if (BeanFactoryPostProcessor.isAssignableFrom(originalClass) ||
                        BeanPostProcessor.isAssignableFrom(originalClass) ||
                        AopInfrastructureBean.isAssignableFrom(originalClass) ||
                        EventListenerFactory.isAssignableFrom(originalClass)) {
                    return definition
                }
                AnnotationMetadata realMetadata = parsingMetadataReaderFactory.readRealMetadata(originalClass)
                if (!isConfigurationCandidateMetadata(realMetadata)) {
                    return definition
                }
                parsingMetadataReaderFactory.registerKnownClass(originalClass)
                return new MetadataReaderBackedBeanDefinitionView(definition, realMetadata)
            }
            definition
        }

        private static boolean isConfigurationClassPostProcessorCandidateScan() {
            StackWalker.StackFrame caller = immediateExternalCaller()
            caller != null &&
                    caller.className == ConfigurationClassPostProcessor.name &&
                    caller.methodName == 'processConfigBeanDefinitions'
        }

        private static boolean isImportedConfigurationClassRegistration() {
            StackWalker.getInstance().walk { Stream<StackWalker.StackFrame> frames ->
                frames.dropWhile { StackWalker.StackFrame frame ->
                    frame.className.startsWith(GrailsApplicationBuilder.name)
                }.limit(4).anyMatch { StackWalker.StackFrame frame ->
                    frame.className == 'org.springframework.context.annotation.ConfigurationClassBeanDefinitionReader' &&
                            frame.methodName == 'registerBeanDefinitionForImportedConfigurationClass'
                }
            }
        }
    }

    @CompileStatic
    private static class DelegatingBeanDefinitionView implements BeanDefinition {

        protected final BeanDefinition delegate

        DelegatingBeanDefinitionView(BeanDefinition delegate) {
            this.delegate = delegate
        }

        @Override void setParentName(String parentName) { delegate.parentName = parentName }
        @Override String getParentName() { delegate.parentName }
        @Override void setBeanClassName(String beanClassName) { delegate.beanClassName = beanClassName }
        @Override String getBeanClassName() { delegate.beanClassName }
        @Override void setScope(String scope) { delegate.scope = scope }
        @Override String getScope() { delegate.scope }
        @Override void setLazyInit(boolean lazyInit) { delegate.lazyInit = lazyInit }
        @Override boolean isLazyInit() { delegate.lazyInit }
        @Override void setDependsOn(String... dependsOn) { delegate.dependsOn = dependsOn }
        @Override String[] getDependsOn() { delegate.dependsOn }
        @Override void setAutowireCandidate(boolean autowireCandidate) { delegate.autowireCandidate = autowireCandidate }
        @Override boolean isAutowireCandidate() { delegate.autowireCandidate }
        @Override void setPrimary(boolean primary) { delegate.primary = primary }
        @Override boolean isPrimary() { delegate.primary }
        @Override void setFallback(boolean fallback) { delegate.fallback = fallback }
        @Override boolean isFallback() { delegate.fallback }
        @Override void setFactoryBeanName(String factoryBeanName) { delegate.factoryBeanName = factoryBeanName }
        @Override String getFactoryBeanName() { delegate.factoryBeanName }
        @Override void setFactoryMethodName(String factoryMethodName) { delegate.factoryMethodName = factoryMethodName }
        @Override String getFactoryMethodName() { delegate.factoryMethodName }
        @Override ConstructorArgumentValues getConstructorArgumentValues() { delegate.constructorArgumentValues }
        @Override boolean hasConstructorArgumentValues() { delegate.hasConstructorArgumentValues() }
        @Override MutablePropertyValues getPropertyValues() { delegate.propertyValues }
        @Override boolean hasPropertyValues() { delegate.hasPropertyValues() }
        @Override void setInitMethodName(String initMethodName) { delegate.initMethodName = initMethodName }
        @Override String getInitMethodName() { delegate.initMethodName }
        @Override void setDestroyMethodName(String destroyMethodName) { delegate.destroyMethodName = destroyMethodName }
        @Override String getDestroyMethodName() { delegate.destroyMethodName }
        @Override void setRole(int role) { delegate.role = role }
        @Override int getRole() { delegate.role }
        @Override void setDescription(String description) { delegate.description = description }
        @Override String getDescription() { delegate.description }
        @Override ResolvableType getResolvableType() { delegate.resolvableType }
        @Override boolean isSingleton() { delegate.singleton }
        @Override boolean isPrototype() { delegate.prototype }
        @Override boolean isAbstract() { delegate.abstract }
        @Override String getResourceDescription() { delegate.resourceDescription }
        @Override BeanDefinition getOriginatingBeanDefinition() { delegate.originatingBeanDefinition }
        @Override void setAttribute(String name, Object value) { delegate.setAttribute(name, value) }
        @Override Object getAttribute(String name) { delegate.getAttribute(name) }
        @Override <T> T computeAttribute(String name, Function<String, T> computeFunction) { delegate.computeAttribute(name, computeFunction) }
        @Override Object removeAttribute(String name) { delegate.removeAttribute(name) }
        @Override boolean hasAttribute(String name) { delegate.hasAttribute(name) }
        @Override String[] attributeNames() { delegate.attributeNames() }
        @Override Object getSource() { delegate.source }
        @Override String toString() { delegate.toString() }
    }

    @CompileStatic
    private static final class SkipCandidateBeanDefinitionView extends DelegatingBeanDefinitionView {

        SkipCandidateBeanDefinitionView(BeanDefinition delegate) {
            super(delegate)
        }

        @Override
        String getBeanClassName() {
            null
        }

        @Override
        Object getAttribute(String name) {
            name == CONFIGURATION_CLASS_ATTRIBUTE ? 'deferred' : super.getAttribute(name)
        }
    }

    @CompileStatic
    private static final class MetadataReaderBackedBeanDefinitionView extends DelegatingBeanDefinitionView
            implements AnnotatedBeanDefinition {

        private final AnnotationMetadata metadata

        MetadataReaderBackedBeanDefinitionView(BeanDefinition delegate, AnnotationMetadata metadata) {
            super(delegate)
            this.metadata = metadata
        }

        @Override
        AnnotationMetadata getMetadata() {
            metadata
        }

        @Override
        MethodMetadata getFactoryMethodMetadata() {
            delegate instanceof AnnotatedBeanDefinition ? ((AnnotatedBeanDefinition) delegate).factoryMethodMetadata : null
        }
    }

    /**
     * Preserves Spring's {@code PropertySourceProcessor} relative ordering across multiple
     * {@code ConfigurationClassPostProcessor} phases for annotation-driven {@code @PropertySource}
     * registrations while keeping standard {@link MutablePropertySources} behavior for programmatic
     * calls from application callbacks.
     */
    @CompileStatic
    private static final class OrderedMutablePropertySources extends MutablePropertySources {

        private static final String PROPERTY_SOURCE_PROCESSOR_CLASS =
                'org.springframework.core.io.support.PropertySourceProcessor'

        private final MutablePropertySources delegate
        private final Deque<String> addedPropertySourceNames = new ArrayDeque<>()

        OrderedMutablePropertySources(MutablePropertySources delegate) {
            this.delegate = delegate
        }

        private static boolean isAnnotationPropertySourceRegistration() {
            StackWalker.StackFrame caller = immediateExternalCaller()
            caller != null && caller.className == PROPERTY_SOURCE_PROCESSOR_CLASS
        }

        private String lastPresentAddedName() {
            Iterator<String> descending = addedPropertySourceNames.descendingIterator()
            while (descending.hasNext()) {
                String candidate = descending.next()
                if (delegate.contains(candidate)) {
                    return candidate
                }
            }
            null
        }

        private void recordAdded(String name) {
            addedPropertySourceNames.remove(name)
            addedPropertySourceNames.addLast(name)
        }

        private boolean mergeIfAlreadyAdded(PropertySource<?> propertySource) {
            String name = propertySource.name
            if (!addedPropertySourceNames.contains(name)) {
                return false
            }
            PropertySource<?> existing = delegate.get(name)
            if (existing == null) {
                return false
            }
            PropertySource<?> newSource = propertySource instanceof ResourcePropertySource ?
                    ((ResourcePropertySource) propertySource).withResourceName() : propertySource
            if (existing instanceof CompositePropertySource) {
                ((CompositePropertySource) existing).addFirstPropertySource(newSource)
            } else {
                PropertySource<?> existingSource = existing instanceof ResourcePropertySource ?
                        ((ResourcePropertySource) existing).withResourceName() : existing
                CompositePropertySource composite = new CompositePropertySource(name)
                composite.addPropertySource(newSource)
                composite.addPropertySource(existingSource)
                delegate.replace(name, composite)
            }
            true
        }

        @Override Iterator<PropertySource<?>> iterator() { delegate.iterator() }
        @Override Spliterator<PropertySource<?>> spliterator() { delegate.spliterator() }
        @Override Stream<PropertySource<?>> stream() { delegate.stream() }
        @Override boolean contains(String name) { delegate.contains(name) }
        @Override PropertySource<?> get(String name) { delegate.get(name) }
        @Override void addFirst(PropertySource<?> propertySource) { delegate.addFirst(propertySource) }

        @Override
        void addLast(PropertySource<?> propertySource) {
            if (!isAnnotationPropertySourceRegistration()) {
                delegate.addLast(propertySource)
                return
            }
            if (mergeIfAlreadyAdded(propertySource)) {
                return
            }
            String anchor = lastPresentAddedName()
            if (anchor != null) {
                delegate.addBefore(anchor, propertySource)
            } else {
                delegate.addLast(propertySource)
            }
            recordAdded(propertySource.name)
        }

        @Override
        void addBefore(String relativePropertySourceName, PropertySource<?> propertySource) {
            if (!isAnnotationPropertySourceRegistration()) {
                delegate.addBefore(relativePropertySourceName, propertySource)
                return
            }
            if (mergeIfAlreadyAdded(propertySource)) {
                return
            }
            String anchor = lastPresentAddedName() ?: relativePropertySourceName
            delegate.addBefore(anchor, propertySource)
            recordAdded(propertySource.name)
        }

        @Override
        void addAfter(String relativePropertySourceName, PropertySource<?> propertySource) {
            delegate.addAfter(relativePropertySourceName, propertySource)
        }

        @Override int precedenceOf(PropertySource<?> propertySource) { delegate.precedenceOf(propertySource) }

        @Override
        PropertySource<?> remove(String name) {
            addedPropertySourceNames.remove(name)
            delegate.remove(name)
        }

        @Override
        void replace(String name, PropertySource<?> propertySource) {
            delegate.replace(name, propertySource)
        }

        @Override int size() { delegate.size() }
        @Override String toString() { delegate.toString() }
    }

    /**
     * One declaring type (a test class, a superclass or a trait) together with the {@link AnnotationMetadata}
     * Spring parses it through.
     */
    @CompileStatic
    private static final class ImportSource {

        final Class<?> declaringType
        final ImportSourceAnnotationMetadata metadata

        ImportSource(Class<?> declaringType, GrailsApplicationBuilder builder) {
            this.declaringType = declaringType
            this.metadata = new ImportSourceAnnotationMetadata(
                    declaringType, AnnotationMetadata.introspect(declaringType), builder)
        }
    }

    @CompileStatic
    private static final class PendingImportEntry {

        final Class<?> imported
        final List<Annotation> effectiveMetadata

        PendingImportEntry(Class<?> imported, List<Annotation> effectiveMetadata) {
            this.imported = imported
            this.effectiveMetadata = effectiveMetadata
        }
    }

    private static List<PendingImportEntry> collectImportEntries(Class<?> declaringType) {
        List<PendingImportEntry> entries = []
        for (MergedAnnotation<Import> annotation : orderedImportAnnotationsOf(declaringType)) {
            List<Annotation> effectiveMetadata = effectiveComposedMetadataOf(annotation)
            for (Class<?> imported : annotation.getClassArray(MergedAnnotation.VALUE)) {
                entries.add(new PendingImportEntry(imported, effectiveMetadata))
            }
        }
        entries
    }

    /**
     * Exposes a test class or trait's complete declaring {@link AnnotationMetadata} (annotations,
     * interfaces, superclass, member classes, and methods) to every downstream {@code ImportSelector},
     * {@code DeferredImportSelector}, {@code ImportBeanDefinitionRegistrar}, {@code BeanRegistrar},
     * and {@code ImportAware} callback, while isolating Spring's own {@code doProcessConfigurationClass}
     * traversal (member classes, bean methods, interfaces, superclass) from the test class itself.
     */
    @CompileStatic
    private static final class ImportSourceAnnotationMetadata implements AnnotationMetadata {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]
        private static final Set<String> COLLECTING_ANNOTATION_TYPES = Collections.singleton(Import.name)
        private static final Map<String, Object> COLLECTING_IMPORT_ATTRIBUTES =
                Collections.<String, Object>singletonMap('value', [
                        ImportSourceMetadataRestoreDeferredSelector.name,
                        ImportSourceSelector.name,
                        ImportSourceMetadataGuardSelector.name,
                        ImportSourcePostRegisterRegistrar.name
                ] as String[])

        private final Class<?> declaringType
        private final AnnotationMetadata delegate
        private final GrailsApplicationBuilder builder
        final boolean deferDeduplication
        boolean confirmedActive = false
        final List<CallbackClaim> tentativeClaims = []
        private boolean collecting = true
        private boolean exposeFullMetadata = false

        ImportSourceAnnotationMetadata(Class<?> declaringType, AnnotationMetadata delegate,
                                       GrailsApplicationBuilder builder) {
            this.declaringType = declaringType
            this.delegate = delegate
            this.builder = builder
            this.deferDeduplication = canBeSkippedAtRegisterBean(declaringType)
        }

        GrailsApplicationBuilder getBuilder() {
            builder
        }

        Class<?> getDeclaringType() {
            declaringType
        }

        void beginImportCallbacks() {
            this.collecting = false
            this.exposeFullMetadata = true
        }

        void guardAfterImportCallbacks() {
            this.exposeFullMetadata = false
        }

        void restoreFullMetadata() {
            this.collecting = false
            this.exposeFullMetadata = true
        }

        @Override
        String getClassName() {
            delegate.className
        }

        @Override
        boolean isInterface() {
            exposeFullMetadata ? delegate.interface : false
        }

        @Override
        boolean isAnnotation() {
            exposeFullMetadata ? delegate.annotation : false
        }

        @Override
        boolean isAbstract() {
            exposeFullMetadata ? delegate.abstract : false
        }

        @Override
        boolean isConcrete() {
            exposeFullMetadata ? delegate.concrete : true
        }

        @Override
        boolean isFinal() {
            exposeFullMetadata ? delegate.final : false
        }

        @Override
        boolean isIndependent() {
            exposeFullMetadata ? delegate.independent : true
        }

        @Override
        boolean hasEnclosingClass() {
            exposeFullMetadata ? delegate.hasEnclosingClass() : false
        }

        @Override
        String getEnclosingClassName() {
            exposeFullMetadata ? delegate.enclosingClassName : null
        }

        @Override
        boolean hasSuperClass() {
            exposeFullMetadata ? delegate.hasSuperClass() : false
        }

        @Override
        String getSuperClassName() {
            exposeFullMetadata ? delegate.superClassName : null
        }

        @Override
        String[] getInterfaceNames() {
            exposeFullMetadata ? delegate.interfaceNames : EMPTY_STRING_ARRAY
        }

        @Override
        String[] getMemberClassNames() {
            exposeFullMetadata ? delegate.memberClassNames : EMPTY_STRING_ARRAY
        }

        @Override
        MergedAnnotations getAnnotations() {
            delegate.annotations
        }

        @Override
        Set<String> getAnnotationTypes() {
            collecting ? COLLECTING_ANNOTATION_TYPES : delegate.annotationTypes
        }

        @Override
        Set<String> getMetaAnnotationTypes(String annotationName) {
            delegate.getMetaAnnotationTypes(annotationName)
        }

        @Override
        boolean hasAnnotation(String annotationName) {
            delegate.hasAnnotation(annotationName)
        }

        @Override
        boolean hasMetaAnnotation(String metaAnnotationName) {
            delegate.hasMetaAnnotation(metaAnnotationName)
        }

        @Override
        boolean isAnnotated(String annotationName) {
            delegate.isAnnotated(annotationName)
        }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName) {
            getAnnotationAttributes(annotationName, false)
        }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            if (collecting) {
                if (annotationName == Order.name) {
                    return null
                }
                if (annotationName == Import.name && classValuesAsString) {
                    return COLLECTING_IMPORT_ATTRIBUTES
                }
            }
            delegate.getAnnotationAttributes(annotationName, classValuesAsString)
        }

        @Override
        MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName) {
            delegate.getAllAnnotationAttributes(annotationName)
        }

        @Override
        MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            delegate.getAllAnnotationAttributes(annotationName, classValuesAsString)
        }

        @Override
        boolean hasAnnotatedMethods(String annotationName) {
            exposeFullMetadata ? delegate.hasAnnotatedMethods(annotationName) : false
        }

        @Override
        Set<MethodMetadata> getAnnotatedMethods(String annotationName) {
            exposeFullMetadata ? delegate.getAnnotatedMethods(annotationName) : Collections.<MethodMetadata>emptySet()
        }

        @Override
        Set<MethodMetadata> getDeclaredMethods() {
            exposeFullMetadata ? delegate.declaredMethods : Collections.<MethodMetadata>emptySet()
        }
    }

    /**
     * Queued first in {@code DeferredImportSelectorHandler} at highest precedence so complete declaring
     * metadata is restored on all active import sources before any user {@code DeferredImportSelector},
     * {@code ImportBeanDefinitionRegistrar}, {@code BeanRegistrar}, or {@code ImportAware} executes.
     */
    @CompileStatic
    static class ImportSourceMetadataRestoreDeferredSelector implements DeferredImportSelector, Ordered {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]

        @Override
        int getOrder() {
            Ordered.HIGHEST_PRECEDENCE
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            if (importingClassMetadata instanceof ImportSourceAnnotationMetadata) {
                ImportSourceAnnotationMetadata sourceMetadata = (ImportSourceAnnotationMetadata) importingClassMetadata
                sourceMetadata.restoreFullMetadata()
                sourceMetadata.builder.restoreAllActiveImportSourceMetadata()
            }
            EMPTY_STRING_ARRAY
        }
    }

    /**
     * Runs immediately after {@link ImportSourceSelector}'s recursive {@code processImports} returns
     * (in the outer loop, immune to any user selector's {@code exclusionFilter}) to re-enable structural
     * isolation before {@code ConfigurationClassParser.doProcessConfigurationClass} checks methods,
     * interfaces, and superclasses on the synthetic import holder.
     */
    @CompileStatic
    static class ImportSourceMetadataGuardSelector implements ImportSelector {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            if (importingClassMetadata instanceof ImportSourceAnnotationMetadata) {
                ((ImportSourceAnnotationMetadata) importingClassMetadata).guardAfterImportCallbacks()
            }
            EMPTY_STRING_ARRAY
        }
    }

    /**
     * Resolves merged {@code @Import} targets for an active test class or trait once Spring's
     * parse-time condition evaluation has passed, handing every {@code ImportSelector},
     * {@code DeferredImportSelector}, {@code BeanRegistrar}, {@code ImportBeanDefinitionRegistrar},
     * and {@code @Configuration} directly to Spring's own {@code ConfigurationClassParser}.
     */
    @CompileStatic
    static class ImportSourceSelector implements ImportSelector {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            if (!(importingClassMetadata instanceof ImportSourceAnnotationMetadata)) {
                return EMPTY_STRING_ARRAY
            }
            ImportSourceAnnotationMetadata sourceMetadata = (ImportSourceAnnotationMetadata) importingClassMetadata
            sourceMetadata.beginImportCallbacks()
            selectActiveImports(sourceMetadata)
        }

        private static String[] selectActiveImports(ImportSourceAnnotationMetadata sourceMetadata) {
            sourceMetadata.tentativeClaims.clear()
            GrailsApplicationBuilder builder = sourceMetadata.builder
            boolean deferDeduplication = sourceMetadata.deferDeduplication && !sourceMetadata.confirmedActive
            List<PendingImportEntry> entries = collectImportEntries(sourceMetadata.declaringType)
            Set<Class<?>> seenInSource = new LinkedHashSet<>()
            List<String> selected = []
            for (PendingImportEntry entry : entries) {
                Class<?> imported = entry.imported
                if (!seenInSource.add(imported)) {
                    continue
                }
                if (isImportCallbackClass(imported)) {
                    List<Annotation> effectiveMetadata = entry.effectiveMetadata
                    if (!builder.wouldApplyCallback(imported, effectiveMetadata)) {
                        continue
                    }
                    if (deferDeduplication) {
                        sourceMetadata.tentativeClaims.add(new CallbackClaim(imported, effectiveMetadata))
                        selected.add(imported.name)
                    } else if (builder.shouldApplyCallback(imported, effectiveMetadata)) {
                        selected.add(imported.name)
                    }
                } else {
                    selected.add(imported.name)
                }
            }
            selected as String[]
        }
    }

    @CompileStatic
    private static final class CallbackClaim {

        final Class<?> callbackClass
        final List<Annotation> effectiveMetadata

        CallbackClaim(Class<?> callbackClass, List<Annotation> effectiveMetadata) {
            this.callbackClass = callbackClass
            this.effectiveMetadata = effectiveMetadata
        }
    }

    /**
     * Runs at {@code REGISTER_BEAN} time only if its originating import source survived condition
     * evaluation, committing that source's tentative callback claims.
     */
    @CompileStatic
    static class ImportSourcePostRegisterRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            if (!(importingClassMetadata instanceof ImportSourceAnnotationMetadata)) {
                return
            }
            ImportSourceAnnotationMetadata sourceMetadata = (ImportSourceAnnotationMetadata) importingClassMetadata
            GrailsApplicationBuilder builder = sourceMetadata.builder
            for (CallbackClaim claim : sourceMetadata.tentativeClaims) {
                builder.shouldApplyCallback(claim.callbackClass, claim.effectiveMetadata)
            }
        }
    }

    /**
     * Serves {@link ImportSourceAnnotationMetadata} for active Phase 1 test import sources and
     * {@link PlaceholderConfigurationMetadata} for deferred non-callback test configuration classes
     * during Phase 1 or already-parsed configuration classes in later passes so Spring updates
     * {@code ImportRegistry} without registering placeholder beans or re-running registrars.
     */
    @CompileStatic
    private static final class ImportSourceMetadataReaderFactory implements MetadataReaderFactory {

        private static final String SOURCE_CLASS_NAME =
                'org.springframework.context.annotation.ConfigurationClassParser$SourceClass'
        private static final String HIERARCHY_FILTER_CLASS =
                'org.springframework.core.type.filter.AbstractTypeHierarchyTraversingFilter'

        private final MetadataReaderFactory delegate
        private final Map<String, ImportSource> sourcesByName
        private final Set<String> allImportSourceClassNames
        private final Set<String> deferredStubClassNames
        private final Set<String> alreadyParsedClassNames = new LinkedHashSet<>()
        private final Map<String, Class<?>> knownClassesByName = [:]
        private final ClassLoader classLoader
        boolean deferTestConfigurations = false

        ImportSourceMetadataReaderFactory(MetadataReaderFactory delegate,
                                          Map<String, ImportSource> sourcesByName,
                                          Set<String> deferredStubClassNames,
                                          ClassLoader classLoader) {
            this.delegate = delegate
            this.sourcesByName = sourcesByName
            this.allImportSourceClassNames = new LinkedHashSet<>(sourcesByName.keySet())
            this.deferredStubClassNames = deferredStubClassNames
            this.classLoader = classLoader
        }

        boolean isImportSource(String className) {
            allImportSourceClassNames.contains(className)
        }

        boolean isDeferredStub(String className) {
            deferTestConfigurations && deferredStubClassNames.contains(className)
        }

        boolean isAlreadyParsed(String className) {
            alreadyParsedClassNames.contains(className)
        }

        void recordAlreadyParsed(String className) {
            alreadyParsedClassNames.add(className)
        }

        void registerKnownClass(Class<?> type) {
            knownClassesByName[type.name] = type
        }

        void clearKnownClasses() {
            knownClassesByName.clear()
        }

        void setSources(List<ImportSource> activeSources) {
            sourcesByName.clear()
            for (ImportSource source : activeSources) {
                sourcesByName[source.declaringType.name] = source
            }
        }

        void clearSources() {
            sourcesByName.clear()
        }

        void clearCache() {
            if (delegate instanceof CachingMetadataReaderFactory) {
                ((CachingMetadataReaderFactory) delegate).clearCache()
            }
        }

        AnnotationMetadata readRealMetadata(Class<?> configurationClass, AnnotationMetadata fallback = null) {
            try {
                return delegate.getMetadataReader(configurationClass.name).annotationMetadata
            } catch (IOException ignored) {
                return new NonStandardAnnotationMetadata(fallback ?: AnnotationMetadata.introspect(configurationClass))
            }
        }

        AnnotationMetadata readClassFileMetadata(String className) {
            try {
                return delegate.getMetadataReader(className).annotationMetadata
            } catch (IOException ignored) {
                Class<?> known = knownClassesByName[className]
                return known != null ? new NonStandardAnnotationMetadata(AnnotationMetadata.introspect(known)) : null
            }
        }

        private static boolean isTypeHierarchyLookup() {
            StackWalker.getInstance().walk { Stream<StackWalker.StackFrame> frames ->
                frames.dropWhile { StackWalker.StackFrame frame ->
                    frame.className.startsWith(GrailsApplicationBuilder.name)
                }.limit(6).anyMatch { StackWalker.StackFrame frame ->
                    (frame.className == SOURCE_CLASS_NAME &&
                            (frame.methodName == 'getSuperClass' ||
                                    frame.methodName == 'getInterfaces' ||
                                    frame.methodName == 'isAssignable')) ||
                            frame.className == HIERARCHY_FILTER_CLASS
                }
            }
        }

        @Override
        MetadataReader getMetadataReader(String className) throws IOException {
            ImportSource source = sourcesByName[className]
            if (source != null) {
                return new ImportSourceMetadataReader(source)
            }
            if (((deferTestConfigurations && deferredStubClassNames.contains(className)) ||
                    alreadyParsedClassNames.contains(className)) &&
                    !isTypeHierarchyLookup()) {
                return new PlaceholderConfigurationMetadataReader(className, classLoader)
            }
            try {
                return delegate.getMetadataReader(className)
            } catch (IOException ex) {
                Class<?> known = knownClassesByName[className]
                if (known != null) {
                    return new NonStandardAnnotationMetadataReader(known)
                }
                if (ClassUtils.isPresent(className, classLoader)) {
                    Class<?> resolved = ClassUtils.forName(className, classLoader)
                    return new NonStandardAnnotationMetadataReader(resolved)
                }
                throw ex
            }
        }

        @Override
        MetadataReader getMetadataReader(Resource resource) throws IOException {
            delegate.getMetadataReader(resource)
        }

        @Override
        ResourceLoader getResourceLoader() {
            delegate.resourceLoader
        }
    }

    @CompileStatic
    private static final class ImportSourceMetadataReader implements MetadataReader {

        private final ImportSource source

        ImportSourceMetadataReader(ImportSource source) {
            this.source = source
        }

        @Override
        Resource getResource() {
            new ClassPathResource(
                    ClassUtils.convertClassNameToResourcePath(source.declaringType.name) + ClassUtils.CLASS_FILE_SUFFIX,
                    source.declaringType.classLoader
            )
        }

        @Override
        ClassMetadata getClassMetadata() {
            source.metadata
        }

        @Override
        AnnotationMetadata getAnnotationMetadata() {
            source.metadata
        }
    }

    /**
     * Condition evaluated in {@code REGISTER_BEAN} phase that always returns {@code false}, so a
     * placeholder configuration records its importer in Spring's {@code ImportRegistry} during
     * {@code PARSE_CONFIGURATION} without ever registering a bean definition into the registry.
     */
    @CompileStatic
    static class NeverRegisterPlaceholderCondition implements ConfigurationCondition {

        @Override
        ConfigurationCondition.ConfigurationPhase getConfigurationPhase() {
            ConfigurationCondition.ConfigurationPhase.REGISTER_BEAN
        }

        @Override
        boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            false
        }
    }

    @CompileStatic
    private static final class PlaceholderConfigurationMetadataReader implements MetadataReader {

        private final String className
        private final ClassLoader classLoader
        private final PlaceholderConfigurationMetadata metadata

        PlaceholderConfigurationMetadataReader(String className, ClassLoader classLoader) {
            this.className = className
            this.classLoader = classLoader
            this.metadata = new PlaceholderConfigurationMetadata(className)
        }

        @Override
        Resource getResource() {
            new ClassPathResource(
                    ClassUtils.convertClassNameToResourcePath(className) + ClassUtils.CLASS_FILE_SUFFIX,
                    classLoader
            )
        }

        @Override
        ClassMetadata getClassMetadata() {
            metadata
        }

        @Override
        AnnotationMetadata getAnnotationMetadata() {
            metadata
        }
    }

    /**
     * Placeholder metadata served for a deferred test configuration class during Phase 1 or an
     * already-parsed configuration class in a later phase: lets Spring record its real importer in
     * {@code ImportRegistry} during {@code PARSE_CONFIGURATION} without executing {@code @Bean}s or
     * {@code @Import}s, and skips bean registration during {@code REGISTER_BEAN} via
     * {@link NeverRegisterPlaceholderCondition} so no placeholder bean ever becomes visible to
     * {@code @ConditionalOnMissingBean} or overwrites an existing definition.
     */
    @CompileStatic
    private static final class PlaceholderConfigurationMetadata implements AnnotationMetadata {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]
        private static final Set<String> CONDITIONAL_TYPES = Collections.singleton(Conditional.name)
        private static final MergedAnnotations EMPTY_ANNOTATIONS =
                MergedAnnotations.of(Collections.<MergedAnnotation<?>>emptyList())
        private static final Map<String, Object> CONDITIONAL_CLASS_ATTRIBUTES =
                Collections.<String, Object>singletonMap('value', [NeverRegisterPlaceholderCondition] as Class<?>[])
        private static final Map<String, Object> CONDITIONAL_STRING_ATTRIBUTES =
                Collections.<String, Object>singletonMap('value', [NeverRegisterPlaceholderCondition.name] as String[])
        private static final MultiValueMap<String, Object> CONDITIONAL_ALL_STRING_ATTRIBUTES = {
            MultiValueMap<String, Object> map = new LinkedMultiValueMap<>()
            map.add('value', [NeverRegisterPlaceholderCondition.name] as String[])
            map
        }()
        private static final MultiValueMap<String, Object> CONDITIONAL_ALL_CLASS_ATTRIBUTES = {
            MultiValueMap<String, Object> map = new LinkedMultiValueMap<>()
            map.add('value', [NeverRegisterPlaceholderCondition] as Class<?>[])
            map
        }()
        private final String className

        PlaceholderConfigurationMetadata(String className) {
            this.className = className
        }

        @Override String getClassName() { className }
        @Override boolean isInterface() { false }
        @Override boolean isAnnotation() { false }
        @Override boolean isAbstract() { false }
        @Override boolean isConcrete() { true }
        @Override boolean isFinal() { false }
        @Override boolean isIndependent() { true }
        @Override boolean hasEnclosingClass() { false }
        @Override String getEnclosingClassName() { null }
        @Override boolean hasSuperClass() { false }
        @Override String getSuperClassName() { null }
        @Override String[] getInterfaceNames() { EMPTY_STRING_ARRAY }
        @Override String[] getMemberClassNames() { EMPTY_STRING_ARRAY }
        @Override MergedAnnotations getAnnotations() { EMPTY_ANNOTATIONS }
        @Override Set<String> getAnnotationTypes() { CONDITIONAL_TYPES }
        @Override Set<String> getMetaAnnotationTypes(String annotationName) { Collections.<String>emptySet() }
        @Override boolean hasAnnotation(String annotationName) { annotationName == Conditional.name }
        @Override boolean hasMetaAnnotation(String metaAnnotationName) { false }
        @Override boolean isAnnotated(String annotationName) { annotationName == Conditional.name }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName) {
            getAnnotationAttributes(annotationName, false)
        }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            if (annotationName == Conditional.name) {
                return classValuesAsString ? CONDITIONAL_STRING_ATTRIBUTES : CONDITIONAL_CLASS_ATTRIBUTES
            }
            null
        }

        @Override
        MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName) {
            getAllAnnotationAttributes(annotationName, false)
        }

        @Override
        MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            if (annotationName == Conditional.name) {
                return classValuesAsString ? CONDITIONAL_ALL_STRING_ATTRIBUTES : CONDITIONAL_ALL_CLASS_ATTRIBUTES
            }
            null
        }

        @Override boolean hasAnnotatedMethods(String annotationName) { false }
        @Override Set<MethodMetadata> getAnnotatedMethods(String annotationName) { Collections.<MethodMetadata>emptySet() }
        @Override Set<MethodMetadata> getDeclaredMethods() { Collections.<MethodMetadata>emptySet() }
    }

    /**
     * Wraps reflection-based {@link AnnotationMetadata} without implementing
     * {@link StandardAnnotationMetadata}, so in-memory compiled classes still resolve their
     * transitive {@code @Import} targets through {@link ImportSourceMetadataReaderFactory}.
     */
    @CompileStatic
    private static final class NonStandardAnnotationMetadataReader implements MetadataReader {

        private final Class<?> type
        private final AnnotationMetadata metadata

        NonStandardAnnotationMetadataReader(Class<?> type) {
            this.type = type
            this.metadata = new NonStandardAnnotationMetadata(AnnotationMetadata.introspect(type))
        }

        @Override
        Resource getResource() {
            new ClassPathResource(
                    ClassUtils.convertClassNameToResourcePath(type.name) + ClassUtils.CLASS_FILE_SUFFIX,
                    type.classLoader
            )
        }

        @Override
        ClassMetadata getClassMetadata() {
            metadata
        }

        @Override
        AnnotationMetadata getAnnotationMetadata() {
            metadata
        }
    }

    @CompileStatic
    private static final class NonStandardAnnotationMetadata implements AnnotationMetadata {

        private final AnnotationMetadata delegate

        NonStandardAnnotationMetadata(AnnotationMetadata delegate) {
            this.delegate = delegate
        }

        @Override String getClassName() { delegate.className }
        @Override boolean isInterface() { delegate.interface }
        @Override boolean isAnnotation() { delegate.annotation }
        @Override boolean isAbstract() { delegate.abstract }
        @Override boolean isConcrete() { delegate.concrete }
        @Override boolean isFinal() { delegate.final }
        @Override boolean isIndependent() { delegate.independent }
        @Override boolean hasEnclosingClass() { delegate.hasEnclosingClass() }
        @Override String getEnclosingClassName() { delegate.enclosingClassName }
        @Override boolean hasSuperClass() { delegate.hasSuperClass() }
        @Override String getSuperClassName() { delegate.superClassName }
        @Override String[] getInterfaceNames() { delegate.interfaceNames }
        @Override String[] getMemberClassNames() { delegate.memberClassNames }
        @Override MergedAnnotations getAnnotations() { delegate.annotations }
        @Override Set<String> getAnnotationTypes() { delegate.annotationTypes }
        @Override Set<String> getMetaAnnotationTypes(String annotationName) { delegate.getMetaAnnotationTypes(annotationName) }
        @Override boolean hasAnnotation(String annotationName) { delegate.hasAnnotation(annotationName) }
        @Override boolean hasMetaAnnotation(String metaAnnotationName) { delegate.hasMetaAnnotation(metaAnnotationName) }
        @Override boolean isAnnotated(String annotationName) { delegate.isAnnotated(annotationName) }
        @Override Map<String, Object> getAnnotationAttributes(String annotationName) { delegate.getAnnotationAttributes(annotationName) }
        @Override Map<String, Object> getAnnotationAttributes(String annotationName, boolean classValuesAsString) { delegate.getAnnotationAttributes(annotationName, classValuesAsString) }
        @Override MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName) { delegate.getAllAnnotationAttributes(annotationName) }
        @Override MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName, boolean classValuesAsString) { delegate.getAllAnnotationAttributes(annotationName, classValuesAsString) }
        @Override boolean hasAnnotatedMethods(String annotationName) { delegate.hasAnnotatedMethods(annotationName) }
        @Override Set<MethodMetadata> getAnnotatedMethods(String annotationName) { delegate.getAnnotatedMethods(annotationName) }
        @Override Set<MethodMetadata> getDeclaredMethods() { delegate.declaredMethods }
    }

    private static boolean isConfigurationClassRegistered(BeanDefinitionRegistry registry, Class<?> configurationClass) {
        registry.beanDefinitionNames.any { String existingName ->
            BeanDefinition existing = registry.getBeanDefinition(existingName)
            existing.factoryMethodName == null && existing.beanClassName == configurationClass.name
        }
    }

    private static boolean isNestedComponentOfConfiguration(BeanDefinition definition,
                                                            BeanDefinitionRegistry registry) {
        if (!(definition instanceof AnnotatedBeanDefinition)) {
            return false
        }
        AnnotatedBeanDefinition annotated = (AnnotatedBeanDefinition) definition
        if (annotated.factoryMethodMetadata != null) {
            return false
        }
        AnnotationMetadata metadata = annotated.metadata
        if (!metadata.hasEnclosingClass() || !metadata.isAnnotated(Component.name)) {
            return false
        }
        String enclosingClassName = metadata.enclosingClassName
        for (String existingName : registry.beanDefinitionNames) {
            BeanDefinition existing = registry.getBeanDefinition(existingName)
            if (existing.beanClassName == enclosingClassName &&
                    existing instanceof AnnotatedBeanDefinition &&
                    ((AnnotatedBeanDefinition) existing).metadata.isAnnotated(Configuration.name)) {
                return true
            }
        }
        false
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

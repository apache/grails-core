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
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.servlet.ServletContext

import org.springframework.asm.AnnotationVisitor
import org.springframework.asm.ClassReader
import org.springframework.asm.ClassVisitor
import org.springframework.asm.SpringAsmInfo
import org.springframework.beans.BeanInstantiationException
import org.springframework.beans.BeanUtils
import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.BeanClassLoaderAware
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.parsing.ProblemReporter
import org.springframework.beans.factory.parsing.SourceExtractor
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanNameGenerator
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.EnvironmentAware
import org.springframework.context.ResourceLoaderAware
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.context.annotation.ConfigurationCondition
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.support.ConversionServiceFactoryBean
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.Ordered
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.MergedAnnotation
import org.springframework.core.annotation.MergedAnnotations
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy
import org.springframework.core.annotation.Order
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import org.springframework.core.io.ResourceLoader
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.core.type.AnnotationMetadata
import org.springframework.core.type.ClassMetadata
import org.springframework.core.type.MethodMetadata
import org.springframework.core.type.classreading.CachingMetadataReaderFactory
import org.springframework.core.type.classreading.MetadataReader
import org.springframework.core.type.classreading.MetadataReaderFactory
import org.springframework.stereotype.Component
import org.springframework.util.ClassUtils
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
    private static final String PHASE_GROWTH_PAD_HOLDER_BEAN_NAME = GrailsApplicationBuilder.name + '.phaseGrowthPadHolder'
    private static final String PHASE_PAD_STATE_ATTRIBUTE = GrailsApplicationBuilder.name + '.phasePadState'
    private static final String SYNTHETIC_PAD_BEAN_NAME_PREFIX = GrailsApplicationBuilder.name + '.syntheticPad#'
    private static final String IMPORT_REGISTRY_BEAN_NAME = ConfigurationClassPostProcessor.name + '.importRegistry'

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

    /** Import sources active during the current Phase 1 pass (initial or fallback). */
    private List<ImportSource> activeImportSources = []

    /** Callback classes (ImportSelector, ImportBeanDefinitionRegistrar, BeanRegistrar) already applied. */
    private Set<Class<?>> appliedCallbacks = new LinkedHashSet<>()

    /** Distinct non-empty composed metadata chains already applied per callback class. */
    private Map<Class<?>, Set<List<Annotation>>> appliedCallbackMetadata = [:]

    /** Callback classes tentatively imported by a source whose conditions can still skip it at REGISTER_BEAN. */
    private Set<Class<?>> tentativeRegisterBeanCallbacks = new LinkedHashSet<>()

    /** Fallback import sources queued when an earlier conditional source may be skipped at REGISTER_BEAN. */
    private List<ImportSource> pendingFallbackSources = []

    /** Sequence counter for synthetic fallback holders and count-growth padding definitions. */
    private int syntheticSequence = 0

    /** Test configuration classes deferred until Phase 2 (after Phase 1 test imports finish). */
    private List<Class<?>> deferredConfigurationClasses = []

    /** Non-callback test configuration class names stubbed during Phase 1 so their bodies run once in Phase 2. */
    private Set<String> deferredStubClassNames = new LinkedHashSet<>()

    /** Active {@link DefaultListableBeanFactory} for the context currently being built. */
    private DefaultListableBeanFactory currentBeanFactory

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
        // The test's own configuration first, as an application's comes before auto-configuration:
        // parsed ahead of them, its beans are what an auto-configuration's @ConditionalOnMissingBean sees.
        // What it imports comes first of all, in its own pass ahead of the test's nested configuration
        // classes (including @Order-annotated ones and any DeferredImportSelectors), through Spring's
        // import handling with each declaring type's real AnnotationMetadata.
        importSources = importSourcesOf(testClass, this)
        activeImportSources = []
        currentBeanFactory = beanFactory
        appliedCallbacks.clear()
        appliedCallbackMetadata.clear()
        tentativeRegisterBeanCallbacks.clear()
        pendingFallbackSources.clear()
        syntheticSequence = 0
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

    private void suppressConditionsForConfirmedFallbacks() {
        for (ImportSource source : activeImportSources) {
            source.metadata.suppressConditionForRegisterBeanIfConfirmed()
        }
    }

    private void clearConditionSuppressionForActiveSources() {
        for (ImportSource source : activeImportSources) {
            source.metadata.clearConditionSuppression()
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
     *   <li>Phase 1: the test hierarchy's {@code @Import} sources (plus any fallback passes when a
     *       {@code REGISTER_BEAN}-conditional source is skipped), with non-callback test configuration
     *       classes stubbed so their bodies wait for Phase 2 while Spring's own {@code ImportRegistry}
     *       records their exact surviving importer.</li>
     *   <li>Phase 2: the test's own {@code configurationClasses}, parsed with full real metadata so
     *       their {@code @Bean} methods override imported definitions regardless of {@code @Order}.</li>
     *   <li>Phase 3: marks all test-contributed definitions as {@link #DECLARED_BY_TEST}, then parses
     *       the framework and included-plugin auto-configurations.</li>
     * </ol>
     * Finally installs a composite {@code ImportRegistry} combining all phases (last phase wins) so
     * Spring's own {@code ImportAwareBeanPostProcessor} delivers {@code ImportAware} metadata once and
     * after {@code ApplicationContextAwareProcessor}.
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
            Environment effectiveEnvironment = phaseEnvironment ?: new StandardEnvironment()
            DefaultListableBeanFactory beanFactory = registry instanceof DefaultListableBeanFactory ?
                    (DefaultListableBeanFactory) registry : null
            List<Object> harvestedImportRegistries = []

            try {
                // Phase 1: Test @Import sources (and any fallback passes for skipped conditional sources)
                if (!builder.importSources.isEmpty()) {
                    testMetadataReaderFactory.deferTestConfigurations = true
                    runImportSourcesPass(registry, builder.importSources, TEST_IMPORTS_BEAN_NAME + '#',
                            harvestedImportRegistries)
                    while (!builder.pendingFallbackSources.isEmpty()) {
                        List<ImportSource> fallbacks = new ArrayList<>(builder.pendingFallbackSources)
                        builder.pendingFallbackSources.clear()
                        builder.tentativeRegisterBeanCallbacks.clear()
                        for (ImportSource fallback : fallbacks) {
                            testMetadataReaderFactory.putSource(fallback)
                        }
                        String prefix = "${TEST_IMPORTS_BEAN_NAME}#fallback#${++builder.syntheticSequence}#"
                        runImportSourcesPass(registry, fallbacks, prefix, harvestedImportRegistries)
                    }
                    testMetadataReaderFactory.deferTestConfigurations = false
                    testMetadataReaderFactory.clearSources()
                    removeDeferredTestConfigurationDefinitions(registry)
                }

                // Phase 2: Test's own configurationClasses (nested @Configuration, BeansConfiguration, etc.)
                if (!builder.deferredConfigurationClasses.isEmpty()) {
                    AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, effectiveEnvironment)
                    boolean registeredAny = false
                    for (Class<?> configurationClass : builder.deferredConfigurationClasses) {
                        if (!isConfigurationClassRegistered(registry, configurationClass)) {
                            reader.register(configurationClass)
                            registeredAny = true
                        }
                    }
                    if (registeredAny) {
                        runConfigurationPhase(registry, harvestedImportRegistries)
                    }
                }

                // Phase 3: Finalize DECLARED_BY_TEST, then parse framework and included-plugin auto-configurations
                finalizeTestDefinitions(registry)
                if (!builder.deferredAutoConfigurations.isEmpty()) {
                    AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, effectiveEnvironment)
                    boolean registeredAny = false
                    for (Class<?> autoConfiguration : builder.deferredAutoConfigurations) {
                        if (!isConfigurationClassRegistered(registry, autoConfiguration)) {
                            reader.register(autoConfiguration)
                            registeredAny = true
                        }
                    }
                    if (registeredAny) {
                        runConfigurationPhase(registry, harvestedImportRegistries)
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
                testMetadataReaderFactory.clearCache()
            }
        }

        private void runImportSourcesPass(BeanDefinitionRegistry registry,
                                          List<ImportSource> sources,
                                          String beanNamePrefix,
                                          List<Object> harvestedImportRegistries) {
            builder.activeImportSources = sources
            List<String> holderNames = []
            try {
                sources.eachWithIndex { ImportSource source, int index ->
                    String beanName = beanNamePrefix + index
                    AnnotatedGenericBeanDefinition holder = new AnnotatedGenericBeanDefinition(source.metadata)
                    configureSyntheticHolder(holder)
                    holderNames.add(beanName)
                    registry.registerBeanDefinition(beanName, holder)
                }
                runConfigurationPhase(registry, harvestedImportRegistries)
            } finally {
                builder.clearConditionSuppressionForActiveSources()
                for (String holderName : holderNames) {
                    if (registry.containsBeanDefinition(holderName)) {
                        registry.removeBeanDefinition(holderName)
                    }
                }
                builder.activeImportSources = []
            }
        }

        private void runConfigurationPhase(BeanDefinitionRegistry registry,
                                           List<Object> harvestedImportRegistries) {
            DefaultListableBeanFactory beanFactory = registry instanceof DefaultListableBeanFactory ?
                    (DefaultListableBeanFactory) registry : null
            Map<String, BeanDefinition> beforePhase = snapshotDefinitions(registry)
            AnnotatedGenericBeanDefinition padHolder = new AnnotatedGenericBeanDefinition(PhaseGrowthPadHolder)
            configureSyntheticHolder(padHolder)
            PhasePadState padState = new PhasePadState(beforePhase, builder)
            padHolder.setAttribute(PHASE_PAD_STATE_ATTRIBUTE, padState)
            registry.registerBeanDefinition(PHASE_GROWTH_PAD_HOLDER_BEAN_NAME, padHolder)
            padState.initialCount = registry.beanDefinitionCount
            try {
                if (beanFactory != null && beanFactory.containsSingleton(IMPORT_REGISTRY_BEAN_NAME)) {
                    beanFactory.destroySingleton(IMPORT_REGISTRY_BEAN_NAME)
                }
                ConfigurationClassPostProcessor phaseProcessor = createPhaseProcessor()
                phaseProcessor.processConfigBeanDefinitions(registry)
                if (beanFactory != null && beanFactory.containsSingleton(IMPORT_REGISTRY_BEAN_NAME)) {
                    harvestedImportRegistries.add(beanFactory.getSingleton(IMPORT_REGISTRY_BEAN_NAME))
                    beanFactory.destroySingleton(IMPORT_REGISTRY_BEAN_NAME)
                }
            } finally {
                if (registry.containsBeanDefinition(PHASE_GROWTH_PAD_HOLDER_BEAN_NAME)) {
                    registry.removeBeanDefinition(PHASE_GROWTH_PAD_HOLDER_BEAN_NAME)
                }
                removeBeanDefinitionsByClassName(registry, PhaseGrowthPadTail.name)
                for (String padName : padState.padBeanNames) {
                    if (registry.containsBeanDefinition(padName)) {
                        registry.removeBeanDefinition(padName)
                    }
                }
            }
        }

        private ConfigurationClassPostProcessor createPhaseProcessor() {
            ConfigurationClassPostProcessor delegate = new ConfigurationClassPostProcessor()
            if (phaseEnvironment != null) {
                delegate.environment = phaseEnvironment
            }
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

        private void removeDeferredTestConfigurationDefinitions(BeanDefinitionRegistry registry) {
            if (builder.deferredConfigurationClasses.isEmpty()) {
                return
            }
            Set<String> deferredNames = builder.deferredConfigurationClasses*.name as Set<String>
            Set<String> removedConfigBeans = new LinkedHashSet<>()
            for (String name : registry.beanDefinitionNames) {
                BeanDefinition definition = registry.getBeanDefinition(name)
                if (builder.preTestConfigurationDefinitions[name].is(definition)) {
                    continue
                }
                if (definition.factoryMethodName == null && deferredNames.contains(definition.beanClassName)) {
                    removedConfigBeans.add(name)
                }
            }
            if (removedConfigBeans.isEmpty()) {
                return
            }
            List<String> beanMethodDefinitionsToRemove = []
            for (String name : registry.beanDefinitionNames) {
                if (removedConfigBeans.contains(name)) {
                    continue
                }
                BeanDefinition definition = registry.getBeanDefinition(name)
                if (builder.preTestConfigurationDefinitions[name].is(definition)) {
                    continue
                }
                if (definition.factoryMethodName != null && (
                        removedConfigBeans.contains(definition.factoryBeanName) ||
                        deferredNames.contains(definition.beanClassName) ||
                        (definition instanceof AnnotatedBeanDefinition &&
                                ((AnnotatedBeanDefinition) definition).factoryMethodMetadata != null &&
                                deferredNames.contains(((AnnotatedBeanDefinition) definition).factoryMethodMetadata.declaringClassName)))) {
                    beanMethodDefinitionsToRemove.add(name)
                }
            }
            for (String name : beanMethodDefinitionsToRemove) {
                registry.removeBeanDefinition(name)
            }
            for (String name : removedConfigBeans) {
                registry.removeBeanDefinition(name)
            }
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
                null
            } as InvocationHandler
            Proxy.newProxyInstance(importRegistryType.classLoader, [importRegistryType] as Class<?>[], handler)
        }
    }

    @CompileStatic
    private static final class PhasePadState {

        final Map<String, BeanDefinition> beforePhase
        final GrailsApplicationBuilder builder
        int initialCount
        final List<String> padBeanNames = []

        PhasePadState(Map<String, BeanDefinition> beforePhase, GrailsApplicationBuilder builder) {
            this.beforePhase = beforePhase
            this.builder = builder
        }
    }

    /**
     * Runs dead last in each {@link ConfigurationClassPostProcessor} pass via a lowest-precedence
     * {@link DeferredImportSelector} so that if skipped {@code REGISTER_BEAN} sources shrank the bean
     * definition count in the same pass new definitions were added, the count is padded above the
     * pass's starting count and Spring's own {@code do-while} loop scans every new candidate.
     */
    @Configuration(proxyBeanMethods = false)
    @Order(Ordered.LOWEST_PRECEDENCE)
    @Import(PhaseGrowthPadDeferredSelector)
    static class PhaseGrowthPadHolder {
    }

    @CompileStatic
    static class PhaseGrowthPadDeferredSelector implements DeferredImportSelector, Ordered, BeanFactoryAware {

        private BeanFactory beanFactory

        @Override
        void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = beanFactory
        }

        @Override
        int getOrder() {
            Ordered.LOWEST_PRECEDENCE
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            if (beanFactory instanceof ConfigurableListableBeanFactory &&
                    ((ConfigurableListableBeanFactory) beanFactory).containsBeanDefinition(PHASE_GROWTH_PAD_HOLDER_BEAN_NAME)) {
                PhasePadState padState = (PhasePadState) ((ConfigurableListableBeanFactory) beanFactory)
                        .getBeanDefinition(PHASE_GROWTH_PAD_HOLDER_BEAN_NAME)
                        .getAttribute(PHASE_PAD_STATE_ATTRIBUTE)
                padState?.builder?.suppressConditionsForConfirmedFallbacks()
            }
            [PhaseGrowthPadTail.name] as String[]
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(PhaseGrowthPadRegistrar)
    static class PhaseGrowthPadTail {
    }

    @CompileStatic
    static class PhaseGrowthPadRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            removeBeanDefinitionsByClassName(registry, PhaseGrowthPadTail.name)
            if (!registry.containsBeanDefinition(PHASE_GROWTH_PAD_HOLDER_BEAN_NAME)) {
                return
            }
            PhasePadState padState = (PhasePadState) registry.getBeanDefinition(PHASE_GROWTH_PAD_HOLDER_BEAN_NAME)
                    .getAttribute(PHASE_PAD_STATE_ATTRIBUTE)
            if (padState == null) {
                return
            }
            boolean anyChanged = registry.beanDefinitionNames.any { String name ->
                name != PHASE_GROWTH_PAD_HOLDER_BEAN_NAME &&
                        !padState.beforePhase[name].is(registry.getBeanDefinition(name))
            }
            if (anyChanged) {
                while (registry.beanDefinitionCount <= padState.initialCount) {
                    String padName = SYNTHETIC_PAD_BEAN_NAME_PREFIX + (++padState.builder.syntheticSequence)
                    GenericBeanDefinition pad = new GenericBeanDefinition()
                    pad.setAbstract(true)
                    pad.autowireCandidate = false
                    pad.defaultCandidate = false
                    pad.role = BeanDefinition.ROLE_INFRASTRUCTURE
                    padState.padBeanNames.add(padName)
                    registry.registerBeanDefinition(padName, pad)
                }
            }
        }
    }

    private static void removeBeanDefinitionsByClassName(BeanDefinitionRegistry registry, String className) {
        List<String> matches = []
        for (String name : registry.beanDefinitionNames) {
            BeanDefinition existing = registry.getBeanDefinition(name)
            if (existing.factoryMethodName == null && existing.beanClassName == className) {
                matches.add(name)
            }
        }
        for (String name : matches) {
            if (registry.containsBeanDefinition(name)) {
                registry.removeBeanDefinition(name)
            }
        }
    }

    /**
     * One declaring type (a test class, a superclass or a trait) together with the {@link AnnotationMetadata}
     * Spring parses it through.
     */
    @CompileStatic
    private static final class ImportSource {

        final Class<?> declaringType
        final ImportSourceAnnotationMetadata metadata

        ImportSource(Class<?> declaringType, GrailsApplicationBuilder builder,
                     List<PendingImportEntry> fallbackEntries = null) {
            this.declaringType = declaringType
            this.metadata = new ImportSourceAnnotationMetadata(
                    declaringType, AnnotationMetadata.introspect(declaringType), builder, fallbackEntries)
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
                        ImportSourcePreRegisterRegistrar.name,
                        ImportSourceSelector.name,
                        ImportSourceMetadataGuardSelector.name,
                        ImportSourcePostRegisterRegistrar.name
                ] as String[])

        private final Class<?> declaringType
        private final AnnotationMetadata delegate
        private final GrailsApplicationBuilder builder
        final boolean deferDeduplication
        final List<PendingImportEntry> fallbackEntries
        final List<CallbackClaim> tentativeClaims = []
        final List<PendingImportEntry> pendingFallbacks = []
        final Deque<PendingRegistrar> deferredImportBeanDefinitionRegistrars = new ArrayDeque<>()
        final Deque<PendingRegistrar> deferredBeanRegistrars = new ArrayDeque<>()
        private boolean collecting = true
        private boolean exposeFullMetadata = false
        private boolean suppressConditionEvaluation

        ImportSourceAnnotationMetadata(Class<?> declaringType, AnnotationMetadata delegate,
                                       GrailsApplicationBuilder builder,
                                       List<PendingImportEntry> fallbackEntries) {
            this.declaringType = declaringType
            this.delegate = delegate
            this.builder = builder
            // A fallback source has already survived PARSE_CONFIGURATION and REGISTER_BEAN condition
            // evaluation in an earlier pass, so it neither defers deduplication nor re-evaluates its
            // conditions against beans it already registered in the earlier pass.
            this.deferDeduplication = fallbackEntries == null && canBeSkippedAtRegisterBean(declaringType)
            this.fallbackEntries = fallbackEntries
            this.suppressConditionEvaluation = fallbackEntries != null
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
            this.suppressConditionEvaluation = false
        }

        void guardAfterImportCallbacks() {
            this.exposeFullMetadata = false
        }

        void restoreFullMetadata() {
            this.collecting = false
            this.exposeFullMetadata = true
            this.suppressConditionEvaluation = false
        }

        void suppressConditionForRegisterBeanIfConfirmed() {
            if (fallbackEntries != null) {
                this.suppressConditionEvaluation = true
            }
        }

        void clearConditionSuppression() {
            this.suppressConditionEvaluation = false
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
            if (suppressConditionEvaluation && annotationName == Conditional.name) {
                return false
            }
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
     * Runs first among an import source's {@code ImportBeanDefinitionRegistrar}s right after Spring's
     * {@code REGISTER_BEAN} condition check, restoring full {@code @Conditional} visibility on confirmed
     * fallback sources before any user registrar or {@code ImportAware} callback executes.
     */
    @CompileStatic
    static class ImportSourcePreRegisterRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            if (importingClassMetadata instanceof ImportSourceAnnotationMetadata) {
                ((ImportSourceAnnotationMetadata) importingClassMetadata).clearConditionSuppression()
            }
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
            sourceMetadata.pendingFallbacks.clear()
            sourceMetadata.deferredImportBeanDefinitionRegistrars.clear()
            sourceMetadata.deferredBeanRegistrars.clear()
            GrailsApplicationBuilder builder = sourceMetadata.builder
            boolean deferDeduplication = sourceMetadata.deferDeduplication
            List<PendingImportEntry> entries = sourceMetadata.fallbackEntries != null ?
                    sourceMetadata.fallbackEntries :
                    collectImportEntries(sourceMetadata.declaringType)
            Set<Class<?>> seenInSource = new LinkedHashSet<>()
            List<String> selected = []
            for (int i = 0; i < entries.size(); i++) {
                PendingImportEntry entry = entries[i]
                Class<?> imported = entry.imported
                if (!seenInSource.add(imported)) {
                    continue
                }
                // Follow Spring's ConfigurationClassParser.processImports dispatch precedence:
                // ImportSelector -> BeanRegistrar -> ImportBeanDefinitionRegistrar -> Configuration
                if (ImportSelector.isAssignableFrom(imported)) {
                    List<Annotation> effectiveMetadata = entry.effectiveMetadata
                    if (!builder.wouldApplyCallback(imported, effectiveMetadata)) {
                        continue
                    }
                    if (builder.tentativeRegisterBeanCallbacks.contains(imported)) {
                        if (DeferredImportSelector.isAssignableFrom(imported)) {
                            sourceMetadata.pendingFallbacks.add(entry)
                        } else {
                            for (int j = i; j < entries.size(); j++) {
                                PendingImportEntry remaining = entries[j]
                                if (j == i || !seenInSource.contains(remaining.imported)) {
                                    sourceMetadata.pendingFallbacks.add(remaining)
                                }
                            }
                            break
                        }
                    } else if (deferDeduplication) {
                        sourceMetadata.tentativeClaims.add(new CallbackClaim(imported, effectiveMetadata))
                        builder.tentativeRegisterBeanCallbacks.add(imported)
                        selected.add(imported.name)
                    } else if (builder.shouldApplyCallback(imported, effectiveMetadata)) {
                        selected.add(imported.name)
                    }
                } else if (BeanRegistrar.isAssignableFrom(imported)) {
                    List<Annotation> effectiveMetadata = entry.effectiveMetadata
                    if (!builder.wouldApplyCallback(imported, effectiveMetadata)) {
                        continue
                    }
                    if (builder.tentativeRegisterBeanCallbacks.contains(imported)) {
                        sourceMetadata.deferredBeanRegistrars.addLast(
                                new PendingRegistrar(imported, new DeferredCallbackGate(imported, effectiveMetadata)))
                        selected.add(ImportSourceBeanRegistrarDelegate.name)
                    } else if (deferDeduplication) {
                        sourceMetadata.tentativeClaims.add(new CallbackClaim(imported, effectiveMetadata))
                        builder.tentativeRegisterBeanCallbacks.add(imported)
                        selected.add(imported.name)
                    } else if (builder.shouldApplyCallback(imported, effectiveMetadata)) {
                        selected.add(imported.name)
                    }
                } else if (ImportBeanDefinitionRegistrar.isAssignableFrom(imported)) {
                    List<Annotation> effectiveMetadata = entry.effectiveMetadata
                    if (!builder.wouldApplyCallback(imported, effectiveMetadata)) {
                        continue
                    }
                    if (builder.tentativeRegisterBeanCallbacks.contains(imported)) {
                        sourceMetadata.deferredImportBeanDefinitionRegistrars.addLast(
                                new PendingRegistrar(imported, new DeferredCallbackGate(imported, effectiveMetadata)))
                        selected.add(ImportSourceImportBeanDefinitionRegistrarDelegate.name)
                    } else if (deferDeduplication) {
                        sourceMetadata.tentativeClaims.add(new CallbackClaim(imported, effectiveMetadata))
                        builder.tentativeRegisterBeanCallbacks.add(imported)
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

    @CompileStatic
    private static final class DeferredCallbackGate {

        final Class<?> callbackClass
        final List<Annotation> effectiveMetadata
        private Boolean allowed

        DeferredCallbackGate(Class<?> callbackClass, List<Annotation> effectiveMetadata) {
            this.callbackClass = callbackClass
            this.effectiveMetadata = effectiveMetadata
        }

        boolean shouldRun(GrailsApplicationBuilder builder) {
            if (allowed == null) {
                allowed = builder.shouldApplyCallback(callbackClass, effectiveMetadata)
            }
            allowed
        }
    }

    @CompileStatic
    private static final class PendingRegistrar {

        final Class<?> registrarClass
        final DeferredCallbackGate gate

        PendingRegistrar(Class<?> registrarClass, DeferredCallbackGate gate) {
            this.registrarClass = registrarClass
            this.gate = gate
        }
    }

    /**
     * Runs at {@code REGISTER_BEAN} time only if its originating import source survived condition
     * evaluation: commits that source's tentative callback claims and enqueues any fallback imports
     * whose earlier tentative source was skipped.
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
            if (!sourceMetadata.pendingFallbacks.isEmpty()) {
                List<PendingImportEntry> remaining = []
                for (PendingImportEntry entry : sourceMetadata.pendingFallbacks) {
                    if (!isImportCallbackClass(entry.imported) ||
                            builder.wouldApplyCallback(entry.imported, entry.effectiveMetadata)) {
                        remaining.add(entry)
                    }
                }
                if (!remaining.isEmpty()) {
                    builder.pendingFallbackSources.add(
                            new ImportSource(sourceMetadata.declaringType, builder, remaining))
                }
            }
        }
    }

    /**
     * Deduplicates and runs an {@code ImportBeanDefinitionRegistrar} at {@code REGISTER_BEAN} time
     * only when an earlier conditional source tentatively claimed the same callback. Runs in
     * Spring's {@code ImportBeanDefinitionRegistrar} phase and mirrors Spring's
     * {@code ParserStrategyUtils} instantiation and {@code Aware} callback order.
     */
    @CompileStatic
    static class ImportSourceImportBeanDefinitionRegistrarDelegate implements ImportBeanDefinitionRegistrar,
            BeanClassLoaderAware, BeanFactoryAware, EnvironmentAware, ResourceLoaderAware {

        private ClassLoader beanClassLoader
        private BeanFactory beanFactory
        private Environment environment
        private ResourceLoader resourceLoader

        @Override
        void setBeanClassLoader(ClassLoader classLoader) {
            this.beanClassLoader = classLoader
        }

        @Override
        void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = beanFactory
        }

        @Override
        void setEnvironment(Environment environment) {
            this.environment = environment
        }

        @Override
        void setResourceLoader(ResourceLoader resourceLoader) {
            this.resourceLoader = resourceLoader
        }

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry,
                                     BeanNameGenerator importBeanNameGenerator) {
            if (!(importingClassMetadata instanceof ImportSourceAnnotationMetadata)) {
                return
            }
            ImportSourceAnnotationMetadata sourceMetadata = (ImportSourceAnnotationMetadata) importingClassMetadata
            PendingRegistrar pending = sourceMetadata.deferredImportBeanDefinitionRegistrars.pollFirst()
            if (pending == null || !pending.gate.shouldRun(sourceMetadata.builder)) {
                return
            }
            ImportBeanDefinitionRegistrar instance = (ImportBeanDefinitionRegistrar) instantiateParserStrategy(
                    pending.registrarClass, environment, resourceLoader, registry, beanFactory, beanClassLoader)
            instance.registerBeanDefinitions(importingClassMetadata, registry, importBeanNameGenerator)
        }
    }

    /**
     * Deduplicates and runs a {@code BeanRegistrar} at {@code REGISTER_BEAN} time only when an
     * earlier conditional source tentatively claimed the same callback. Runs in Spring's
     * {@code BeanRegistrar} phase (after {@code ImportBeanDefinitionRegistrar}s) and mirrors
     * Spring's {@code BeanUtils.instantiateClass} plus {@code ImportAware} handling.
     */
    @CompileStatic
    static class ImportSourceBeanRegistrarDelegate implements BeanRegistrar, ImportAware {

        private AnnotationMetadata importMetadata

        @Override
        void setImportMetadata(AnnotationMetadata importMetadata) {
            this.importMetadata = importMetadata
        }

        @Override
        void register(BeanRegistry beanRegistry, Environment env) {
            if (!(importMetadata instanceof ImportSourceAnnotationMetadata)) {
                return
            }
            ImportSourceAnnotationMetadata sourceMetadata = (ImportSourceAnnotationMetadata) importMetadata
            PendingRegistrar pending = sourceMetadata.deferredBeanRegistrars.pollFirst()
            if (pending == null || !pending.gate.shouldRun(sourceMetadata.builder)) {
                return
            }
            BeanRegistrar instance = (BeanRegistrar) BeanUtils.instantiateClass(pending.registrarClass)
            if (instance instanceof ImportAware) {
                ((ImportAware) instance).setImportMetadata(importMetadata)
            }
            DefaultListableBeanFactory factory = sourceMetadata.builder.currentBeanFactory
            if (factory != null) {
                new BeanRegistryAdapter(
                        factory,
                        factory,
                        env,
                        (Class<? extends BeanRegistrar>) pending.registrarClass
                ).register(instance)
            } else {
                instance.register(beanRegistry, env)
            }
        }
    }

    /**
     * Mirrors Spring's package-private {@code ParserStrategyUtils.instantiateClass}: supports a
     * sole constructor accepting {@code Environment}, {@code ResourceLoader}, {@code BeanFactory},
     * or {@code ClassLoader}, then invokes {@code Aware} callbacks in Spring's exact order
     * ({@code BeanClassLoaderAware}, {@code BeanFactoryAware}, {@code EnvironmentAware},
     * {@code ResourceLoaderAware}).
     */
    private static Object instantiateParserStrategy(Class<?> clazz, Environment environment,
                                                    ResourceLoader resourceLoader,
                                                    BeanDefinitionRegistry registry,
                                                    BeanFactory beanFactory,
                                                    ClassLoader classLoader) {
        ClassLoader effectiveClassLoader = classLoader ?: resourceLoader?.classLoader
        BeanFactory effectiveBeanFactory = beanFactory ?: (registry instanceof BeanFactory ? (BeanFactory) registry : null)
        Object instance
        Constructor<?>[] constructors = clazz.declaredConstructors
        if (constructors.length == 1 && constructors[0].parameterCount > 0) {
            Constructor<?> constructor = constructors[0]
            try {
                Class<?>[] paramTypes = constructor.parameterTypes
                Object[] args = new Object[paramTypes.length]
                for (int i = 0; i < paramTypes.length; i++) {
                    Class<?> paramType = paramTypes[i]
                    if (paramType == Environment) {
                        args[i] = environment
                    } else if (paramType == ResourceLoader) {
                        args[i] = resourceLoader
                    } else if (paramType == BeanFactory) {
                        args[i] = effectiveBeanFactory
                    } else if (paramType == ClassLoader) {
                        args[i] = effectiveClassLoader
                    } else {
                        throw new IllegalStateException("Illegal method parameter type: ${paramType.name}")
                    }
                }
                instance = BeanUtils.instantiateClass(constructor, args)
            } catch (Exception ex) {
                throw new BeanInstantiationException(clazz, 'Failed to instantiate parser strategy', ex)
            }
        } else {
            instance = BeanUtils.instantiateClass(clazz)
        }
        if (instance instanceof BeanClassLoaderAware && effectiveClassLoader != null) {
            ((BeanClassLoaderAware) instance).setBeanClassLoader(effectiveClassLoader)
        }
        if (instance instanceof BeanFactoryAware && effectiveBeanFactory != null) {
            ((BeanFactoryAware) instance).setBeanFactory(effectiveBeanFactory)
        }
        if (instance instanceof EnvironmentAware) {
            ((EnvironmentAware) instance).setEnvironment(environment)
        }
        if (instance instanceof ResourceLoaderAware) {
            ((ResourceLoaderAware) instance).setResourceLoader(resourceLoader)
        }
        instance
    }

    /**
     * Serves {@link ImportSourceAnnotationMetadata} for active Phase 1 test import sources and
     * no-op {@link DeferredTestConfigurationMetadata} stubs for non-callback test configuration
     * classes during Phase 1 so Spring records their real importer in {@code ImportRegistry} while
     * deferring their bodies until Phase 2.
     */
    @CompileStatic
    private static final class ImportSourceMetadataReaderFactory implements MetadataReaderFactory {

        private final MetadataReaderFactory delegate
        private final Map<String, ImportSource> sourcesByName
        private final Set<String> deferredStubClassNames
        private final ClassLoader classLoader
        boolean deferTestConfigurations = false

        ImportSourceMetadataReaderFactory(MetadataReaderFactory delegate,
                                          Map<String, ImportSource> sourcesByName,
                                          Set<String> deferredStubClassNames,
                                          ClassLoader classLoader) {
            this.delegate = delegate
            this.sourcesByName = sourcesByName
            this.deferredStubClassNames = deferredStubClassNames
            this.classLoader = classLoader
        }

        void putSource(ImportSource source) {
            sourcesByName[source.declaringType.name] = source
        }

        void clearSources() {
            sourcesByName.clear()
        }

        void clearCache() {
            if (delegate instanceof CachingMetadataReaderFactory) {
                ((CachingMetadataReaderFactory) delegate).clearCache()
            }
        }

        @Override
        MetadataReader getMetadataReader(String className) throws IOException {
            ImportSource source = sourcesByName[className]
            if (source != null) {
                return new ImportSourceMetadataReader(source)
            }
            if (deferTestConfigurations && deferredStubClassNames.contains(className)) {
                return new DeferredTestConfigurationMetadataReader(className, classLoader)
            }
            delegate.getMetadataReader(className)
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

    @CompileStatic
    private static final class DeferredTestConfigurationMetadataReader implements MetadataReader {

        private final String className
        private final ClassLoader classLoader
        private final DeferredTestConfigurationMetadata metadata

        DeferredTestConfigurationMetadataReader(String className, ClassLoader classLoader) {
            this.className = className
            this.classLoader = classLoader
            this.metadata = new DeferredTestConfigurationMetadata(className)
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
     * Empty placeholder metadata served during Phase 1 for a non-callback test configuration class
     * that is also reached through {@code @Import}: lets Spring record its real surviving importer
     * in {@code ImportRegistry} without executing its {@code @Bean} methods, {@code @Import}s,
     * {@code @Conditional}s, or nested classes until Phase 2.
     */
    @CompileStatic
    private static final class DeferredTestConfigurationMetadata implements AnnotationMetadata {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]
        private static final MergedAnnotations EMPTY_ANNOTATIONS =
                MergedAnnotations.of(Collections.<MergedAnnotation<?>>emptyList())
        private final String className

        DeferredTestConfigurationMetadata(String className) {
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
        @Override Set<String> getAnnotationTypes() { Collections.<String>emptySet() }
        @Override Set<String> getMetaAnnotationTypes(String annotationName) { Collections.<String>emptySet() }
        @Override boolean hasAnnotation(String annotationName) { false }
        @Override boolean hasMetaAnnotation(String metaAnnotationName) { false }
        @Override boolean isAnnotated(String annotationName) { false }
        @Override Map<String, Object> getAnnotationAttributes(String annotationName) { null }
        @Override Map<String, Object> getAnnotationAttributes(String annotationName, boolean classValuesAsString) { null }
        @Override MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName) { null }
        @Override MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName, boolean classValuesAsString) { null }
        @Override boolean hasAnnotatedMethods(String annotationName) { false }
        @Override Set<MethodMetadata> getAnnotatedMethods(String annotationName) { Collections.<MethodMetadata>emptySet() }
        @Override Set<MethodMetadata> getDeclaredMethods() { Collections.<MethodMetadata>emptySet() }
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

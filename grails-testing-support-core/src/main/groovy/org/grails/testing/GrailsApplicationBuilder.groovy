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
import java.lang.reflect.Method
import java.util.function.Predicate

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.servlet.ServletContext

import org.springframework.aop.framework.AopInfrastructureBean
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
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.support.AbstractBeanDefinition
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
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.context.annotation.ConfigurationCondition
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportResource
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.event.EventListenerFactory
import org.springframework.context.support.ConversionServiceFactoryBean
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.Conventions
import org.springframework.core.Ordered
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.annotation.AliasFor
import org.springframework.core.annotation.MergedAnnotation
import org.springframework.core.annotation.MergedAnnotations
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy
import org.springframework.core.annotation.Order
import org.springframework.core.annotation.OrderUtils
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import org.springframework.core.io.ResourceLoader
import org.springframework.core.type.AnnotationMetadata
import org.springframework.core.type.ClassMetadata
import org.springframework.core.type.MethodMetadata
import org.springframework.core.type.classreading.CachingMetadataReaderFactory
import org.springframework.core.type.classreading.MetadataReader
import org.springframework.core.type.classreading.MetadataReaderFactory
import org.springframework.stereotype.Component
import org.springframework.util.ClassUtils
import org.springframework.util.MultiValueMap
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
    private static final String TEST_IMPORTS_GATE_BEAN_NAME = GrailsApplicationBuilder.name + '.testImportsGate'
    private static final String TEST_IMPORTS_GATE_PASS_PREFIX = TestImportsGate.name + '$Pass'
    private static final String AUTO_CONFIGURATION_GATE_BEAN_NAME = GrailsApplicationBuilder.name + '.autoConfigurationGate'
    private static final String AUTO_CONFIGURATION_GATE_PASS_PREFIX = AutoConfigurationGate.name + '$Pass'
    private static final String SYNTHETIC_PAD_BEAN_NAME_PREFIX = GrailsApplicationBuilder.name + '.syntheticPad#'
    private static final String BUILDER_ATTRIBUTE = GrailsApplicationBuilder.name + '.builder'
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

    /** Synthetic bean names registered for import sources and phase gates, removed after parsing completes. */
    private Set<String> syntheticBeanNames = new LinkedHashSet<>()

    /** Callback classes (ImportSelector, ImportBeanDefinitionRegistrar, BeanRegistrar) already applied. */
    private Set<Class<?>> appliedCallbacks = new LinkedHashSet<>()

    /** Distinct non-empty composed metadata chains already applied per callback class. */
    private Map<Class<?>, Set<List<Annotation>>> appliedCallbackMetadata = [:]

    /** Callback classes tentatively imported by a source whose conditions can still skip it at REGISTER_BEAN. */
    private Set<Class<?>> tentativeRegisterBeanCallbacks = new LinkedHashSet<>()

    /** Highest bean definition count observed before/after each configuration parsing pass. */
    private int highWaterBeanDefinitionCount = 0

    /** Sequence counter for virtual fixed-point gate passes and count-growth padding definitions. */
    private int syntheticSequence = 0

    /** Unparsed configuration candidate definitions already given a follow-up gate pass. */
    private Set<BeanDefinition> attemptedConfigurationCandidates = Collections.newSetFromMap(new IdentityHashMap<>())

    /** Test configuration classes deferred until after Stage 1 test imports (including deferred selectors) finish. */
    private List<Class<?>> deferredConfigurationClasses = []

    /** Class names of {@link #deferredConfigurationClasses} for Stage 1 exclusion filtering. */
    private Set<String> deferredConfigurationClassNames = new LinkedHashSet<>()

    /** Originating {@code AnnotationMetadata} captured when a deferred test configuration is also reached via {@code @Import}. */
    private Map<String, AnnotationMetadata> capturedImportAwareMetadata = [:]

    /** Active {@link DefaultListableBeanFactory} for the context currently being built. */
    private DefaultListableBeanFactory currentBeanFactory

    /** Queue of overlapping {@code DeferredImportSelector}s awaiting instantiation of their delegate wrapper. */
    private Deque<PendingDeferredSelector> pendingDeferredSelectors = new ArrayDeque<>()

    /** Framework and included-plugin auto-configurations deferred until the test's own configuration has loaded. */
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
        currentBeanFactory = beanFactory
        syntheticBeanNames.clear()
        appliedCallbacks.clear()
        appliedCallbackMetadata.clear()
        tentativeRegisterBeanCallbacks.clear()
        highWaterBeanDefinitionCount = 0
        syntheticSequence = 0
        attemptedConfigurationCandidates.clear()
        capturedImportAwareMetadata.clear()
        deferredConfigurationClassNames.clear()
        pendingDeferredSelectors.clear()
        if (importSources) {
            deferredConfigurationClasses = configurationClasses ? new ArrayList<>(configurationClasses) : []
            deferredConfigurationClasses.each { Class<?> configurationClass ->
                deferredConfigurationClassNames.add(configurationClass.name)
            }
            if (deferredConfigurationClasses) {
                beanFactory.addBeanPostProcessor(new CapturedImportAwareBeanPostProcessor(this))
            }
        } else {
            deferredConfigurationClasses = []
            configurationClasses?.each { Class<?> configurationClass ->
                ((AnnotationConfigRegistry) context).register(configurationClass)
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
            Map<String, ImportSource> sourcesByName = [:]
            for (ImportSource source : importSources) {
                sourcesByName[source.declaringType.name] = source
            }
            BeanDefinition configProcessor = registry.getBeanDefinition(
                    AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME)
            configProcessor.propertyValues.add(
                    'metadataReaderFactory',
                    new ImportSourceMetadataReaderFactory(new CachingMetadataReaderFactory(applicationContext), sourcesByName)
            )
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
     * Whether any {@code @Conditional} on {@code declaringType} will be evaluated by Spring's
     * {@code ConditionEvaluator} during {@code REGISTER_BEAN}: either a {@link ConfigurationCondition}
     * with phase {@code REGISTER_BEAN} or an ordinary {@link org.springframework.context.annotation.Condition}
     * with no phase (which Spring evaluates during both {@code PARSE_CONFIGURATION} and {@code REGISTER_BEAN}).
     */
    private static boolean canBeSkippedAtRegisterBean(Class<?> declaringType) {
        MergedAnnotations.from(declaringType, SearchStrategy.DIRECT)
                .stream(Conditional)
                .anyMatch { MergedAnnotation<Conditional> annotation ->
                    annotation.getClassArray(MergedAnnotation.VALUE).any { Class<?> conditionClass ->
                        if (!ConfigurationCondition.isAssignableFrom(conditionClass)) {
                            return true
                        }
                        ConfigurationCondition condition = (ConfigurationCondition) BeanUtils.instantiateClass(conditionClass)
                        condition.configurationPhase != ConfigurationCondition.ConfigurationPhase.PARSE_CONFIGURATION
                    }
                }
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

    private void registerSyntheticHolder(BeanDefinitionRegistry registry, String beanName,
                                         AnnotatedGenericBeanDefinition definition) {
        definition.setAbstract(true)
        definition.autowireCandidate = false
        definition.defaultCandidate = false
        definition.role = BeanDefinition.ROLE_INFRASTRUCTURE
        syntheticBeanNames.add(beanName)
        registry.registerBeanDefinition(beanName, definition)
    }

    /**
     * Ensures {@code registry.getBeanDefinitionCount()} strictly exceeds the highest count observed
     * at the end of previous passes, so {@code ConfigurationClassPostProcessor}'s loop always scans
     * newly registered candidates even when Spring removed definitions whose {@code REGISTER_BEAN}
     * conditions failed during the current pass.
     */
    private void ensureRegistryGrowthForNextPass(BeanDefinitionRegistry registry) {
        while (registry.beanDefinitionCount <= highWaterBeanDefinitionCount) {
            String padName = SYNTHETIC_PAD_BEAN_NAME_PREFIX + (++syntheticSequence)
            GenericBeanDefinition pad = new GenericBeanDefinition()
            pad.setAbstract(true)
            pad.autowireCandidate = false
            pad.defaultCandidate = false
            pad.role = BeanDefinition.ROLE_INFRASTRUCTURE
            syntheticBeanNames.add(padName)
            registry.registerBeanDefinition(padName, pad)
        }
        highWaterBeanDefinitionCount = registry.beanDefinitionCount
    }

    private void removeSyntheticGateDefinitions(BeanDefinitionRegistry registry) {
        Set<String> names = new LinkedHashSet<>(syntheticBeanNames)
        names.add(TestImportsGateTail.name)
        names.add(AutoConfigurationGateTail.name)
        for (String name : names) {
            if (registry.containsBeanDefinition(name)) {
                registry.removeBeanDefinition(name)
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
        values.add('builder', this)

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
                for (String name : registry.beanDefinitionNames) {
                    builder.preTestConfigurationDefinitions[name] = registry.getBeanDefinition(name)
                }
                if (builder.importSources) {
                    builder.importSources.eachWithIndex { ImportSource source, int index ->
                        String beanName = TEST_IMPORTS_BEAN_NAME + '#' + index
                        builder.registerSyntheticHolder(registry, beanName, new AnnotatedGenericBeanDefinition(source.metadata))
                    }
                    def gate = new AnnotatedGenericBeanDefinition(TestImportsGate)
                    gate.setAttribute(BUILDER_ATTRIBUTE, builder)
                    builder.registerSyntheticHolder(registry, TEST_IMPORTS_GATE_BEAN_NAME, gate)
                } else {
                    def gate = new AnnotatedGenericBeanDefinition(AutoConfigurationGate)
                    gate.setAttribute(BUILDER_ATTRIBUTE, builder)
                    builder.registerSyntheticHolder(registry, AUTO_CONFIGURATION_GATE_BEAN_NAME, gate)
                }
                builder.highWaterBeanDefinitionCount = registry.beanDefinitionCount
            }
        }

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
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

        ImportSource(Class<?> declaringType, GrailsApplicationBuilder builder) {
            this.declaringType = declaringType
            this.metadata = new ImportSourceAnnotationMetadata(
                    declaringType, AnnotationMetadata.introspect(declaringType), builder)
        }
    }

    /**
     * Exposes a test class or trait's real annotations (so conditions such as {@code @Profile} and
     * metadata-dependent {@code ImportSelector}, {@code ImportBeanDefinitionRegistrar}, and
     * {@code ImportAware} callbacks see the real declaring metadata) while routing import collection
     * through {@link ImportSourceSelector} so merged {@code @AliasFor} imports are resolved and
     * deduplication happens only across active sources.
     */
    @CompileStatic
    private static final class ImportSourceAnnotationMetadata implements AnnotationMetadata {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]
        private static final Set<String> COLLECTING_ANNOTATION_TYPES = Collections.singleton(Import.name)
        private static final Map<String, Object> COLLECTING_IMPORT_ATTRIBUTES =
                Collections.<String, Object>singletonMap('value', [ImportSourceSelector.name] as String[])

        private final Class<?> declaringType
        private final AnnotationMetadata delegate
        private final GrailsApplicationBuilder builder
        final boolean deferDeduplication
        final List<CallbackClaim> tentativeClaims = []
        final Set<String> tentativeImportAwareTargets = new LinkedHashSet<>()
        final Deque<PendingRegistrar> deferredImportBeanDefinitionRegistrars = new ArrayDeque<>()
        final Deque<PendingRegistrar> deferredBeanRegistrars = new ArrayDeque<>()
        private boolean collecting = true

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

        void finishCollecting() {
            this.collecting = false
        }

        void recordDeferredImportAwareTarget(String className) {
            if (deferDeduplication) {
                tentativeImportAwareTargets.add(className)
            } else {
                builder.capturedImportAwareMetadata.putIfAbsent(className, this)
            }
        }

        @Override
        String getClassName() {
            delegate.className
        }

        @Override
        boolean isInterface() {
            collecting ? false : delegate.interface
        }

        @Override
        boolean isAnnotation() {
            collecting ? false : delegate.annotation
        }

        @Override
        boolean isAbstract() {
            collecting ? false : delegate.abstract
        }

        @Override
        boolean isConcrete() {
            collecting ? true : delegate.concrete
        }

        @Override
        boolean isFinal() {
            collecting ? false : delegate.final
        }

        @Override
        boolean isIndependent() {
            collecting ? true : delegate.independent
        }

        @Override
        boolean hasEnclosingClass() {
            collecting ? false : delegate.hasEnclosingClass()
        }

        @Override
        String getEnclosingClassName() {
            collecting ? null : delegate.enclosingClassName
        }

        @Override
        boolean hasSuperClass() {
            false
        }

        @Override
        String getSuperClassName() {
            null
        }

        @Override
        String[] getInterfaceNames() {
            EMPTY_STRING_ARRAY
        }

        @Override
        String[] getMemberClassNames() {
            collecting ? EMPTY_STRING_ARRAY : delegate.memberClassNames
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
            false
        }

        @Override
        Set<MethodMetadata> getAnnotatedMethods(String annotationName) {
            Collections.emptySet()
        }

        @Override
        Set<MethodMetadata> getDeclaredMethods() {
            Collections.emptySet()
        }
    }

    /**
     * Resolves merged {@code @Import} targets for an active test class or trait once Spring's
     * parse-time condition evaluation has passed, restoring full unmodified metadata before
     * downstream selectors, registrars, and {@code ImportAware} configurations run. Also excludes
     * any deferred test configuration class reached transitively during Stage 1 so it keeps its
     * Stage 2 nested-configuration precedence while retaining its originating {@code ImportAware}
     * metadata.
     */
    @CompileStatic
    static class ImportSourceSelector implements ImportSelector,
            BeanClassLoaderAware, BeanFactoryAware, EnvironmentAware, ResourceLoaderAware {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]

        private ClassLoader beanClassLoader
        private BeanFactory beanFactory
        private Environment environment
        private ResourceLoader resourceLoader
        private ImportSourceAnnotationMetadata currentSource
        private Predicate<String> extraExclusionFilter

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
        Predicate<String> getExclusionFilter() {
            { String className -> excludeIfDeferredTestConfig(className) } as Predicate<String>
        }

        private boolean excludeIfDeferredTestConfig(String className) {
            Predicate<String> extra = extraExclusionFilter
            if (extra != null && extra.test(className)) {
                return true
            }
            ImportSourceAnnotationMetadata source = currentSource
            if (source != null && source.builder.deferredConfigurationClassNames.contains(className)) {
                source.recordDeferredImportAwareTarget(className)
                return true
            }
            false
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            if (!(importingClassMetadata instanceof ImportSourceAnnotationMetadata)) {
                return EMPTY_STRING_ARRAY
            }
            ImportSourceAnnotationMetadata sourceMetadata = (ImportSourceAnnotationMetadata) importingClassMetadata
            this.currentSource = sourceMetadata
            this.extraExclusionFilter = null
            sourceMetadata.finishCollecting()
            selectActiveImports(sourceMetadata)
        }

        private String[] selectActiveImports(ImportSourceAnnotationMetadata sourceMetadata) {
            sourceMetadata.tentativeClaims.clear()
            sourceMetadata.tentativeImportAwareTargets.clear()
            sourceMetadata.deferredImportBeanDefinitionRegistrars.clear()
            sourceMetadata.deferredBeanRegistrars.clear()
            GrailsApplicationBuilder builder = sourceMetadata.builder
            boolean deferDeduplication = sourceMetadata.deferDeduplication
            Set<Class<?>> seenInSource = new LinkedHashSet<>()
            List<String> selected = []
            for (MergedAnnotation<Import> annotation : orderedImportAnnotationsOf(sourceMetadata.declaringType)) {
                for (Class<?> imported : annotation.getClassArray(MergedAnnotation.VALUE)) {
                    if (builder.deferredConfigurationClassNames.contains(imported.name)) {
                        sourceMetadata.recordDeferredImportAwareTarget(imported.name)
                        continue
                    }
                    if (!seenInSource.add(imported)) {
                        continue
                    }
                    // Follow Spring's ConfigurationClassParser.processImports dispatch precedence:
                    // ImportSelector -> BeanRegistrar -> ImportBeanDefinitionRegistrar -> Configuration
                    if (ImportSelector.isAssignableFrom(imported)) {
                        List<Annotation> effectiveMetadata = effectiveComposedMetadataOf(annotation)
                        if (!builder.wouldApplyCallback(imported, effectiveMetadata)) {
                            continue
                        }
                        if (DeferredImportSelector.isAssignableFrom(imported)) {
                            if (builder.tentativeRegisterBeanCallbacks.contains(imported)) {
                                BeanDefinitionRegistry registry = beanFactory instanceof BeanDefinitionRegistry ?
                                        (BeanDefinitionRegistry) beanFactory : null
                                DeferredImportSelector delegate = (DeferredImportSelector) instantiateParserStrategy(
                                        imported, environment, resourceLoader, registry, beanFactory, beanClassLoader)
                                if (delegate.importGroup == null) {
                                    builder.pendingDeferredSelectors.addLast(new PendingDeferredSelector(
                                            delegate, new DeferredCallbackGate(imported, effectiveMetadata)))
                                    selected.add(ImportSourceDeferredSelectorDelegate.name)
                                } else if (deferDeduplication) {
                                    sourceMetadata.tentativeClaims.add(new CallbackClaim(imported, effectiveMetadata))
                                    selected.add(imported.name)
                                } else if (builder.shouldApplyCallback(imported, effectiveMetadata)) {
                                    selected.add(imported.name)
                                }
                            } else if (deferDeduplication) {
                                sourceMetadata.tentativeClaims.add(new CallbackClaim(imported, effectiveMetadata))
                                builder.tentativeRegisterBeanCallbacks.add(imported)
                                selected.add(imported.name)
                            } else if (builder.shouldApplyCallback(imported, effectiveMetadata)) {
                                selected.add(imported.name)
                            }
                        } else if (builder.tentativeRegisterBeanCallbacks.contains(imported)) {
                            DeferredCallbackGate gate = new DeferredCallbackGate(imported, effectiveMetadata)
                            expandSelector(sourceMetadata, imported, gate, null, selected)
                        } else if (deferDeduplication) {
                            sourceMetadata.tentativeClaims.add(new CallbackClaim(imported, effectiveMetadata))
                            builder.tentativeRegisterBeanCallbacks.add(imported)
                            expandSelector(sourceMetadata, imported, null, null, selected)
                        } else if (builder.shouldApplyCallback(imported, effectiveMetadata)) {
                            selected.add(imported.name)
                        }
                    } else if (BeanRegistrar.isAssignableFrom(imported)) {
                        List<Annotation> effectiveMetadata = effectiveComposedMetadataOf(annotation)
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
                        List<Annotation> effectiveMetadata = effectiveComposedMetadataOf(annotation)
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
            }
            if (!sourceMetadata.tentativeClaims.isEmpty() || !sourceMetadata.tentativeImportAwareTargets.isEmpty()) {
                selected.add(RegisterBeanSourceActivationRegistrar.name)
            }
            selected as String[]
        }

        private void expandSelector(ImportSourceAnnotationMetadata sourceMetadata,
                                    Class<?> selectorClass,
                                    DeferredCallbackGate gate,
                                    Predicate<String> activeExclusionFilter,
                                    List<String> selected) {
            BeanDefinitionRegistry registry = beanFactory instanceof BeanDefinitionRegistry ?
                    (BeanDefinitionRegistry) beanFactory : null
            ImportSelector selector = (ImportSelector) instantiateParserStrategy(
                    selectorClass, environment, resourceLoader, registry, beanFactory, beanClassLoader)
            Predicate<String> exclusion = selector.exclusionFilter
            Predicate<String> combinedFilter = activeExclusionFilter
            if (exclusion != null) {
                combinedFilter = combinedFilter != null ? combinedFilter.or(exclusion) : exclusion
                extraExclusionFilter = extraExclusionFilter != null ? extraExclusionFilter.or(exclusion) : exclusion
            }
            String[] importedNames = selector.selectImports(sourceMetadata)
            expandSelectorResults(sourceMetadata, importedNames, gate, combinedFilter, selected,
                    environment, resourceLoader, beanFactory, beanClassLoader)
        }
    }

    private static void expandSelectorResults(ImportSourceAnnotationMetadata sourceMetadata,
                                              String[] importedNames,
                                              DeferredCallbackGate gate,
                                              Predicate<String> combinedFilter,
                                              List<String> selected,
                                              Environment environment,
                                              ResourceLoader resourceLoader,
                                              BeanFactory beanFactory,
                                              ClassLoader beanClassLoader) {
        if (importedNames == null) {
            return
        }
        ClassLoader classLoader = beanClassLoader ?: sourceMetadata.declaringType.classLoader
        GrailsApplicationBuilder builder = sourceMetadata.builder
        BeanDefinitionRegistry registry = beanFactory instanceof BeanDefinitionRegistry ?
                (BeanDefinitionRegistry) beanFactory : null
        for (String importedName : importedNames) {
            if (combinedFilter != null && combinedFilter.test(importedName)) {
                continue
            }
            if (builder.deferredConfigurationClassNames.contains(importedName)) {
                sourceMetadata.recordDeferredImportAwareTarget(importedName)
                continue
            }
            if (!ClassUtils.isPresent(importedName, classLoader)) {
                selected.add(importedName)
                continue
            }
            Class<?> target = ClassUtils.forName(importedName, classLoader)
            if (ImportSelector.isAssignableFrom(target)) {
                if (DeferredImportSelector.isAssignableFrom(target)) {
                    if (gate != null) {
                        DeferredImportSelector nestedDeferred = (DeferredImportSelector) instantiateParserStrategy(
                                target, environment, resourceLoader, registry, beanFactory, beanClassLoader)
                        if (nestedDeferred.importGroup == null) {
                            builder.pendingDeferredSelectors.addLast(new PendingDeferredSelector(nestedDeferred, gate))
                            selected.add(ImportSourceDeferredSelectorDelegate.name)
                        } else {
                            selected.add(target.name)
                        }
                    } else {
                        selected.add(target.name)
                    }
                } else {
                    ImportSelector nested = (ImportSelector) instantiateParserStrategy(
                            target, environment, resourceLoader, registry, beanFactory, beanClassLoader)
                    Predicate<String> nestedExclusion = nested.exclusionFilter
                    Predicate<String> nextFilter = combinedFilter
                    if (nestedExclusion != null) {
                        nextFilter = nextFilter != null ? nextFilter.or(nestedExclusion) : nestedExclusion
                    }
                    expandSelectorResults(sourceMetadata, nested.selectImports(sourceMetadata), gate, nextFilter,
                            selected, environment, resourceLoader, beanFactory, beanClassLoader)
                }
            } else if (BeanRegistrar.isAssignableFrom(target)) {
                if (gate != null) {
                    sourceMetadata.deferredBeanRegistrars.addLast(new PendingRegistrar(target, gate))
                    selected.add(ImportSourceBeanRegistrarDelegate.name)
                } else {
                    selected.add(target.name)
                }
            } else if (ImportBeanDefinitionRegistrar.isAssignableFrom(target)) {
                if (gate != null) {
                    sourceMetadata.deferredImportBeanDefinitionRegistrars.addLast(new PendingRegistrar(target, gate))
                    selected.add(ImportSourceImportBeanDefinitionRegistrarDelegate.name)
                } else {
                    selected.add(target.name)
                }
            } else {
                selected.add(target.name)
            }
        }
    }

    @CompileStatic
    private static final class PendingDeferredSelector {

        final DeferredImportSelector delegate
        final DeferredCallbackGate gate

        PendingDeferredSelector(DeferredImportSelector delegate, DeferredCallbackGate gate) {
            this.delegate = delegate
            this.gate = gate
        }
    }

    /**
     * Wraps a {@link DeferredImportSelector} (with default group) when an earlier conditional source
     * tentatively claimed the same selector, preserving order and exclusion filters while gating any
     * returned registrars on {@link DeferredCallbackGate} at {@code REGISTER_BEAN} time.
     */
    @CompileStatic
    static class ImportSourceDeferredSelectorDelegate implements DeferredImportSelector, Ordered,
            BeanClassLoaderAware, BeanFactoryAware, EnvironmentAware, ResourceLoaderAware {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]

        private ClassLoader beanClassLoader
        private BeanFactory beanFactory
        private Environment environment
        private ResourceLoader resourceLoader
        private PendingDeferredSelector pending
        private ImportSourceAnnotationMetadata currentSource

        @Override
        void setBeanClassLoader(ClassLoader classLoader) {
            this.beanClassLoader = classLoader
        }

        @Override
        void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = beanFactory
            if (beanFactory instanceof ConfigurableListableBeanFactory && beanFactory instanceof BeanDefinitionRegistry) {
                GrailsApplicationBuilder builder = builderFrom(
                        (ConfigurableListableBeanFactory) beanFactory,
                        (BeanDefinitionRegistry) beanFactory,
                        TEST_IMPORTS_GATE_BEAN_NAME)
                if (builder != null) {
                    this.pending = builder.pendingDeferredSelectors.pollFirst()
                }
            }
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
        int getOrder() {
            if (pending == null) {
                return Ordered.LOWEST_PRECEDENCE
            }
            DeferredImportSelector delegate = pending.delegate
            delegate instanceof Ordered ?
                    ((Ordered) delegate).order :
                    OrderUtils.getOrder(delegate.class, Ordered.LOWEST_PRECEDENCE)
        }

        @Override
        Predicate<String> getExclusionFilter() {
            Predicate<String> delegateFilter = pending?.delegate?.exclusionFilter
            return { String className ->
                if (delegateFilter != null && delegateFilter.test(className)) {
                    return true
                }
                ImportSourceAnnotationMetadata source = currentSource
                if (source != null && source.builder.deferredConfigurationClassNames.contains(className)) {
                    source.recordDeferredImportAwareTarget(className)
                    return true
                }
                false
            } as Predicate<String>
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            if (pending == null || !(importingClassMetadata instanceof ImportSourceAnnotationMetadata)) {
                return EMPTY_STRING_ARRAY
            }
            ImportSourceAnnotationMetadata sourceMetadata = (ImportSourceAnnotationMetadata) importingClassMetadata
            this.currentSource = sourceMetadata
            List<String> selected = []
            expandSelectorResults(sourceMetadata, pending.delegate.selectImports(sourceMetadata), pending.gate,
                    pending.delegate.exclusionFilter, selected, environment, resourceLoader, beanFactory, beanClassLoader)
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
     * Records a conditional source's tentative callback claims and deferred {@code ImportAware}
     * targets once Spring confirms that source survived {@code REGISTER_BEAN} condition evaluation.
     */
    @CompileStatic
    static class RegisterBeanSourceActivationRegistrar implements ImportBeanDefinitionRegistrar {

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
            for (String targetClassName : sourceMetadata.tentativeImportAwareTargets) {
                builder.capturedImportAwareMetadata.putIfAbsent(targetClassName, sourceMetadata)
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
     * Supplies captured Stage 1 {@link ImportAware} metadata to a deferred test configuration class
     * that was also reached through {@code @Import} or an {@code ImportSelector}, after it has been
     * registered in Stage 2 so it retains its nested-configuration precedence.
     */
    @CompileStatic
    private static final class CapturedImportAwareBeanPostProcessor implements BeanPostProcessor {

        private final GrailsApplicationBuilder builder

        CapturedImportAwareBeanPostProcessor(GrailsApplicationBuilder builder) {
            this.builder = builder
        }

        @Override
        Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
            if (bean instanceof ImportAware) {
                Class<?> targetClass = ClassUtils.getUserClass(bean)
                AnnotationMetadata metadata = builder.capturedImportAwareMetadata[targetClass.name]
                if (metadata != null) {
                    ((ImportAware) bean).setImportMetadata(metadata)
                }
            }
            bean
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
     * Serves synthetic {@link ImportSourceAnnotationMetadata} for the test's import-bearing classes and
     * traits so {@code ConfigurationClassParser} reads their real annotations without scanning the test
     * class hierarchy or nested classes.
     */
    @CompileStatic
    private static final class ImportSourceMetadataReaderFactory implements MetadataReaderFactory {

        private final MetadataReaderFactory delegate
        private final Map<String, ImportSource> sourcesByName

        ImportSourceMetadataReaderFactory(MetadataReaderFactory delegate, Map<String, ImportSource> sourcesByName) {
            this.delegate = delegate
            this.sourcesByName = sourcesByName
        }

        @Override
        MetadataReader getMetadataReader(String className) throws IOException {
            ImportSource source = sourcesByName[className]
            if (source != null) {
                return new ImportSourceMetadataReader(source)
            }
            if (className.startsWith(TEST_IMPORTS_GATE_PASS_PREFIX)) {
                Class<?> template = className.endsWith('$Tail') ? TestImportsGateTail : TestImportsGate
                return new VirtualClassMetadataReader(className, template)
            }
            if (className.startsWith(AUTO_CONFIGURATION_GATE_PASS_PREFIX)) {
                Class<?> template = className.endsWith('$Tail') ? AutoConfigurationGateTail : AutoConfigurationGate
                return new VirtualClassMetadataReader(className, template)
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
    private static final class VirtualClassMetadataReader implements MetadataReader {

        private final Class<?> template
        private final AnnotationMetadata metadata

        VirtualClassMetadataReader(String virtualClassName, Class<?> template) {
            this.template = template
            this.metadata = new VirtualClassAnnotationMetadata(virtualClassName, AnnotationMetadata.introspect(template))
        }

        @Override
        Resource getResource() {
            new ClassPathResource(
                    ClassUtils.convertClassNameToResourcePath(template.name) + ClassUtils.CLASS_FILE_SUFFIX,
                    template.classLoader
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
    private static final class VirtualClassAnnotationMetadata implements AnnotationMetadata {

        private final String virtualClassName
        private final AnnotationMetadata delegate

        VirtualClassAnnotationMetadata(String virtualClassName, AnnotationMetadata delegate) {
            this.virtualClassName = virtualClassName
            this.delegate = delegate
        }

        @Override
        String getClassName() { virtualClassName }

        @Override
        boolean isInterface() { delegate.interface }

        @Override
        boolean isAnnotation() { delegate.annotation }

        @Override
        boolean isAbstract() { delegate.abstract }

        @Override
        boolean isConcrete() { delegate.concrete }

        @Override
        boolean isFinal() { delegate.final }

        @Override
        boolean isIndependent() { delegate.independent }

        @Override
        boolean hasEnclosingClass() { delegate.hasEnclosingClass() }

        @Override
        String getEnclosingClassName() { delegate.enclosingClassName }

        @Override
        boolean hasSuperClass() { delegate.hasSuperClass() }

        @Override
        String getSuperClassName() { delegate.superClassName }

        @Override
        String[] getInterfaceNames() { delegate.interfaceNames }

        @Override
        String[] getMemberClassNames() { delegate.memberClassNames }

        @Override
        MergedAnnotations getAnnotations() { delegate.annotations }

        @Override
        Set<String> getAnnotationTypes() { delegate.annotationTypes }

        @Override
        Set<String> getMetaAnnotationTypes(String annotationName) { delegate.getMetaAnnotationTypes(annotationName) }

        @Override
        boolean hasAnnotation(String annotationName) { delegate.hasAnnotation(annotationName) }

        @Override
        boolean hasMetaAnnotation(String metaAnnotationName) { delegate.hasMetaAnnotation(metaAnnotationName) }

        @Override
        boolean isAnnotated(String annotationName) { delegate.isAnnotated(annotationName) }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName) { delegate.getAnnotationAttributes(annotationName) }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName, boolean classValuesAsString) {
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
        boolean hasAnnotatedMethods(String annotationName) { delegate.hasAnnotatedMethods(annotationName) }

        @Override
        Set<MethodMetadata> getAnnotatedMethods(String annotationName) { delegate.getAnnotatedMethods(annotationName) }

        @Override
        Set<MethodMetadata> getDeclaredMethods() { delegate.declaredMethods }
    }

    /**
     * Stage 1 gate: runs after all test {@code @Import}s (including {@code DeferredImportSelector}s)
     * have loaded, then registers the test's own {@code configurationClasses} and hands off to
     * {@link AutoConfigurationGate} for Stage 2.
     */
    @Configuration(proxyBeanMethods = false)
    @Order(Ordered.LOWEST_PRECEDENCE)
    @Import(TestImportsGateDeferredSelector)
    static class TestImportsGate {
    }

    @CompileStatic
    static class TestImportsGateDeferredSelector implements DeferredImportSelector, Ordered, BeanFactoryAware {

        private ConfigurableListableBeanFactory beanFactory

        @Override
        void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = (ConfigurableListableBeanFactory) beanFactory
        }

        @Override
        int getOrder() {
            Ordered.LOWEST_PRECEDENCE
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            recordPassHighWater(beanFactory, TEST_IMPORTS_GATE_BEAN_NAME)
            String className = importingClassMetadata.className
            if (className.startsWith(TEST_IMPORTS_GATE_PASS_PREFIX)) {
                return [(className + '$Tail').toString()] as String[]
            }
            [TestImportsGateTail.name] as String[]
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(TestImportsGateRegistrar)
    static class TestImportsGateTail {
    }

    @CompileStatic
    static class TestImportsGateRegistrar implements ImportBeanDefinitionRegistrar, BeanFactoryAware, EnvironmentAware {

        private ConfigurableListableBeanFactory beanFactory
        private Environment environment

        @Override
        void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = (ConfigurableListableBeanFactory) beanFactory
        }

        @Override
        void setEnvironment(Environment environment) {
            this.environment = environment
        }

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            removeTailDefinition(registry, importingClassMetadata)
            GrailsApplicationBuilder builder = builderFrom(beanFactory, registry, TEST_IMPORTS_GATE_BEAN_NAME)
            if (builder == null) {
                return
            }
            List<BeanDefinition> newlyPending = unparsedTestConfigurationCandidates(builder, registry).findAll {
                BeanDefinition definition -> !builder.attemptedConfigurationCandidates.contains(definition)
            }
            if (newlyPending) {
                builder.attemptedConfigurationCandidates.addAll(newlyPending)
                String passClassName = TEST_IMPORTS_GATE_PASS_PREFIX + (++builder.syntheticSequence)
                builder.syntheticBeanNames.add((passClassName + '$Tail').toString())
                def followUp = new AnnotatedGenericBeanDefinition(
                        new VirtualClassAnnotationMetadata(passClassName, AnnotationMetadata.introspect(TestImportsGate)))
                builder.registerSyntheticHolder(registry, passClassName, followUp)
                builder.ensureRegistryGrowthForNextPass(registry)
                return
            }
            boolean registeredConfigClasses = false
            if (builder.deferredConfigurationClasses) {
                List<Class<?>> ordered = new ArrayList<>(builder.deferredConfigurationClasses)
                ordered.sort(Comparator.comparingInt { Class<?> cls -> OrderUtils.getOrder(cls, Ordered.LOWEST_PRECEDENCE) })
                AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, environment)
                for (Class<?> configurationClass : ordered) {
                    if (!isConfigurationClassRegistered(registry, configurationClass)) {
                        reader.register(configurationClass)
                        registeredConfigClasses = true
                    }
                }
            }
            if (registeredConfigClasses) {
                def nextGate = new AnnotatedGenericBeanDefinition(AutoConfigurationGate)
                nextGate.setAttribute(BUILDER_ATTRIBUTE, builder)
                builder.registerSyntheticHolder(registry, AUTO_CONFIGURATION_GATE_BEAN_NAME, nextGate)
                builder.ensureRegistryGrowthForNextPass(registry)
            } else {
                finalizeTestDefinitionsAndRegisterAutoConfigurations(builder, registry, environment)
            }
        }
    }

    /**
     * Stage 2 gate: runs after test {@code configurationClasses} and any registrar-registered
     * configuration classes have loaded, marks all test-contributed bean definitions as
     * {@link #DECLARED_BY_TEST}, and registers framework and plugin auto-configurations in the same
     * {@code ConfigurationClassPostProcessor} pass.
     */
    @Configuration(proxyBeanMethods = false)
    @Order(Ordered.LOWEST_PRECEDENCE)
    @Import(AutoConfigurationGateDeferredSelector)
    static class AutoConfigurationGate {
    }

    @CompileStatic
    static class AutoConfigurationGateDeferredSelector implements DeferredImportSelector, Ordered, BeanFactoryAware {

        private ConfigurableListableBeanFactory beanFactory

        @Override
        void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = (ConfigurableListableBeanFactory) beanFactory
        }

        @Override
        int getOrder() {
            Ordered.LOWEST_PRECEDENCE
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
            recordPassHighWater(beanFactory, AUTO_CONFIGURATION_GATE_BEAN_NAME)
            String className = importingClassMetadata.className
            if (className.startsWith(AUTO_CONFIGURATION_GATE_PASS_PREFIX)) {
                return [(className + '$Tail').toString()] as String[]
            }
            [AutoConfigurationGateTail.name] as String[]
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(AutoConfigurationGateRegistrar)
    static class AutoConfigurationGateTail {
    }

    @CompileStatic
    static class AutoConfigurationGateRegistrar implements ImportBeanDefinitionRegistrar, BeanFactoryAware, EnvironmentAware {

        private ConfigurableListableBeanFactory beanFactory
        private Environment environment

        @Override
        void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = (ConfigurableListableBeanFactory) beanFactory
        }

        @Override
        void setEnvironment(Environment environment) {
            this.environment = environment
        }

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            removeTailDefinition(registry, importingClassMetadata)
            GrailsApplicationBuilder builder = builderFrom(beanFactory, registry, AUTO_CONFIGURATION_GATE_BEAN_NAME)
            if (builder == null) {
                return
            }
            List<BeanDefinition> newlyPending = unparsedTestConfigurationCandidates(builder, registry).findAll {
                BeanDefinition definition -> !builder.attemptedConfigurationCandidates.contains(definition)
            }
            if (newlyPending) {
                builder.attemptedConfigurationCandidates.addAll(newlyPending)
                String passClassName = AUTO_CONFIGURATION_GATE_PASS_PREFIX + (++builder.syntheticSequence)
                builder.syntheticBeanNames.add((passClassName + '$Tail').toString())
                def followUp = new AnnotatedGenericBeanDefinition(
                        new VirtualClassAnnotationMetadata(passClassName, AnnotationMetadata.introspect(AutoConfigurationGate)))
                builder.registerSyntheticHolder(registry, passClassName, followUp)
                builder.ensureRegistryGrowthForNextPass(registry)
            } else {
                finalizeTestDefinitionsAndRegisterAutoConfigurations(builder, registry, environment)
            }
        }
    }

    private static void recordPassHighWater(ConfigurableListableBeanFactory beanFactory, String gateBeanName) {
        if (!(beanFactory instanceof BeanDefinitionRegistry)) {
            return
        }
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory
        GrailsApplicationBuilder builder = builderFrom(beanFactory, registry, gateBeanName)
        if (builder != null) {
            builder.highWaterBeanDefinitionCount = Math.max(
                    builder.highWaterBeanDefinitionCount,
                    registry.beanDefinitionCount
            )
        }
    }

    private static void removeTailDefinition(BeanDefinitionRegistry registry, AnnotationMetadata importingClassMetadata) {
        String tailClassName = importingClassMetadata.className
        if (registry.containsBeanDefinition(tailClassName)) {
            registry.removeBeanDefinition(tailClassName)
            return
        }
        for (String name : registry.beanDefinitionNames) {
            BeanDefinition existing = registry.getBeanDefinition(name)
            if (existing.factoryMethodName == null && existing.beanClassName == tailClassName) {
                registry.removeBeanDefinition(name)
                return
            }
        }
    }

    private static GrailsApplicationBuilder builderFrom(ConfigurableListableBeanFactory beanFactory,
                                                        BeanDefinitionRegistry registry, String gateBeanName) {
        if (!registry.containsBeanDefinition(gateBeanName)) {
            return null
        }
        (GrailsApplicationBuilder) beanFactory.getBeanDefinition(gateBeanName).getAttribute(BUILDER_ATTRIBUTE)
    }

    private static Set<String> allSyntheticBeanNames(GrailsApplicationBuilder builder) {
        Set<String> names = new LinkedHashSet<>(builder.syntheticBeanNames)
        names.add(TestImportsGateTail.name)
        names.add(AutoConfigurationGateTail.name)
        names
    }

    private static List<BeanDefinition> unparsedTestConfigurationCandidates(GrailsApplicationBuilder builder,
                                                                            BeanDefinitionRegistry registry) {
        Set<String> syntheticNames = allSyntheticBeanNames(builder)
        ClassLoader classLoader = builder.class.classLoader
        List<BeanDefinition> pending = []
        for (String name : registry.beanDefinitionNames) {
            if (syntheticNames.contains(name)) {
                continue
            }
            BeanDefinition definition = registry.getBeanDefinition(name)
            if (builder.preTestConfigurationDefinitions[name].is(definition)) {
                continue
            }
            if (definition.getAttribute(CONFIGURATION_CLASS_ATTRIBUTE) != null ||
                    definition.factoryMethodName != null || !definition.beanClassName) {
                continue
            }
            if (!ClassUtils.isPresent(definition.beanClassName, classLoader)) {
                continue
            }
            if (isExcludedConfigurationCandidate(definition)) {
                continue
            }
            Class<?> beanClass = ClassUtils.forName(definition.beanClassName, classLoader)
            AnnotationMetadata metadata = AnnotationMetadata.introspect(beanClass)
            if (!metadata.interface && (metadata.isAnnotated(Configuration.name) ||
                    metadata.isAnnotated(Component.name) ||
                    metadata.isAnnotated(ComponentScan.name) ||
                    metadata.isAnnotated(Import.name) ||
                    metadata.isAnnotated(ImportResource.name) ||
                    metadata.hasAnnotatedMethods(Bean.name))) {
                pending.add(definition)
            }
        }
        pending
    }

    private static boolean isExcludedConfigurationCandidate(BeanDefinition definition) {
        if (definition instanceof AnnotatedBeanDefinition &&
                ((AnnotatedBeanDefinition) definition).metadata.className == definition.beanClassName) {
            return false
        }
        if (definition instanceof AbstractBeanDefinition && ((AbstractBeanDefinition) definition).hasBeanClass()) {
            Class<?> resolvedClass = ((AbstractBeanDefinition) definition).beanClass
            return BeanFactoryPostProcessor.isAssignableFrom(resolvedClass) ||
                    BeanPostProcessor.isAssignableFrom(resolvedClass) ||
                    AopInfrastructureBean.isAssignableFrom(resolvedClass) ||
                    EventListenerFactory.isAssignableFrom(resolvedClass)
        }
        false
    }

    private static void finalizeTestDefinitionsAndRegisterAutoConfigurations(GrailsApplicationBuilder builder,
                                                                             BeanDefinitionRegistry registry,
                                                                             Environment environment) {
        Set<String> syntheticNames = allSyntheticBeanNames(builder)
        builder.testDeclaredBeanDefinitions.clear()
        for (String name : registry.beanDefinitionNames) {
            if (syntheticNames.contains(name)) {
                continue
            }
            BeanDefinition definition = registry.getBeanDefinition(name)
            if (!builder.preTestConfigurationDefinitions[name].is(definition) &&
                    !isNestedComponentOfConfiguration(definition, registry)) {
                definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE)
                builder.testDeclaredBeanDefinitions[name] = definition
            }
        }
        if (builder.deferredAutoConfigurations) {
            boolean registeredAny = false
            AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, environment)
            for (Class<?> autoConfiguration : builder.deferredAutoConfigurations) {
                if (!isConfigurationClassRegistered(registry, autoConfiguration)) {
                    reader.register(autoConfiguration)
                    registeredAny = true
                }
            }
            if (registeredAny) {
                builder.ensureRegistryGrowthForNextPass(registry)
            }
        }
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
        GrailsApplicationBuilder builder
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
            builder?.removeSyntheticGateDefinitions(registry)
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

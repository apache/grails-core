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

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.servlet.ServletContext

import org.springframework.asm.AnnotationVisitor
import org.springframework.asm.ClassReader
import org.springframework.asm.ClassVisitor
import org.springframework.asm.SpringAsmInfo
import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.EnvironmentAware
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.support.ConversionServiceFactoryBean
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.Ordered
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.annotation.MergedAnnotation
import org.springframework.core.annotation.MergedAnnotations
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy
import org.springframework.core.annotation.Order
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
    private static final String AUTO_CONFIGURATION_GATE_BEAN_NAME = GrailsApplicationBuilder.name + '.autoConfigurationGate'
    private static final String BUILDER_ATTRIBUTE = GrailsApplicationBuilder.name + '.builder'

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

    /** Originating import sources collected from the test class hierarchy, less its configuration classes. */
    private List<ImportSource> importSources = []

    /** Synthetic bean names registered for the test's import sources, removed after parsing. */
    private Set<String> importSourceBeanNames = new LinkedHashSet<>()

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
        // What it imports comes first of all, as a configuration class's imports are read before its own
        // beans, and through Spring's import handling with each declaring type's real AnnotationMetadata,
        // so metadata-dependent ImportSelectors, ImportBeanDefinitionRegistrars and ImportAware configurations
        // work as they do on a configuration class.
        importSources = importSourcesOf(testClass, configurationClasses ?: Collections.<Class<?>>emptySet())
        importSourceBeanNames.clear()
        importSources.eachWithIndex { ImportSource source, int index ->
            String beanName = TEST_IMPORTS_BEAN_NAME + '#' + index
            importSourceBeanNames.add(beanName)
            beanFactory.registerBeanDefinition(beanName, new AnnotatedGenericBeanDefinition(source.metadata))
        }
        configurationClasses?.each { Class<?> configurationClass ->
            ((AnnotationConfigRegistry) context).register(configurationClass)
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
        if (importSources) {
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
        for (ImportSource source : importSourcesOf(testClass, Collections.<Class<?>>emptySet())) {
            imported.addAll(source.importedClasses)
        }
        imported
    }

    private static List<ImportSource> importSourcesOf(Class<?> testClass, Set<Class<?>> excluded) {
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
        Set<Class<?>> seen = new LinkedHashSet<>(excluded)
        List<ImportSource> sources = []
        for (Class<?> type : declaringTypes) {
            ImportSource source = importSourceOf(type, seen)
            if (source != null) {
                sources.add(source)
            }
        }
        sources
    }

    private static void collectInterfaces(Class<?>[] interfaces, Set<Class<?>> visited, List<Class<?>> result) {
        for (Class<?> type : interfaces) {
            if (visited.add(type)) {
                collectInterfaces(type.interfaces, visited, result)
                result.add(type)
            }
        }
    }

    private static ImportSource importSourceOf(Class<?> type, Set<Class<?>> seen) {
        MergedAnnotations annotations = MergedAnnotations.from(type, SearchStrategy.DIRECT)
        List<MergedAnnotation<Import>> allImports = annotations.stream(Import).toList()
        if (allImports.isEmpty()) {
            return null
        }
        List<Class<?>> directImports = []
        List<Class<?>> importedClasses = []
        Map<String, List<Class<?>>> metaImportsByRoot = new LinkedHashMap<>()
        for (MergedAnnotation<Import> annotation : allImports) {
            Class<?>[] classes = annotation.getClassArray(MergedAnnotation.VALUE)
            if (annotation.distance == 0) {
                for (Class<?> imported : classes) {
                    if (seen.add(imported)) {
                        directImports.add(imported)
                        importedClasses.add(imported)
                    }
                }
            } else {
                String rootTypeName = annotation.root.type.name
                metaImportsByRoot.computeIfAbsent(rootTypeName) { [] }.addAll(classes)
            }
        }
        Set<String> skippedMetaImportAnnotations = new LinkedHashSet<>()
        metaImportsByRoot.each { String rootTypeName, List<Class<?>> classes ->
            boolean addedAny = false
            for (Class<?> imported : classes) {
                if (seen.add(imported)) {
                    importedClasses.add(imported)
                    addedAny = true
                }
            }
            if (!addedAny) {
                skippedMetaImportAnnotations.add(rootTypeName)
            }
        }
        if (importedClasses.isEmpty()) {
            return null
        }
        new ImportSource(type, directImports, importedClasses, skippedMetaImportAnnotations)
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
                for (String name : registry.beanDefinitionNames) {
                    builder.preTestConfigurationDefinitions[name] = registry.getBeanDefinition(name)
                }
                def gate = new AnnotatedGenericBeanDefinition(AutoConfigurationGate)
                gate.setAttribute(BUILDER_ATTRIBUTE, builder)
                registry.registerBeanDefinition(AUTO_CONFIGURATION_GATE_BEAN_NAME, gate)
            }
        }

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        }
    }

    /**
     * One declaring type (a test class, a superclass or a trait) together with the newly-imported
     * classes it contributes and the {@link AnnotationMetadata} Spring parses it through.
     */
    @CompileStatic
    private static final class ImportSource {

        final Class<?> declaringType
        final List<Class<?>> importedClasses
        final AnnotationMetadata metadata

        ImportSource(Class<?> declaringType, List<Class<?>> directImports, List<Class<?>> importedClasses,
                     Set<String> skippedMetaImportAnnotations) {
            this.declaringType = declaringType
            this.importedClasses = importedClasses
            this.metadata = new ImportSourceAnnotationMetadata(
                    AnnotationMetadata.introspect(declaringType), directImports, skippedMetaImportAnnotations)
        }
    }

    /**
     * Exposes a test class or trait's real annotations (so metadata-dependent {@code ImportSelector},
     * {@code ImportBeanDefinitionRegistrar} and {@code ImportAware} implementations see the declaring type
     * and its annotations such as {@code @EnableAsync}) while suppressing member-class, superclass,
     * interface and {@code @Bean}-method scanning on the test class or trait itself.
     */
    @CompileStatic
    private static final class ImportSourceAnnotationMetadata implements AnnotationMetadata {

        private static final String[] EMPTY_STRING_ARRAY = new String[0]

        private final AnnotationMetadata delegate
        private final List<Class<?>> directImports
        private final Set<String> skippedMetaImportAnnotations

        ImportSourceAnnotationMetadata(AnnotationMetadata delegate, List<Class<?>> directImports,
                                       Set<String> skippedMetaImportAnnotations) {
            this.delegate = delegate
            this.directImports = directImports
            this.skippedMetaImportAnnotations = skippedMetaImportAnnotations
        }

        @Override
        String getClassName() {
            delegate.className
        }

        @Override
        boolean isInterface() {
            false
        }

        @Override
        boolean isAnnotation() {
            false
        }

        @Override
        boolean isAbstract() {
            false
        }

        @Override
        boolean isConcrete() {
            true
        }

        @Override
        boolean isFinal() {
            false
        }

        @Override
        boolean isIndependent() {
            true
        }

        @Override
        boolean hasEnclosingClass() {
            false
        }

        @Override
        String getEnclosingClassName() {
            null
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
            EMPTY_STRING_ARRAY
        }

        @Override
        MergedAnnotations getAnnotations() {
            delegate.annotations
        }

        @Override
        Set<String> getAnnotationTypes() {
            Set<String> types = new LinkedHashSet<>(delegate.annotationTypes)
            types.removeAll(skippedMetaImportAnnotations)
            types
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
            if (annotationName == Order.name) {
                return Collections.<String, Object>singletonMap('value', Ordered.HIGHEST_PRECEDENCE)
            }
            if (annotationName == Import.name && classValuesAsString) {
                return directImports ?
                        Collections.<String, Object>singletonMap('value', directImports*.name as String[]) : null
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

    /**
     * Runs at the end of the first configuration-class pass, after all test imports (including deferred
     * selectors) and test configuration classes have loaded, to mark every bean definition they contributed
     * as {@link #DECLARED_BY_TEST}, remove synthetic import-source holders, and then register framework and
     * plugin auto-configurations in the same {@code ConfigurationClassPostProcessor} pass.
     */
    @Configuration(proxyBeanMethods = false)
    @Order(Ordered.LOWEST_PRECEDENCE)
    @Import(AutoConfigurationGateDeferredSelector)
    static class AutoConfigurationGate {
    }

    @CompileStatic
    static class AutoConfigurationGateDeferredSelector implements DeferredImportSelector, Ordered {

        @Override
        int getOrder() {
            Ordered.LOWEST_PRECEDENCE
        }

        @Override
        String[] selectImports(AnnotationMetadata importingClassMetadata) {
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
            if (!registry.containsBeanDefinition(AUTO_CONFIGURATION_GATE_BEAN_NAME)) {
                return
            }
            GrailsApplicationBuilder builder = (GrailsApplicationBuilder) beanFactory
                    .getBeanDefinition(AUTO_CONFIGURATION_GATE_BEAN_NAME)
                    .getAttribute(BUILDER_ATTRIBUTE)
            if (builder == null) {
                return
            }
            Set<String> syntheticNames = new LinkedHashSet<>(builder.importSourceBeanNames)
            syntheticNames.add(AUTO_CONFIGURATION_GATE_BEAN_NAME)
            syntheticNames.add(AutoConfigurationGateTail.name)
            for (String syntheticName : syntheticNames) {
                if (registry.containsBeanDefinition(syntheticName)) {
                    registry.removeBeanDefinition(syntheticName)
                }
            }
            builder.testDeclaredBeanDefinitions.clear()
            for (String name : registry.beanDefinitionNames) {
                BeanDefinition definition = registry.getBeanDefinition(name)
                if (!builder.preTestConfigurationDefinitions[name].is(definition) &&
                        !isNestedComponentOfConfiguration(definition, registry)) {
                    definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE)
                    builder.testDeclaredBeanDefinitions[name] = definition
                }
            }
            if (builder.deferredAutoConfigurations) {
                AnnotatedBeanDefinitionReader reader = new AnnotatedBeanDefinitionReader(registry, environment)
                for (Class<?> autoConfiguration : builder.deferredAutoConfigurations) {
                    reader.register(autoConfiguration)
                }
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

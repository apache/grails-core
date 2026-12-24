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
import java.util.function.Predicate
import java.util.stream.Stream

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.servlet.ServletContext

import org.springframework.asm.AnnotationVisitor
import org.springframework.asm.ClassReader
import org.springframework.asm.ClassVisitor
import org.springframework.asm.SpringAsmInfo
import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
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
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigRegistry
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.ComponentScans
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.ImportResource
import org.springframework.context.annotation.ImportSelector
import org.springframework.context.annotation.PropertySource
import org.springframework.context.annotation.PropertySources
import org.springframework.context.support.ConversionServiceFactoryBean
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.Conventions
import org.springframework.core.Ordered
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.annotation.MergedAnnotation
import org.springframework.core.annotation.MergedAnnotationSelector
import org.springframework.core.annotation.MergedAnnotationSelectors
import org.springframework.core.annotation.MergedAnnotations
import org.springframework.core.annotation.Order
import org.springframework.core.annotation.RepeatableContainers
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.DescriptiveResource
import org.springframework.core.io.Resource
import org.springframework.core.io.ResourceLoader
import org.springframework.core.type.AnnotationMetadata
import org.springframework.core.type.ClassMetadata
import org.springframework.core.type.MethodMetadata
import org.springframework.core.type.StandardAnnotationMetadata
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
    private static final String BEFORE_TEST_IMPORTS_BEAN_NAME = BeforeTestImports.name
    private static final String TEST_IMPORTS_BEAN_NAME = GrailsApplicationBuilder.name + '.testImports'
    private static final String AFTER_TEST_IMPORTS_BEAN_NAME = AfterTestImports.name
    private static final String ROUND_START_PREFIX = BeforeTestImports.name + '.round'
    private static final String ROUND_END_PREFIX = AfterTestImports.name + '.round'
    private static final String BEFORE_TEST_BEANS_ATTRIBUTE = GrailsApplicationBuilder.name + '.beforeTestBeans'
    private static final String CURRENT_ROUND_ATTRIBUTE = GrailsApplicationBuilder.name + '.currentRound'
    private static final String PARSER_CLASS_NAME = 'org.springframework.context.annotation.ConfigurationClassParser'
    private static final String PARSER_SOURCE_CLASS_NAME = PARSER_CLASS_NAME + '$SourceClass'
    private static final String ANNOTATION_CONFIG_UTILS_NAME = AnnotationConfigUtils.name
    private static final String ANNOTATED_TYPE_METADATA_NAME = 'org.springframework.core.type.AnnotatedTypeMetadata'
    private static final StackWalker STACK_WALKER = StackWalker.getInstance()
    private static final String[] EMPTY_STRING_ARRAY = new String[0]
    private static final String CONFIGURATION_CLASS_ATTRIBUTE =
            Conventions.getQualifiedAttributeName(ConfigurationClassPostProcessor, 'configurationClass')
    private static final String CONFIGURATION_CLASS_LITE = 'lite'
    private static final String CONFIGURATION_CLASS_CANDIDATE_ATTRIBUTE =
            Conventions.getQualifiedAttributeName(ConfigurationClassPostProcessor, 'candidate')
    private static final String CONFIGURATION_CLASS_ORDER_ATTRIBUTE =
            Conventions.getQualifiedAttributeName(ConfigurationClassPostProcessor, 'order')
    private static final Set<String> SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS = Set.of(
            ComponentScan.name,
            ComponentScans.name,
            PropertySource.name,
            PropertySources.name,
            ImportResource.name
    )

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
        if (testClass?.classLoader != null && context instanceof DefaultResourceLoader &&
                isDescendantClassLoader(testClass.classLoader, context.classLoader)) {
            ((DefaultResourceLoader) context).classLoader = testClass.classLoader
        }
        if (hasImports(testClass)) {
            // Register the loaded test class directly as an abstract infrastructure candidate ahead of
            // the test's own configuration classes so Spring discovers only its @Import hierarchy
            // without exposing the test class as a bean, scanning its member configurations or @Bean
            // methods, or requiring a .class resource on the classpath.
            registerTestImports(beanFactory, context, testClass)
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

    private static boolean isDescendantClassLoader(ClassLoader candidate, ClassLoader ancestor) {
        if (candidate == null || candidate.is(ancestor)) {
            return false
        }
        if (ancestor == null) {
            return true
        }
        for (ClassLoader current = candidate.parent; current != null; current = current.parent) {
            if (current.is(ancestor)) {
                return true
            }
        }
        false
    }

    private static void registerTestImports(
            BeanDefinitionRegistry registry, ResourceLoader resourceLoader, Class<?> testClass) {
        installTestImportMetadataReaderFactory(registry, resourceLoader, testClass)
        registerAbstractInfrastructureConfiguration(registry, BEFORE_TEST_IMPORTS_BEAN_NAME, BeforeTestImports)
        registry.registerBeanDefinition(TEST_IMPORTS_BEAN_NAME, new TestImportsBeanDefinition(testClass))
        registerAbstractInfrastructureConfiguration(registry, AFTER_TEST_IMPORTS_BEAN_NAME, AfterTestImports)
    }

    private static void installTestImportMetadataReaderFactory(
            BeanDefinitionRegistry registry, ResourceLoader resourceLoader, Class<?> testClass) {
        if (!registry.containsBeanDefinition(AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME)) {
            return
        }
        BeanDefinition processorDef = registry.getBeanDefinition(
                AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME
        )
        Object existing = processorDef.propertyValues.get('metadataReaderFactory')
        MetadataReaderFactory delegate = existing instanceof MetadataReaderFactory
                ? (MetadataReaderFactory) existing
                : new CachingMetadataReaderFactory(resourceLoader)
        processorDef.propertyValues.add(
                'metadataReaderFactory',
                new TestImportMetadataReaderFactory(delegate, testHierarchyByName(testClass), resourceLoader.classLoader)
        )
    }

    private static Map<String, Class<?>> testHierarchyByName(Class<?> testClass) {
        Map<String, Class<?>> hierarchy = new LinkedHashMap<>()
        for (Class<?> current = testClass;
             current != null && current != Object && !current.name.startsWith('java.');
             current = current.superclass) {
            hierarchy[current.name] = current
        }
        hierarchy
    }

    private static boolean isDirectParserCall(String methodName) {
        StackWalker.StackFrame caller = STACK_WALKER.walk { Stream<StackWalker.StackFrame> frames ->
            frames.filter { StackWalker.StackFrame frame ->
                String className = frame.className
                !className.startsWith(GrailsApplicationBuilder.name) &&
                        className != ANNOTATION_CONFIG_UTILS_NAME &&
                        className != ANNOTATED_TYPE_METADATA_NAME &&
                        className != PARSER_SOURCE_CLASS_NAME
            }.findFirst().orElse(null)
        }
        caller != null && caller.className == PARSER_CLASS_NAME && caller.methodName == methodName
    }

    private static void registerAbstractInfrastructureConfiguration(
            BeanDefinitionRegistry registry, String beanName, Class<?> configurationClass) {
        AnnotatedGenericBeanDefinition definition = new AnnotatedGenericBeanDefinition(configurationClass)
        definition.setAbstract(true)
        definition.role = BeanDefinition.ROLE_INFRASTRUCTURE
        definition.autowireCandidate = false
        definition.defaultCandidate = false
        registry.registerBeanDefinition(beanName, definition)
    }

    private static void removeBeanDefinitionIfPresent(BeanDefinitionRegistry registry, String beanName) {
        if (beanName && registry.containsBeanDefinition(beanName)) {
            registry.removeBeanDefinition(beanName)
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
        removeTestImportMarkerDefinitions(registry)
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

    private static void removeTestImportMarkerDefinitions(BeanDefinitionRegistry registry) {
        removeBeanDefinitionIfPresent(registry, BEFORE_TEST_IMPORTS_BEAN_NAME)
        removeBeanDefinitionIfPresent(registry, TEST_IMPORTS_BEAN_NAME)
        removeBeanDefinitionIfPresent(registry, AFTER_TEST_IMPORTS_BEAN_NAME)
        for (String name : registry.beanDefinitionNames) {
            if (name.startsWith(ROUND_START_PREFIX) || name.startsWith(ROUND_END_PREFIX)) {
                registry.removeBeanDefinition(name)
            }
        }
    }

    /**
     * Distinct {@link StandardAnnotationMetadata} identity per follow-up configuration-processing round
     * so Spring's {@code ConfigurationClassPostProcessor} parses each round's bracket markers without
     * hitting its already-parsed class cache or requiring a classpath resource.
     */
    private static class RoundMarkerMetadata extends StandardAnnotationMetadata {

        private final String virtualClassName

        @SuppressWarnings('deprecation')
        RoundMarkerMetadata(Class<?> markerClass, String virtualClassName) {
            super(markerClass, true)
            this.virtualClassName = virtualClassName
        }

        @Override
        String getClassName() {
            virtualClassName
        }

        @Override
        boolean equals(Object other) {
            this.is(other) || (other instanceof RoundMarkerMetadata && virtualClassName == ((RoundMarkerMetadata) other).virtualClassName)
        }

        @Override
        int hashCode() {
            virtualClassName.hashCode()
        }
    }

    /**
     * Abstract infrastructure marker for a follow-up configuration-processing round. Keeps the real
     * marker {@link Class} as its resolved bean class (so {@code BeanFactory.getType(name)} never
     * tries to load a synthetic class name) while exposing a distinct virtual class name (or
     * {@code null} until activated in place) to {@code ConfigurationClassPostProcessor}.
     */
    private static class RoundMarkerBeanDefinition extends AnnotatedGenericBeanDefinition {

        private final String virtualClassName
        private boolean active

        RoundMarkerBeanDefinition(Class<?> markerClass, String virtualClassName, boolean active) {
            super(new RoundMarkerMetadata(markerClass, virtualClassName))
            this.virtualClassName = virtualClassName
            this.active = active
            setAbstract(true)
            role = BeanDefinition.ROLE_INFRASTRUCTURE
            autowireCandidate = false
            defaultCandidate = false
        }

        void activate() {
            active = true
        }

        @Override
        String getBeanClassName() {
            active ? virtualClassName : null
        }
    }

    /**
     * Abstract infrastructure definition wrapping the loaded test class directly so Spring parses
     * only its {@code @Import} hierarchy (including in-memory classes with no classpath resource),
     * keeps it invisible to bean-type lookups during its own registrar callbacks, skips nested
     * configuration and {@code @Bean} method discovery on the spec itself, and preserves
     * {@link Ordered#HIGHEST_PRECEDENCE} ahead of {@code configurationClasses} without altering the
     * test class's real {@code @Order} metadata.
     */
    private static class TestImportsBeanDefinition extends AnnotatedGenericBeanDefinition {

        TestImportsBeanDefinition(Class<?> testClass) {
            super(new TestImportsConfigMetadata(testClass))
            setBeanClass(testClass)
            setAbstract(true)
            role = BeanDefinition.ROLE_INFRASTRUCTURE
            autowireCandidate = false
            defaultCandidate = false
            setAttribute(CONFIGURATION_CLASS_CANDIDATE_ATTRIBUTE, Boolean.TRUE)
            super.setAttribute(CONFIGURATION_CLASS_ORDER_ATTRIBUTE, Ordered.HIGHEST_PRECEDENCE)
        }

        @Override
        void setAttribute(String name, Object value) {
            if (name == CONFIGURATION_CLASS_ORDER_ATTRIBUTE) {
                return
            }
            if (name == CONFIGURATION_CLASS_ATTRIBUTE) {
                super.setAttribute(name, CONFIGURATION_CLASS_LITE)
                return
            }
            super.setAttribute(name, value)
        }
    }

    private abstract static class DelegatingAnnotationMetadata implements AnnotationMetadata {

        protected final AnnotationMetadata delegate

        protected DelegatingAnnotationMetadata(AnnotationMetadata delegate) {
            this.delegate = delegate
        }

        @Override
        String getClassName() {
            delegate.className
        }

        @Override
        boolean isInterface() {
            delegate.isInterface()
        }

        @Override
        boolean isAnnotation() {
            delegate.isAnnotation()
        }

        @Override
        boolean isAbstract() {
            delegate.isAbstract()
        }

        @Override
        boolean isConcrete() {
            delegate.isConcrete()
        }

        @Override
        boolean isFinal() {
            delegate.isFinal()
        }

        @Override
        boolean isIndependent() {
            delegate.isIndependent()
        }

        @Override
        boolean hasEnclosingClass() {
            delegate.hasEnclosingClass()
        }

        @Override
        String getEnclosingClassName() {
            delegate.enclosingClassName
        }

        @Override
        boolean hasSuperClass() {
            delegate.hasSuperClass()
        }

        @Override
        String getSuperClassName() {
            delegate.superClassName
        }

        @Override
        String[] getInterfaceNames() {
            delegate.interfaceNames
        }

        @Override
        String[] getMemberClassNames() {
            delegate.memberClassNames
        }

        @Override
        MergedAnnotations getAnnotations() {
            delegate.annotations
        }

        @Override
        boolean isAnnotated(String annotationName) {
            delegate.isAnnotated(annotationName)
        }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName) {
            delegate.getAnnotationAttributes(annotationName)
        }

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
        Set<String> getAnnotationTypes() {
            delegate.annotationTypes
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
        boolean hasAnnotatedMethods(String annotationName) {
            delegate.hasAnnotatedMethods(annotationName)
        }

        @Override
        Set<MethodMetadata> getAnnotatedMethods(String annotationName) {
            delegate.getAnnotatedMethods(annotationName)
        }

        @Override
        Set<MethodMetadata> getDeclaredMethods() {
            delegate.declaredMethods
        }

        @Override
        boolean equals(Object other) {
            this.is(other) || (other != null && getClass() == other.getClass() &&
                    className == ((DelegatingAnnotationMetadata) other).className)
        }

        @Override
        int hashCode() {
            className.hashCode()
        }
    }

    /**
     * Non-{@link StandardAnnotationMetadata} wrapper attached to {@link TestImportsBeanDefinition} so
     * {@code ConfigurationClassParser} resolves the spec via {@link TestImportMetadataReaderFactory}
     * and skips {@code processMemberClasses} even when the spec carries a {@code @Component} stereotype,
     * while preserving the real metadata for downstream import callbacks such as
     * {@code DeferredImportSelector}.
     */
    private static class TestImportsConfigMetadata extends DelegatingAnnotationMetadata {

        TestImportsConfigMetadata(Class<?> testClass) {
            super(AnnotationMetadata.introspect(testClass))
        }

        @Override
        boolean isAnnotated(String annotationName) {
            if (Component.name == annotationName && isDirectParserCall('doProcessConfigurationClass')) {
                return false
            }
            delegate.isAnnotated(annotationName)
        }
    }

    /**
     * Metadata view of a test class or base test class used while Spring processes test
     * {@code @Import} declarations. Suppresses non-import structural discovery
     * ({@code @ComponentScan}, {@code @PropertySource}, {@code @ImportResource}, {@code @Bean}
     * methods, and interface default {@code @Bean} methods) when called directly by
     * {@code ConfigurationClassParser}, and limits {@code collectImports} to locally declared
     * annotations so {@code @Inherited} declarations on a base spec are not visited on both the
     * subclass and the base class, while preserving the complete real importing metadata for
     * {@code ImportSelector}, {@code ImportBeanDefinitionRegistrar}, {@code BeanRegistrar}, and
     * {@code ImportAware} callbacks.
     */
    private static class TestImportSourceMetadata extends DelegatingAnnotationMetadata {

        private final MergedAnnotations filteredAnnotations
        private final MergedAnnotations directAnnotations
        private final Set<String> declaredAnnotationTypes

        TestImportSourceMetadata(Class<?> declaringClass) {
            super(AnnotationMetadata.introspect(declaringClass))
            this.filteredAnnotations = new FilteredMergedAnnotations(delegate.annotations, SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS)
            this.directAnnotations = MergedAnnotations.from(
                    declaringClass,
                    MergedAnnotations.SearchStrategy.DIRECT,
                    RepeatableContainers.none()
            )
            Set<String> declared = new LinkedHashSet<>()
            for (Annotation annotation : declaringClass.declaredAnnotations) {
                declared.add(annotation.annotationType().name)
            }
            this.declaredAnnotationTypes = Collections.unmodifiableSet(declared)
        }

        @Override
        String[] getInterfaceNames() {
            isDirectParserCall('processInterfaces') ? EMPTY_STRING_ARRAY : delegate.interfaceNames
        }

        @Override
        Set<String> getAnnotationTypes() {
            isDirectParserCall('collectImports') ? declaredAnnotationTypes : delegate.annotationTypes
        }

        @Override
        MergedAnnotations getAnnotations() {
            isDirectParserCall('doProcessConfigurationClass') ? filteredAnnotations : delegate.annotations
        }

        @Override
        boolean isAnnotated(String annotationName) {
            if (SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS.contains(annotationName) &&
                    isDirectParserCall('doProcessConfigurationClass')) {
                return false
            }
            delegate.isAnnotated(annotationName)
        }

        @Override
        boolean hasAnnotation(String annotationName) {
            if (SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS.contains(annotationName) &&
                    isDirectParserCall('doProcessConfigurationClass')) {
                return false
            }
            delegate.hasAnnotation(annotationName)
        }

        @Override
        boolean hasMetaAnnotation(String metaAnnotationName) {
            if (SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS.contains(metaAnnotationName) &&
                    isDirectParserCall('doProcessConfigurationClass')) {
                return false
            }
            delegate.hasMetaAnnotation(metaAnnotationName)
        }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName) {
            if (SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS.contains(annotationName) &&
                    isDirectParserCall('doProcessConfigurationClass')) {
                return null
            }
            if (Import.name == annotationName && isDirectParserCall('collectImports')) {
                return directImportAttributes(false)
            }
            delegate.getAnnotationAttributes(annotationName)
        }

        @Override
        Map<String, Object> getAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            if (SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS.contains(annotationName) &&
                    isDirectParserCall('doProcessConfigurationClass')) {
                return null
            }
            if (Import.name == annotationName && isDirectParserCall('collectImports')) {
                return directImportAttributes(classValuesAsString)
            }
            delegate.getAnnotationAttributes(annotationName, classValuesAsString)
        }

        private Map<String, Object> directImportAttributes(boolean classValuesAsString) {
            MergedAnnotation<Import> directImport = directAnnotations.get(
                    Import, null, MergedAnnotationSelectors.firstDirectlyDeclared())
            directImport.present
                    ? directImport.asAnnotationAttributes(MergedAnnotation.Adapt.values(classValuesAsString, true))
                    : null
        }

        @Override
        MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName) {
            if (SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS.contains(annotationName) &&
                    isDirectParserCall('doProcessConfigurationClass')) {
                return null
            }
            delegate.getAllAnnotationAttributes(annotationName)
        }

        @Override
        MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            if (SUPPRESSED_TEST_DISCOVERY_ANNOTATIONS.contains(annotationName) &&
                    isDirectParserCall('doProcessConfigurationClass')) {
                return null
            }
            delegate.getAllAnnotationAttributes(annotationName, classValuesAsString)
        }

        @Override
        boolean hasAnnotatedMethods(String annotationName) {
            if (Bean.name == annotationName && isDirectParserCall('retrieveBeanMethodMetadata')) {
                return false
            }
            delegate.hasAnnotatedMethods(annotationName)
        }

        @Override
        Set<MethodMetadata> getAnnotatedMethods(String annotationName) {
            if (Bean.name == annotationName && isDirectParserCall('retrieveBeanMethodMetadata')) {
                return Collections.emptySet()
            }
            delegate.getAnnotatedMethods(annotationName)
        }
    }

    private static class FilteredMergedAnnotations implements MergedAnnotations {

        private final MergedAnnotations delegate
        private final Set<String> excludedTypes

        FilteredMergedAnnotations(MergedAnnotations delegate, Set<String> excludedTypes) {
            this.delegate = delegate
            this.excludedTypes = excludedTypes
        }

        @Override
        <A extends Annotation> boolean isPresent(Class<A> annotationType) {
            !excludedTypes.contains(annotationType.name) && delegate.isPresent(annotationType)
        }

        @Override
        boolean isPresent(String annotationType) {
            !excludedTypes.contains(annotationType) && delegate.isPresent(annotationType)
        }

        @Override
        <A extends Annotation> boolean isDirectlyPresent(Class<A> annotationType) {
            !excludedTypes.contains(annotationType.name) && delegate.isDirectlyPresent(annotationType)
        }

        @Override
        boolean isDirectlyPresent(String annotationType) {
            !excludedTypes.contains(annotationType) && delegate.isDirectlyPresent(annotationType)
        }

        @Override
        <A extends Annotation> MergedAnnotation<A> get(Class<A> annotationType) {
            excludedTypes.contains(annotationType.name) ? MergedAnnotation.missing() : delegate.get(annotationType)
        }

        @Override
        <A extends Annotation> MergedAnnotation<A> get(
                Class<A> annotationType, Predicate<? super MergedAnnotation<A>> predicate) {
            excludedTypes.contains(annotationType.name) ? MergedAnnotation.missing() : delegate.get(annotationType, predicate)
        }

        @Override
        <A extends Annotation> MergedAnnotation<A> get(
                Class<A> annotationType,
                Predicate<? super MergedAnnotation<A>> predicate,
                MergedAnnotationSelector<A> selector) {
            excludedTypes.contains(annotationType.name)
                    ? MergedAnnotation.missing() : delegate.get(annotationType, predicate, selector)
        }

        @Override
        <A extends Annotation> MergedAnnotation<A> get(String annotationType) {
            excludedTypes.contains(annotationType) ? MergedAnnotation.missing() : delegate.get(annotationType)
        }

        @Override
        <A extends Annotation> MergedAnnotation<A> get(
                String annotationType, Predicate<? super MergedAnnotation<A>> predicate) {
            excludedTypes.contains(annotationType) ? MergedAnnotation.missing() : delegate.get(annotationType, predicate)
        }

        @Override
        <A extends Annotation> MergedAnnotation<A> get(
                String annotationType,
                Predicate<? super MergedAnnotation<A>> predicate,
                MergedAnnotationSelector<A> selector) {
            excludedTypes.contains(annotationType)
                    ? MergedAnnotation.missing() : delegate.get(annotationType, predicate, selector)
        }

        @Override
        <A extends Annotation> Stream<MergedAnnotation<A>> stream(Class<A> annotationType) {
            excludedTypes.contains(annotationType.name) ? Stream.empty() : delegate.stream(annotationType)
        }

        @Override
        <A extends Annotation> Stream<MergedAnnotation<A>> stream(String annotationType) {
            excludedTypes.contains(annotationType) ? Stream.empty() : delegate.stream(annotationType)
        }

        @Override
        Stream<MergedAnnotation<Annotation>> stream() {
            delegate.stream().filter { MergedAnnotation<Annotation> annotation ->
                !excludedTypes.contains(annotation.type.name)
            }
        }

        @Override
        Iterator<MergedAnnotation<Annotation>> iterator() {
            stream().iterator()
        }
    }

    private static class ClassMetadataReader implements MetadataReader {

        private final Resource resource
        private final AnnotationMetadata annotationMetadata

        ClassMetadataReader(Class<?> targetClass, AnnotationMetadata annotationMetadata) {
            this.resource = new DescriptiveResource(targetClass.name)
            this.annotationMetadata = annotationMetadata
        }

        @Override
        Resource getResource() {
            resource
        }

        @Override
        ClassMetadata getClassMetadata() {
            annotationMetadata
        }

        @Override
        AnnotationMetadata getAnnotationMetadata() {
            annotationMetadata
        }
    }

    private static class TestImportMetadataReaderFactory implements MetadataReaderFactory {

        private final MetadataReaderFactory delegate
        private final Map<String, Class<?>> testHierarchyByName
        private final ClassLoader fallbackClassLoader

        TestImportMetadataReaderFactory(
                MetadataReaderFactory delegate,
                Map<String, Class<?>> testHierarchyByName,
                ClassLoader fallbackClassLoader) {
            this.delegate = delegate
            this.testHierarchyByName = testHierarchyByName
            this.fallbackClassLoader = fallbackClassLoader
        }

        @Override
        ResourceLoader getResourceLoader() {
            delegate.resourceLoader
        }

        @Override
        MetadataReader getMetadataReader(String className) throws IOException {
            Class<?> hierarchyClass = testHierarchyByName[className]
            if (hierarchyClass != null) {
                return new ClassMetadataReader(hierarchyClass, new TestImportSourceMetadata(hierarchyClass))
            }
            try {
                return delegate.getMetadataReader(className)
            }
            catch (FileNotFoundException ex) {
                if (fallbackClassLoader != null) {
                    try {
                        Class<?> loaded = ClassUtils.forName(className, fallbackClassLoader)
                        return new ClassMetadataReader(loaded, AnnotationMetadata.introspect(loaded))
                    }
                    catch (ClassNotFoundException | LinkageError ignored) {
                        // Fall through and rethrow the original missing-resource error
                    }
                }
                throw ex
            }
        }

        @Override
        MetadataReader getMetadataReader(Resource resource) throws IOException {
            MetadataReader reader = delegate.getMetadataReader(resource)
            Class<?> hierarchyClass = testHierarchyByName[reader.classMetadata.className]
            hierarchyClass != null
                    ? new ClassMetadataReader(hierarchyClass, new TestImportSourceMetadata(hierarchyClass))
                    : reader
        }
    }

    /**
     * Registered immediately ahead of the test class so the pre-import bean snapshot is captured at
     * definition-loading time, after configuration-parsing {@code @ComponentScan} passes have completed
     * across all configurations, and before the test's imported configurations and registrars run.
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @Configuration(proxyBeanMethods = false)
    @Import(BeforeTestImportsRegistrar)
    static class BeforeTestImports {
    }

    static class BeforeTestImportsRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            if (!registry.containsBeanDefinition(AFTER_TEST_IMPORTS_BEAN_NAME)) {
                return
            }
            BeanDefinition afterDefinition = registry.getBeanDefinition(AFTER_TEST_IMPORTS_BEAN_NAME)
            int round = (Integer) (afterDefinition.getAttribute(CURRENT_ROUND_ATTRIBUTE) ?: 1)
            int nextRound = round + 1
            String nextStartName = ROUND_START_PREFIX + nextRound
            if (!registry.containsBeanDefinition(nextStartName)) {
                registry.registerBeanDefinition(
                        nextStartName,
                        new RoundMarkerBeanDefinition(BeforeTestImports, BeforeTestImports.name + '$Round' + nextRound, false)
                )
            }
            Map<String, BeanDefinition> before = [:]
            for (String name : registry.beanDefinitionNames) {
                before[name] = registry.getBeanDefinition(name)
            }
            afterDefinition.setAttribute(BEFORE_TEST_BEANS_ATTRIBUTE, before)
        }
    }

    /**
     * Registered immediately after the test class and ahead of the test's own configuration classes to
     * mark bean definitions added or replaced by the test's imports (including configurations discovered
     * by Spring in subsequent rounds from registrar registrations) with {@link #DECLARED_BY_TEST}.
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @Configuration(proxyBeanMethods = false)
    @Import(AfterTestImportsRegistrar)
    static class AfterTestImports {
    }

    private static boolean isTestImportMarkerBeanName(String name) {
        name == BEFORE_TEST_IMPORTS_BEAN_NAME ||
                name == TEST_IMPORTS_BEAN_NAME ||
                name == AFTER_TEST_IMPORTS_BEAN_NAME ||
                name.startsWith(ROUND_START_PREFIX) ||
                name.startsWith(ROUND_END_PREFIX)
    }

    private static ActiveTestImportAnalysis analyzeActiveTestImports(BeanDefinitionRegistry registry) {
        BeanDefinition testImportsDef = registry.getBeanDefinition(TEST_IMPORTS_BEAN_NAME)
        if (!(testImportsDef instanceof AbstractBeanDefinition) || !((AbstractBeanDefinition) testImportsDef).hasBeanClass()) {
            return null
        }
        Class<?> testClass = ((AbstractBeanDefinition) testImportsDef).beanClass
        Set<String> registeredConfigClasses = new HashSet<>()
        for (String name : registry.beanDefinitionNames) {
            if (isTestImportMarkerBeanName(name)) {
                continue
            }
            BeanDefinition definition = registry.getBeanDefinition(name)
            if (definition.factoryMethodName == null && definition.beanClassName != null) {
                registeredConfigClasses.add(definition.beanClassName)
            }
        }

        Set<String> activeConfigClassNames = new LinkedHashSet<>()
        Set<Class<?>> visitedActive = new LinkedHashSet<>()
        Queue<Class<?>> activeQueue = new ArrayDeque<>()
        boolean hasActiveOpaqueImport = false
        boolean hasActiveRegistrar = false

        visitedActive.add(testClass)
        activeQueue.add(testClass)
        while (!activeQueue.isEmpty()) {
            Class<?> current = activeQueue.poll()
            boolean isRootTest = current.is(testClass)
            try {
                MergedAnnotations annotations = MergedAnnotations.from(
                        current, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY)
                if (!isRootTest && (annotations.isPresent(ComponentScan) ||
                        annotations.isPresent(ComponentScans) ||
                        annotations.isPresent(ImportResource))) {
                    hasActiveOpaqueImport = true
                }
                List<Class<?>> importedTargets = collectImportedClasses(current)
                if (importedTargets == null) {
                    hasActiveOpaqueImport = true
                } else {
                    for (Class<?> target : importedTargets) {
                        if (ImportSelector.isAssignableFrom(target)) {
                            hasActiveOpaqueImport = true
                        } else if (BeanRegistrar.isAssignableFrom(target) ||
                                ImportBeanDefinitionRegistrar.isAssignableFrom(target)) {
                            hasActiveRegistrar = true
                        } else if (registeredConfigClasses.contains(target.name)) {
                            activeConfigClassNames.add(target.name)
                            if (visitedActive.add(target)) {
                                activeQueue.add(target)
                            }
                        }
                    }
                }
                if (!isRootTest && annotations.isPresent(Component)) {
                    for (Class<?> member : declaredMemberClassesOf(current)) {
                        if (registeredConfigClasses.contains(member.name)) {
                            activeConfigClassNames.add(member.name)
                            if (visitedActive.add(member)) {
                                activeQueue.add(member)
                            }
                        }
                    }
                }
            }
            catch (TypeNotPresentException | LinkageError ignored) {
                hasActiveOpaqueImport = true
            }
        }

        new ActiveTestImportAnalysis(
                activeConfigClassNames,
                hasActiveOpaqueImport,
                hasActiveRegistrar
        )
    }

    private static List<Class<?>> collectImportedClasses(Class<?> rootClass) {
        Set<Class<?>> imported = new LinkedHashSet<>()
        Set<Class<?>> visited = new HashSet<>()
        try {
            // Both TestImportSourceMetadata (for the test class hierarchy) and Spring's ASM-based
            // SimpleAnnotationMetadata (used by ConfigurationClassParser for every @Import target)
            // inspect only directly declared annotations at each class/superclass level rather than
            // reflective @Inherited annotations from superclasses.
            for (Class<?> current = rootClass;
                 current != null && current != Object && !current.name.startsWith('java.');
                 current = current.superclass) {
                collectImportsFromSource(current, imported, visited)
            }
        }
        catch (TypeNotPresentException | LinkageError ignored) {
            return null
        }
        new ArrayList<>(imported)
    }

    // Mirrors Spring's ConfigurationClassParser.collectImports: walk interfaces and locally
    // declared annotations recursively, selecting one merged @Import per level via
    // firstDirectlyDeclared() so direct @Import and composed @AliasFor precedence match Spring.
    private static void collectImportsFromSource(
            Class<?> sourceClass, Set<Class<?>> imported, Set<Class<?>> visited) {
        if (!visited.add(sourceClass)) {
            return
        }
        for (Class<?> iface : sourceClass.interfaces) {
            collectImportsFromSource(iface, imported, visited)
        }
        for (Annotation declared : sourceClass.declaredAnnotations) {
            Class<? extends Annotation> annotationType = declared.annotationType()
            if (annotationType != Import && !annotationType.name.startsWith('java.lang.annotation.')) {
                collectImportsFromSource(annotationType, imported, visited)
            }
        }
        MergedAnnotation<Import> directImport = MergedAnnotations.from(
                sourceClass, MergedAnnotations.SearchStrategy.DIRECT, RepeatableContainers.none())
                .get(Import, null, MergedAnnotationSelectors.firstDirectlyDeclared())
        if (directImport.present) {
            for (Class<?> value : directImport.getClassArray('value')) {
                imported.add(value)
            }
        }
    }

    private static List<Class<?>> declaredMemberClassesOf(Class<?> type) {
        List<Class<?>> members = []
        for (Class<?> current = type;
             current != null && current != Object && !current.name.startsWith('java.');
             current = current.superclass) {
            try {
                for (Class<?> member : current.declaredClasses) {
                    members.add(member)
                }
            }
            catch (LinkageError ignored) {
                // Skip member discovery when an optional nested class cannot be linked
            }
        }
        members
    }

    /**
     * Static reachability summary of Round-1 test {@code @Import} targets used to avoid marking
     * definitions loaded solely through a non-test importer when a conditional test import is
     * skipped. When any active test import is dynamic ({@code ImportSelector},
     * {@code @ComponentScan}, or {@code @ImportResource}), {@code hasActiveOpaqueImport} is
     * {@code true} and Round-1 bracket filtering falls back conservatively so dynamically selected
     * test beans are never dropped. Similarly, when an active test import registers a
     * {@code BeanRegistrar} or {@code ImportBeanDefinitionRegistrar} ({@code hasActiveRegistrar}),
     * {@code @Bean} factory-method definitions are still filtered by their owning configuration
     * class while programmatic definitions without {@code @Bean} metadata fall back conservatively
     * because Spring's {@code BeanDefinitionRegistry} does not record which registrar created them.
     */
    private static class ActiveTestImportAnalysis {

        private static final String SCOPED_PROXY_FACTORY_BEAN = 'org.springframework.aop.scope.ScopedProxyFactoryBean'

        private final Set<String> activeConfigClassNames
        private final boolean hasActiveOpaqueImport
        private final boolean hasActiveRegistrar

        ActiveTestImportAnalysis(
                Set<String> activeConfigClassNames,
                boolean hasActiveOpaqueImport,
                boolean hasActiveRegistrar) {
            this.activeConfigClassNames = activeConfigClassNames
            this.hasActiveOpaqueImport = hasActiveOpaqueImport
            this.hasActiveRegistrar = hasActiveRegistrar
        }

        boolean allTestImportsSkipped() {
            !hasActiveOpaqueImport && !hasActiveRegistrar && activeConfigClassNames.isEmpty()
        }

        boolean isSkippedOnlyDefinition(BeanDefinition definition, BeanDefinitionRegistry registry) {
            if (hasActiveOpaqueImport) {
                return false
            }
            if (definition instanceof AnnotatedBeanDefinition &&
                    ((AnnotatedBeanDefinition) definition).factoryMethodMetadata != null &&
                    (!hasActiveRegistrar || !(definition instanceof AnnotatedGenericBeanDefinition))) {
                String ownerClass = owningConfigurationClass((AnnotatedBeanDefinition) definition, registry)
                return ownerClass != null && !activeConfigClassNames.contains(ownerClass)
            }
            if (hasActiveRegistrar) {
                return false
            }
            !(definition.factoryMethodName == null &&
                    definition.beanClassName != null &&
                    activeConfigClassNames.contains(definition.beanClassName)) &&
                    !isActiveScopedProxy(definition, registry)
        }

        private boolean isActiveScopedProxy(BeanDefinition definition, BeanDefinitionRegistry registry) {
            if (definition.beanClassName != SCOPED_PROXY_FACTORY_BEAN) {
                return false
            }
            Object targetBeanName = definition.propertyValues.get('targetBeanName')
            if (!(targetBeanName instanceof String) || !registry.containsBeanDefinition((String) targetBeanName)) {
                return false
            }
            BeanDefinition target = registry.getBeanDefinition((String) targetBeanName)
            if (target instanceof AnnotatedBeanDefinition &&
                    ((AnnotatedBeanDefinition) target).factoryMethodMetadata != null) {
                String ownerClass = owningConfigurationClass((AnnotatedBeanDefinition) target, registry)
                return ownerClass != null && activeConfigClassNames.contains(ownerClass)
            }
            target.beanClassName != null && activeConfigClassNames.contains(target.beanClassName)
        }

        private static String owningConfigurationClass(
                AnnotatedBeanDefinition definition, BeanDefinitionRegistry registry) {
            String metadataClass = definition.metadata?.className
            if (metadataClass != null) {
                return metadataClass
            }
            String factoryName = definition.factoryBeanName
            if (factoryName != null && registry.containsBeanDefinition(factoryName)) {
                return registry.getBeanDefinition(factoryName).beanClassName
            }
            definition.beanClassName
        }
    }

    static class AfterTestImportsRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            if (!registry.containsBeanDefinition(AFTER_TEST_IMPORTS_BEAN_NAME)) {
                return
            }
            BeanDefinition afterDefinition = registry.getBeanDefinition(AFTER_TEST_IMPORTS_BEAN_NAME)
            Map<String, BeanDefinition> before =
                    (Map<String, BeanDefinition>) afterDefinition.getAttribute(BEFORE_TEST_BEANS_ATTRIBUTE)
            afterDefinition.removeAttribute(BEFORE_TEST_BEANS_ATTRIBUTE)
            if (before == null) {
                return
            }
            int round = (Integer) (afterDefinition.getAttribute(CURRENT_ROUND_ATTRIBUTE) ?: 1)
            ActiveTestImportAnalysis activeImports = null
            if (round == 1) {
                if (!registry.containsBeanDefinition(TEST_IMPORTS_BEAN_NAME)) {
                    return
                }
                activeImports = analyzeActiveTestImports(registry)
                if (activeImports != null && activeImports.allTestImportsSkipped()) {
                    return
                }
            }
            boolean hasPotentialConfigurationCandidates = false
            for (String name : registry.beanDefinitionNames) {
                BeanDefinition definition = registry.getBeanDefinition(name)
                if (!before[name].is(definition)) {
                    if (activeImports != null && activeImports.isSkippedOnlyDefinition(definition, registry)) {
                        continue
                    }
                    definition.setAttribute(DECLARED_BY_TEST, Boolean.TRUE)
                    if (definition.factoryMethodName == null && definition.beanClassName != null) {
                        hasPotentialConfigurationCandidates = true
                    }
                }
            }
            if (hasPotentialConfigurationCandidates) {
                int nextRound = round + 1
                String nextStartName = ROUND_START_PREFIX + nextRound
                BeanDefinition nextStart = registry.containsBeanDefinition(nextStartName)
                        ? registry.getBeanDefinition(nextStartName) : null
                if (nextStart instanceof RoundMarkerBeanDefinition) {
                    afterDefinition.setAttribute(CURRENT_ROUND_ATTRIBUTE, nextRound)
                    ((RoundMarkerBeanDefinition) nextStart).activate()
                    registry.registerBeanDefinition(
                            ROUND_END_PREFIX + nextRound,
                            new RoundMarkerBeanDefinition(AfterTestImports, AfterTestImports.name + '$Round' + nextRound, true)
                    )
                }
            }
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

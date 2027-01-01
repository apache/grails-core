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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.BeanRegistryAdapter;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.convert.support.ConfigurableConversionService;
import org.springframework.core.env.AbstractEnvironment;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.metrics.StartupStep;
import org.springframework.util.ClassUtils;

import grails.core.DefaultGrailsApplication;
import grails.core.GrailsApplication;
import grails.core.GrailsApplicationClass;
import grails.plugins.DefaultGrailsPluginManager;
import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import grails.util.Environment;
import grails.util.Holders;
import org.apache.grails.core.plugins.PluginConditionEvaluationReporter;
import org.apache.grails.core.plugins.PluginDiscovery;
import org.grails.config.PropertySourcesConfig;

/**
 * Runs the plugin bean-registration phase of the Grails lifecycle <em>before</em> Spring Boot's
 * auto-configuration is processed, so that beans contributed by plugins through their
 * {@code beanRegistrar()} are already present in the registry when Boot evaluates its
 * {@code @ConditionalOnMissingBean} guards — auto-configured defaults then back off in favour of the
 * plugin beans, without any override or removal afterwards. A registrar applied here can register a
 * {@link org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor} that is
 * {@link org.springframework.core.PriorityOrdered}: Spring runs it after this phase and still ahead of
 * the configuration classes, so the definitions it registers are visible to the same guards.
 *
 * <p>It runs for a Grails application only: {@link GrailsPluginLifecycleInitializer} is registered for
 * every Spring Boot application that has grails-core on its class path, and this phase stands down
 * unless {@link grails.boot.GrailsApp} launched the application or one of the context's sources is a
 * {@link GrailsApplicationClass}. A Spring Boot application
 * using a Grails library - GSP for its views, say - gets that library's auto-configuration and nothing
 * else: no plugin manager, no {@link GrailsApplication}, and no beans from plugins it never asked for.
 *
 * <p>It is added to the context programmatically (see {@link GrailsPluginLifecycleInitializer}), so its
 * {@code postProcessBeanDefinitionRegistry} runs ahead of Boot's {@code ConfigurationClassPostProcessor}
 * (which expands the {@code @AutoConfiguration} imports). Manually-added
 * {@code BeanDefinitionRegistryPostProcessor}s always run before registry-discovered ones; Spring does
 * not sort manually-added post-processors by {@code getOrder()}, so this class deliberately does not
 * implement {@code PriorityOrdered}.
 *
 * <p>This phase builds the one true {@link GrailsApplication} and {@link GrailsPluginManager}: plugins
 * are discovered via the promoted {@link PluginDiscovery} singleton and instantiated exactly once.
 * Artefact discovery also happens here, mirroring
 * {@code GrailsApplicationPostProcessor.performGrailsInitializationSequence()}, because core plugins
 * (controllers, services, interceptors) iterate {@code grailsApplication} artefacts to register
 * their beans. Application classes are resolved from the source classes stashed by
 * {@link grails.boot.GrailsApp} (see {@link #APPLICATION_SOURCE_CLASSES_BEAN_NAME}) and scanned with the
 * same logic {@link GrailsAutoConfiguration#classes()} uses; an application {@code GrailsApp} did not
 * start has its sources read from the context instead.
 *
 * <p>Once complete, the {@code grailsApplication} and {@code pluginManager} singletons are promoted to
 * the bean factory together with the {@link #EARLY_REGISTRATION_COMPLETE_BEAN_NAME} marker, so
 * {@link GrailsApplicationPostProcessor} reuses them instead of rebuilding and skips the plugin bean
 * registration already performed.
 *
 * <p>In a parent/child context hierarchy, such as {@link grails.boot.GrailsAppBuilder} builds, exactly one
 * context is the Grails application. The lifecycle keeps state that is JVM-wide — {@link Holders}, the
 * {@link Environment#isInitializing() initializing} flag, the shutdown operations — which a second
 * application in the same hierarchy would overwrite and then clear when it closed, so a context whose
 * parent chain already holds a {@code grailsApplication} refuses to start as another one. The other
 * contexts of the hierarchy are plain Spring contexts and reach the Grails beans through their parent.
 *
 * @since 8.0
 */
public class GrailsEarlyPluginRegistrationPostProcessor
        implements BeanDefinitionRegistryPostProcessor, ApplicationListener<ContextRefreshedEvent> {

    /**
     * Name of the {@code Class[]} singleton under which {@link grails.boot.GrailsApp} stashes the
     * application source classes so this phase can perform early artefact discovery.
     */
    public static final String APPLICATION_SOURCE_CLASSES_BEAN_NAME = "grailsApplicationSourceClasses";

    /**
     * Name of the marker singleton registered once this phase has completed, checked by
     * {@link GrailsApplicationPostProcessor} to reuse the promoted singletons and skip the
     * already-performed lifecycle steps. Always checked on the local bean factory only.
     */
    public static final String EARLY_REGISTRATION_COMPLETE_BEAN_NAME = "grailsEarlyPluginRegistrationComplete";

    private static final Logger LOG = LoggerFactory.getLogger(GrailsEarlyPluginRegistrationPostProcessor.class);

    private final ConfigurableApplicationContext applicationContext;

    public GrailsEarlyPluginRegistrationPostProcessor(ConfigurableApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        // Check the LOCAL singleton only — a parent context's discovery must not cause us to re-run
        // the early phase in a child context (containsBean/getBean would delegate to the parent).
        Object discovery = applicationContext.getBeanFactory().getSingleton(PluginDiscovery.BEAN_NAME);
        if (!(discovery instanceof PluginDiscovery pluginDiscovery)) {
            // No plugin discovery promoted to this context (e.g. unit-test slice) — nothing to do.
            return;
        }

        // Two things make a context a Grails application: GrailsApp launched it, which it records by
        // stashing the sources it was given, or one of its sources is a Grails application class.
        // This initializer is registered for every Spring Boot application with grails-core on its
        // class path, and the plugin lifecycle is not something the rest of them asked for: it would
        // contribute a GrailsApplication, a plugin manager and the beans of every plugin found, over
        // the top of whatever the libraries they did ask for auto-configure for themselves.
        boolean launchedByGrails =
                applicationContext.getBeanFactory().getSingleton(APPLICATION_SOURCE_CLASSES_BEAN_NAME) != null;
        Class<?>[] applicationSources = resolveApplicationSourceClasses(registry);
        if (!launchedByGrails && !containsApplicationClass(applicationSources)) {
            LOG.debug("Not a Grails application — the plugin lifecycle does not run for this context");
            return;
        }
        ApplicationContext parent = applicationContext.getParent();
        if (parent != null && parent.containsBean(GrailsApplication.APPLICATION_ID)) {
            throw new IllegalStateException("A Grails application already exists in the parent hierarchy of this context. " +
                    "Only one context in a hierarchy can be the Grails application; the other contexts share its beans " +
                    "through their parent, so leave the Grails application class out of their sources.");
        }

        // The initializing flag is a system property, so a leak on failure poisons every subsequent
        // context in the same JVM (test forks especially). Reset it if anything below throws; the
        // success path leaves it set and resets on refresh via the listener added at the end.
        ApplicationStartup startup = applicationContext.getApplicationStartup();
        Environment.setInitializing(true);
        try {
            PluginConditionEvaluationReporter.record(applicationContext.getBeanFactory(), pluginDiscovery);
            DefaultGrailsApplication grailsApplication = new DefaultGrailsApplication();
            grailsApplication.setConfig(buildConfig());
            grailsApplication.setApplicationContext(applicationContext);
            grailsApplication.setMainContext(applicationContext);

            DefaultGrailsPluginManager pluginManager = new DefaultGrailsPluginManager(grailsApplication, pluginDiscovery);
            StartupStep loadStep = startup.start("grails.plugins.load");
            try {
                pluginManager.loadPlugins();
                loadStep.tag("count", String.valueOf(pluginManager.getAllPlugins().length));
            }
            finally {
                loadStep.end();
            }
            pluginManager.setApplicationContext(applicationContext);

            grailsApplication.initialise();
            // register plugin provided classes first, this gives the opportunity
            // for application classes to override those provided by a plugin
            pluginManager.registerProvidedArtefacts(grailsApplication);
            registerApplicationArtefacts(grailsApplication, applicationSources);
            // the source-classes stash has been consumed; drop it so it does not linger as an
            // autowire-by-type candidate for the life of the context
            if (applicationContext.getBeanFactory() instanceof DefaultSingletonBeanRegistry singletonRegistry) {
                singletonRegistry.destroySingleton(APPLICATION_SOURCE_CLASSES_BEAN_NAME);
            }

            GrailsConversionServiceConverters.registerOnBeanFactory(applicationContext.getBeanFactory());
            StartupStep registrarsStep = startup.start("grails.plugins.registrars");
            try {
                applyBeanRegistrars(pluginManager, registry, applicationContext.getBeanFactory(),
                        applicationContext.getEnvironment());
            }
            finally {
                registrarsStep.end();
            }

            ConfigurableListableBeanFactory beanFactory = applicationContext.getBeanFactory();
            beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID, grailsApplication);
            beanFactory.registerSingleton(GrailsPluginManager.BEAN_NAME, pluginManager);
            beanFactory.registerSingleton(EARLY_REGISTRATION_COMPLETE_BEAN_NAME, Boolean.TRUE);
            Holders.setGrailsApplication(grailsApplication);

            // GrailsApplicationPostProcessor resets the initializing flag on refresh, but it is not
            // present in every context that runs this phase — reset here as well so the flag does not
            // leak once the context is up.
            applicationContext.addApplicationListener(this);
        }
        catch (RuntimeException | Error e) {
            Environment.setInitializing(false);
            throw e;
        }
    }

    /**
     * Applies the {@link BeanRegistrar} exposed by each enabled plugin in plugin order, using the
     * same adapter Spring uses for {@code GenericApplicationContext.register(BeanRegistrar...)}.
     * A plugin applied later replaces a bean of the same name that an earlier plugin registered —
     * including when an earlier plugin registers through a highest-precedence
     * {@link BeanDefinitionRegistryPostProcessor} and a later plugin registers directly — and
     * post-processors registered by registrars are discovered by Spring in this registration order.
     */
    public static void applyBeanRegistrars(
            GrailsPluginManager pluginManager,
            BeanDefinitionRegistry registry,
            ConfigurableListableBeanFactory beanFactory,
            org.springframework.core.env.Environment environment) {
        Map<String, BeanDefinition> previous = new LinkedHashMap<>();
        for (String name : registry.getBeanDefinitionNames()) {
            previous.put(name, registry.getBeanDefinition(name));
        }
        // Spring runs the highest-precedence registry processors in registration order. At each
        // boundary replay just the direct definitions displaced by earlier deferred registrations.
        // Leave the processors themselves to Spring for normal instantiation and factory callbacks.
        Map<String, BeanDefinition> pending = null;
        for (GrailsPlugin plugin : pluginManager.getAllPlugins()) {
            if (!plugin.supportsCurrentScopeAndEnvironment()) {
                continue;
            }
            BeanRegistrar registrar = plugin.getBeanRegistrar();
            if (registrar == null) {
                continue;
            }
            new BeanRegistryAdapter(registry, beanFactory, environment, registrar.getClass()).register(registrar);
            boolean deferred = false;
            for (String name : registry.getBeanDefinitionNames()) {
                BeanDefinition definition = registry.getBeanDefinition(name);
                if (previous.put(name, definition) == definition) {
                    continue;
                }
                Class<?> type = definition.getResolvableType().resolve();
                if (type != null && BeanDefinitionRegistryPostProcessor.class.isAssignableFrom(type)) {
                    deferred = true;
                }
                else if (pending != null) {
                    pending.put(name, definition);
                }
            }
            if (deferred) {
                DirectDefinitions direct = new DirectDefinitions(new LinkedHashMap<>());
                pending = direct.definitions();
                RootBeanDefinition boundary = new RootBeanDefinition(DirectDefinitions.class, () -> direct);
                boundary.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);
                // AOT writes the resulting definitions. The callback captures this registry's
                // definitions and must never be recreated in the generated application.
                boundary.setAttribute(BeanRegistrationAotProcessor.IGNORE_REGISTRATION_ATTRIBUTE, Boolean.TRUE);
                String name = DirectDefinitions.class.getName() + "." + plugin.getName();
                registry.registerBeanDefinition(name, boundary);
                previous.put(name, boundary);
            }
        }
    }

    private record DirectDefinitions(Map<String, BeanDefinition> definitions)
            implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

        @Override
        public int getOrder() {
            return HIGHEST_PRECEDENCE;
        }

        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
            definitions.forEach((name, definition) -> {
                if (!registry.containsBeanDefinition(name) || registry.getBeanDefinition(name) != definition) {
                    registry.registerBeanDefinition(name, definition);
                }
            });
            definitions.clear();
        }
    }

    private static boolean containsApplicationClass(Class<?>[] sources) {
        for (Class<?> source : sources) {
            if (GrailsApplicationClass.class.isAssignableFrom(source)) {
                return true;
            }
        }
        return false;
    }

    private void registerApplicationArtefacts(DefaultGrailsApplication grailsApplication, Class<?>[] sources) {
        if (sources.length == 0) {
            LOG.debug("No application source classes available — proceeding without early application artefact discovery");
            return;
        }
        for (Class<?> source : sources) {
            if (!GrailsApplicationClass.class.isAssignableFrom(source)) {
                // non-application sources (plain configuration classes) never contribute artefacts
                continue;
            }
            for (Object applicationClass : scanApplicationSource(source)) {
                grailsApplication.addArtefact((Class<?>) applicationClass);
            }
        }
    }

    /**
     * Resolves the classes that constitute the application for the given source class using the
     * same code path {@code GrailsApplicationPostProcessor} relies on: {@code classes()} invoked
     * on a {@link GrailsAutoConfiguration} instance. This matters because the Grails compiler
     * injects a {@code packageNames()} override into the application class listing every project
     * package, so scanning only the application class's own package would miss artefacts living
     * in other packages. The instance created here is used solely to compute the scan; the
     * lifecycle bean the application interacts with is still created by Spring later.
     */
    private Collection<Class> scanApplicationSource(Class<?> source) {
        if (GrailsAutoConfiguration.class.isAssignableFrom(source)) {
            try {
                GrailsAutoConfiguration application = (GrailsAutoConfiguration) source.getDeclaredConstructor().newInstance();
                application.setApplicationContext(applicationContext);
                return application.classes();
            } catch (Exception | LinkageError e) {
                LOG.warn("Unable to resolve application classes from [{}], falling back to package scan: {}",
                        source.getName(), e.toString());
            }
        }
        return ApplicationArtefactScanner.scanApplicationClasses(source);
    }

    /**
     * Resolves the application source classes to scan for artefacts, preferring the singleton
     * stashed by {@link grails.boot.GrailsApp}. When the stash yields no {@link GrailsApplicationClass}
     * — no stash exists (a plain {@code SpringApplication}), or the application class was supplied as
     * a {@code String} source alongside other {@code Class} sources — any {@link GrailsApplicationClass}
     * is additionally recovered from the registry, where the primary sources are already registered
     * as bean definitions by the time this phase runs.
     */
    private Class<?>[] resolveApplicationSourceClasses(BeanDefinitionRegistry registry) {
        List<Class<?>> sources = new ArrayList<>();
        boolean haveApplicationClass = false;
        Object stashedSources = applicationContext.getBeanFactory().getSingleton(APPLICATION_SOURCE_CLASSES_BEAN_NAME);
        if (stashedSources instanceof Class<?>[] stashed) {
            for (Class<?> source : stashed) {
                sources.add(source);
                if (GrailsApplicationClass.class.isAssignableFrom(source)) {
                    haveApplicationClass = true;
                }
            }
        }
        if (!haveApplicationClass) {
            for (String beanDefinitionName : registry.getBeanDefinitionNames()) {
                String beanClassName = registry.getBeanDefinition(beanDefinitionName).getBeanClassName();
                if (beanClassName == null) {
                    continue;
                }
                try {
                    Class<?> beanClass = ClassUtils.forName(beanClassName, applicationContext.getClassLoader());
                    if (GrailsApplicationClass.class.isAssignableFrom(beanClass) && !sources.contains(beanClass)) {
                        sources.add(beanClass);
                    }
                } catch (ClassNotFoundException | LinkageError ignored) {
                    // not resolvable here — cannot be an application class
                }
            }
        }
        return sources.toArray(new Class<?>[0]);
    }

    /**
     * Builds the {@link PropertySourcesConfig} that backs {@code grailsApplication.config} in this
     * phase, registering the same conversion-service converters ({@link GrailsConversionServiceConverters})
     * that {@code GrailsApplicationPostProcessor.loadApplicationConfig} registers for the main lifecycle.
     * This gives plugin registrars parity when reading config — null-safe navigation of
     * missing paths and {@code String -> Resource} and pattern-expanding {@code Resource[]} coercion —
     * not just scalar {@code getProperty(...)} access.
     */
    private PropertySourcesConfig buildConfig() {
        ConfigurableEnvironment environment = applicationContext.getEnvironment();
        ConfigurableConversionService conversionService = null;
        if (environment instanceof AbstractEnvironment) {
            conversionService = ((AbstractEnvironment) environment).getConversionService();
            GrailsConversionServiceConverters.register(conversionService, applicationContext);
        }
        PropertySourcesConfig config = new PropertySourcesConfig(environment.getPropertySources());
        if (conversionService != null) {
            config.setConversionService(conversionService);
        }
        return config;
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (event.getApplicationContext() == applicationContext) {
            Environment.setInitializing(false);
        }
    }
}

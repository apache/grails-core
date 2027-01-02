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
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.BeanRegistryAdapter;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.convert.support.ConfigurableConversionService;
import org.springframework.core.env.AbstractEnvironment;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.util.ClassUtils;

import grails.core.DefaultGrailsApplication;
import grails.core.GrailsApplication;
import grails.core.GrailsApplicationClass;
import grails.plugins.DefaultGrailsPluginManager;
import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import grails.util.Environment;
import grails.util.Holders;
import org.apache.grails.core.plugins.PluginDiscovery;
import org.grails.config.PropertySourcesConfig;
import org.grails.spring.DefaultRuntimeSpringConfiguration;
import org.grails.spring.RuntimeSpringConfiguration;

/**
 * Runs the plugin bean-registration phase of the Grails lifecycle <em>before</em> Spring Boot's
 * auto-configuration is processed, so that beans contributed by plugins via {@code doWithSpring}
 * are already present in the registry when Boot evaluates its {@code @ConditionalOnMissingBean}
 * guards — auto-configured defaults then back off in favour of the plugin beans, without any
 * override or removal afterwards.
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
 * <p>A context no initializer is applied to - one assembled by hand from the application class, or a
 * Spring Boot application that imports the application class rather than naming it as a source - runs
 * the same phase from {@code GrailsEarlyPluginRegistrationImportSelector}, which
 * {@link GrailsAutoConfiguration} imports, once Spring has read the application's configuration classes
 * and before it reads the auto-configurations. That selector names the application class, which is then
 * a Grails application whatever the sources of the context are.
 *
 * <p>This phase builds the one true {@link GrailsApplication} and {@link GrailsPluginManager}: plugins
 * are discovered via the promoted {@link PluginDiscovery} singleton and instantiated exactly once.
 * Artefact discovery also happens here, mirroring
 * {@code GrailsApplicationPostProcessor.performGrailsInitializationSequence()}, because core plugins
 * (controllers, services, interceptors) iterate {@code grailsApplication} artefacts inside their
 * {@code doWithSpring} closures. Application classes are resolved from the source classes stashed by
 * {@link grails.boot.GrailsApp} (see {@link #APPLICATION_SOURCE_CLASSES_BEAN_NAME}) and scanned with the
 * same logic {@link GrailsAutoConfiguration#classes()} uses; an application {@code GrailsApp} did not
 * start has its sources read from the context instead.
 *
 * <p>With {@link grails.config.Settings#GROOVY_METACLASS_WARMUP}, the Groovy metaclasses of the artefact classes are
 * created on a few threads of their own while this phase goes on (see {@link MetaClassWarmup}), and the application
 * classes are found before the plugins are loaded, unless they are found as below. With
 * {@link grails.config.Settings#CLASS_SCAN_PARALLEL}, the class files of the application are read on a few threads of
 * their own while the plugins are loaded (see {@link ParallelClassScan}), and the application classes are found when
 * that is done, once the plugins are loaded, as without either setting.
 *
 * <p>Once complete, the {@code grailsApplication} and {@code pluginManager} singletons are promoted to
 * the bean factory together with the {@link #EARLY_REGISTRATION_COMPLETE_BEAN_NAME} marker, so
 * {@link GrailsApplicationPostProcessor} reuses them instead of rebuilding and skips the already-drained
 * plugin runtime configuration.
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

    /**
     * The application class whose configuration Spring was reading when the phase was asked for, or
     * {@code null} when the phase runs ahead of every configuration class.
     */
    private final Class<?> importingApplicationClass;

    public GrailsEarlyPluginRegistrationPostProcessor(ConfigurableApplicationContext applicationContext) {
        this(applicationContext, null);
    }

    /**
     * For {@code GrailsEarlyPluginRegistrationImportSelector}, which runs the phase while Spring reads
     * the given application class: the class is one of the application's sources, whether or not the
     * context was given it as one.
     */
    GrailsEarlyPluginRegistrationPostProcessor(ConfigurableApplicationContext applicationContext,
            Class<?> importingApplicationClass) {
        this.applicationContext = applicationContext;
        this.importingApplicationClass = importingApplicationClass;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        PluginDiscovery pluginDiscovery = localPluginDiscovery();
        if (pluginDiscovery == null) {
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
        Environment.setInitializing(true);
        try {
            // with the metaclass warm-up, its threads create the metaclasses of the application classes while the
            // plugins are loaded
            List<Class<?>> applicationClasses = null;
            MetaClassWarmup metaClassWarmup = null;
            if (MetaClassWarmup.isEnabled(applicationContext)) {
                metaClassWarmup = MetaClassWarmup.start(applicationContext);
            }
            // with the parallel class scan, the class files are read on threads of their own while the plugins are
            // loaded, and the warm-up is given each class as it is found
            ParallelClassScan classScan = null;
            if (ParallelClassScan.isEnabled(applicationContext)) {
                classScan = ParallelClassScan.start(applicationContext, applicationSources, metaClassWarmup);
            }
            if (metaClassWarmup != null && classScan == null) {
                applicationClasses = scanApplicationClasses(applicationSources);
                metaClassWarmup.completeApplicationClasses(applicationClasses);
            }

            DefaultGrailsApplication grailsApplication = new DefaultGrailsApplication();
            grailsApplication.setConfig(buildConfig());
            grailsApplication.setApplicationContext(applicationContext);
            grailsApplication.setMainContext(applicationContext);

            DefaultGrailsPluginManager pluginManager = new DefaultGrailsPluginManager(grailsApplication, pluginDiscovery);
            pluginManager.loadPlugins();
            pluginManager.setApplicationContext(applicationContext);

            pluginManager.doArtefactConfiguration();
            grailsApplication.initialise();
            if (metaClassWarmup != null) {
                metaClassWarmup.complete(providedArtefacts(pluginManager));
            }
            // register plugin provided classes first, this gives the opportunity
            // for application classes to override those provided by a plugin
            pluginManager.registerProvidedArtefacts(grailsApplication);
            if (applicationClasses == null) {
                applicationClasses = scanApplicationClasses(applicationSources);
                if (metaClassWarmup != null) {
                    metaClassWarmup.completeApplicationClasses(applicationClasses);
                }
            }
            for (Class<?> applicationClass : applicationClasses) {
                grailsApplication.addArtefact(applicationClass);
            }
            // the source-classes stash has been consumed; drop it so it does not linger as an
            // autowire-by-type candidate for the life of the context
            if (applicationContext.getBeanFactory() instanceof DefaultSingletonBeanRegistry singletonRegistry) {
                singletonRegistry.destroySingleton(APPLICATION_SOURCE_CLASSES_BEAN_NAME);
            }

            RuntimeSpringConfiguration springConfig = new DefaultRuntimeSpringConfiguration();
            pluginManager.doRuntimeConfiguration(springConfig);
            springConfig.registerBeansWithRegistry(registry);
            applyBeanRegistrars(pluginManager, registry);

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
     * Applies the {@link BeanRegistrar} exposed by each enabled plugin through
     * {@link grails.core.GrailsApplicationLifeCycle#beanRegistrar()}, in plugin order, using the
     * same adapter Spring uses for {@code GenericApplicationContext.register(BeanRegistrar...)}.
     * Runs after the {@code doWithSpring} drain so registrar beans win any name conflicts with the
     * deprecated DSL.
     */
    private void applyBeanRegistrars(DefaultGrailsPluginManager pluginManager, BeanDefinitionRegistry registry) {
        String[] activeProfiles = applicationContext.getEnvironment().getActiveProfiles();
        for (GrailsPlugin plugin : pluginManager.getAllPlugins()) {
            if (!plugin.supportsCurrentScopeAndEnvironment() || !plugin.isEnabled(activeProfiles)) {
                continue;
            }
            BeanRegistrar registrar = plugin.getBeanRegistrar();
            if (registrar != null) {
                new BeanRegistryAdapter(registry, applicationContext.getBeanFactory(),
                        applicationContext.getEnvironment(), registrar.getClass()).register(registrar);
            }
        }
    }

    /**
     * The plugin discovery of this context: the singleton {@code SpringApplication}'s bootstrap promotes,
     * or the bean an application that assembles its context by hand registers, which is created here.
     * Only this context's own counts - a parent context's discovery must not make a child run the phase
     * (containsBean/getBean would delegate to the parent).
     */
    private PluginDiscovery localPluginDiscovery() {
        ConfigurableListableBeanFactory beanFactory = applicationContext.getBeanFactory();
        Object discovery = beanFactory.getSingleton(PluginDiscovery.BEAN_NAME);
        if (discovery == null && beanFactory.containsBeanDefinition(PluginDiscovery.BEAN_NAME) &&
                beanFactory.isTypeMatch(PluginDiscovery.BEAN_NAME, PluginDiscovery.class)) {
            discovery = beanFactory.getBean(PluginDiscovery.BEAN_NAME);
        }
        return discovery instanceof PluginDiscovery pluginDiscovery ? pluginDiscovery : null;
    }

    private static boolean containsApplicationClass(Class<?>[] sources) {
        for (Class<?> source : sources) {
            if (GrailsApplicationClass.class.isAssignableFrom(source)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The classes of the application sources that are Grails application classes, in the order they are registered
     * as artefacts.
     */
    private List<Class<?>> scanApplicationClasses(Class<?>[] sources) {
        List<Class<?>> applicationClasses = new ArrayList<>();
        if (sources.length == 0) {
            LOG.debug("No application source classes available — proceeding without early application artefact discovery");
            return applicationClasses;
        }
        for (Class<?> source : sources) {
            if (!GrailsApplicationClass.class.isAssignableFrom(source)) {
                // non-application sources (plain configuration classes) never contribute artefacts
                continue;
            }
            for (Object applicationClass : scanApplicationSource(source)) {
                applicationClasses.add((Class<?>) applicationClass);
            }
        }
        return applicationClasses;
    }

    /**
     * The artefact classes the enabled plugins provide, in the order {@code registerProvidedArtefacts} registers them.
     */
    private List<Class<?>> providedArtefacts(DefaultGrailsPluginManager pluginManager) {
        String[] activeProfiles = applicationContext.getEnvironment().getActiveProfiles();
        List<GrailsPlugin> plugins = new ArrayList<>(Arrays.asList(pluginManager.getAllPlugins()));
        Collections.reverse(plugins);
        List<Class<?>> provided = new ArrayList<>();
        for (GrailsPlugin plugin : plugins) {
            if (plugin.supportsCurrentScopeAndEnvironment() && plugin.isEnabled(activeProfiles)) {
                provided.addAll(Arrays.asList(plugin.getProvidedArtefacts()));
            }
        }
        return provided;
    }

    /**
     * Resolves the classes that constitute the application for the given source class using the
     * same code path {@code GrailsApplicationPostProcessor} relies on: {@code classes()} invoked
     * on a {@link GrailsAutoConfiguration} instance. This matters because the Grails compiler
     * injects a {@code packageNames()} override into the application class listing every project
     * package, so scanning only the application class's own package would miss artefacts living
     * in other packages. The instance created here is used solely to compute the scan; the
     * lifecycle bean the application interacts with is still created by Spring later. What the
     * scan finds is kept until the context is refreshed, so the {@code grailsApplicationPostProcessor}
     * bean method of that bean, which asks {@code classes()} as well, does not read the class files
     * a second time.
     */
    private Collection<Class> scanApplicationSource(Class<?> source) {
        if (GrailsAutoConfiguration.class.isAssignableFrom(source)) {
            try {
                GrailsAutoConfiguration application = (GrailsAutoConfiguration) source.getDeclaredConstructor().newInstance();
                application.setApplicationContext(applicationContext);
                ApplicationClassScanCache.open(applicationContext.getBeanFactory());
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
     * as bean definitions by the time this phase runs. The application class Spring was reading when
     * the phase was asked for is one of them, though it is registered only later when it is imported.
     */
    private Class<?>[] resolveApplicationSourceClasses(BeanDefinitionRegistry registry) {
        List<Class<?>> sources = new ArrayList<>();
        boolean haveApplicationClass = false;
        if (importingApplicationClass != null) {
            sources.add(importingApplicationClass);
            haveApplicationClass = GrailsApplicationClass.class.isAssignableFrom(importingApplicationClass);
        }
        Object stashedSources = applicationContext.getBeanFactory().getSingleton(APPLICATION_SOURCE_CLASSES_BEAN_NAME);
        if (stashedSources instanceof Class<?>[] stashed) {
            for (Class<?> source : stashed) {
                if (sources.contains(source)) {
                    continue;
                }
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
     * This gives {@code doWithSpring} closures parity when reading config — null-safe navigation of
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
            ApplicationClassScanCache.close(applicationContext.getBeanFactory());
        }
    }
}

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
package grails.plugin.springsecurity.rest

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import spock.lang.Specification
import spock.lang.Unroll

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.testing.GrailsUnitTest

/**
 * Pins when the default settings of the Memcached token storage plugin of Spring Security REST are in the security
 * configuration for the code that reads it while the application context is set up, as in Grails 9: from the plugin's
 * {@code doWithSpring} on, beneath the settings of the application. The {@code doWithSpring} of a plugin loaded before
 * it does not see them; the {@code doWithSpring} of a plugin loaded after it, the {@code beanRegistrar()} of every
 * plugin, and the {@code doWithSpring} and {@code beanRegistrar()} of the application do, in an application that
 * {@code GrailsApp} starts and in a context assembled by hand from the application class.
 */
class RestMemcachedDefaultSettingsVisibilitySpec extends Specification {

    static final String GRAILS_APP = 'an application GrailsApp starts'
    static final String HAND_BUILT = 'a context assembled by hand'

    static final String BEFORE_DO_WITH_SPRING = 'the doWithSpring of a plugin loaded before it'
    static final String BEFORE_REGISTRAR = 'the beanRegistrar() of a plugin loaded before it'
    static final String AFTER_DO_WITH_SPRING = 'the doWithSpring of a plugin loaded after it'
    static final String AFTER_REGISTRAR = 'the beanRegistrar() of a plugin loaded after it'
    static final String APPLICATION_DO_WITH_SPRING = 'the doWithSpring of the application'
    static final String APPLICATION_REGISTRAR = 'the beanRegistrar() of the application'

    /** A setting only the plugin's defaults have. */
    static final String DEFAULT_SETTING = 'rest.token.storage.memcached.hosts'

    /** A setting the plugin's defaults have, which the application sets too. */
    static final String APPLICATION_SETTING = 'rest.token.storage.memcached.expiration'

    static final Map<String, Object> SETTINGS = [
            'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
            'grails.plugin.springsecurity.printStatusMessages': false,
            ('grails.plugin.springsecurity.' + APPLICATION_SETTING): 60,
    ] as Map<String, Object>

    /** The plugin's defaults, beneath the application's setting. */
    static final Map<String, Object> DEFAULTS = [(DEFAULT_SETTING): 'localhost:11211', (APPLICATION_SETTING): 60]

    /** The application's setting alone. */
    static final Map<String, Object> APPLICATION_ONLY = [(DEFAULT_SETTING): null, (APPLICATION_SETTING): 60]

    /** What each observer saw: the two settings, or the class of the exception reading the configuration threw. */
    static final Map<String, Object> SEEN = [:]

    AnnotationConfigApplicationContext context

    static void record(String observer) {
        try {
            ConfigObject conf = SpringSecurityUtils.securityConfig
            Map<String, Object> seen = [(DEFAULT_SETTING): setting(conf, DEFAULT_SETTING), (APPLICATION_SETTING): setting(conf, APPLICATION_SETTING)]
            SEEN[observer] = seen
        }
        catch (Exception e) {
            SEEN[observer] = e.class.simpleName
        }
    }

    static Object setting(ConfigObject conf, String name) {
        Object current = conf
        for (String part : name.tokenize('.')) {
            current = current instanceof Map ? ((Map) current).get(part) : null
        }
        (current instanceof ConfigObject && ((ConfigObject) current).isEmpty()) ? null : current
    }

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
        SEEN.clear()
    }

    @Unroll
    void 'in #route, #observer sees #seen'() {
        when:
        start(route, [SpringSecurityCoreGrailsPlugin, SpringSecurityRestGrailsPlugin, SpringSecurityRestMemcachedGrailsPlugin, RestMemcachedLoadedBeforeGrailsPlugin, RestMemcachedLoadedAfterGrailsPlugin])

        then:
        SEEN[observer] == seen

        where:
        route      | observer                   || seen
        GRAILS_APP | BEFORE_DO_WITH_SPRING      || APPLICATION_ONLY
        GRAILS_APP | BEFORE_REGISTRAR           || DEFAULTS
        GRAILS_APP | AFTER_DO_WITH_SPRING       || DEFAULTS
        GRAILS_APP | AFTER_REGISTRAR            || DEFAULTS
        GRAILS_APP | APPLICATION_DO_WITH_SPRING || DEFAULTS
        GRAILS_APP | APPLICATION_REGISTRAR      || DEFAULTS
        HAND_BUILT | BEFORE_DO_WITH_SPRING      || APPLICATION_ONLY
        HAND_BUILT | BEFORE_REGISTRAR           || DEFAULTS
        HAND_BUILT | AFTER_DO_WITH_SPRING       || DEFAULTS
        HAND_BUILT | AFTER_REGISTRAR            || DEFAULTS
        HAND_BUILT | APPLICATION_DO_WITH_SPRING || DEFAULTS
        HAND_BUILT | APPLICATION_REGISTRAR      || DEFAULTS
    }

    @Unroll
    void 'in #route, the observing plugins load before and after the plugin'() {
        when:
        start(route, [SpringSecurityCoreGrailsPlugin, SpringSecurityRestGrailsPlugin, SpringSecurityRestMemcachedGrailsPlugin, RestMemcachedLoadedBeforeGrailsPlugin, RestMemcachedLoadedAfterGrailsPlugin])

        then:
        context.beanFactory.getSingleton(GrailsPluginManager.BEAN_NAME).allPlugins*.name == ['springSecurityCore', 'springSecurityRest', 'restMemcachedLoadedBefore', 'springSecurityRestMemcached', 'restMemcachedLoadedAfter']

        where:
        route << [GRAILS_APP, HAND_BUILT]
    }

    private void start(String route, List<Class> plugins) {
        context = new DefinitionsOnlyApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('security', SETTINGS))
        def discovery = new DefaultPluginDiscovery(plugins as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.register(RestMemcachedSettingsApplication)
        if (route == GRAILS_APP) {
            context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                    [RestMemcachedSettingsApplication] as Class<?>[])
            new GrailsPluginLifecycleInitializer().initialize(context)
        }
        context.refresh()
    }

    /** Registers the bean definitions and creates no beans, many of which need GORM or services the plugins have. */
    static class DefinitionsOnlyApplicationContext extends AnnotationConfigApplicationContext {

        @Override
        protected void finishBeanFactoryInitialization(ConfigurableListableBeanFactory beanFactory) {
            beanFactory.freezeConfiguration()
        }

        @Override
        protected void finishRefresh() {
            // no beans exist, so the application is not started
        }
    }
}

/**
 * Pins what the {@code doWithSpring} and {@code beanRegistrar()} of a unit test that includes the plugins see of the
 * default settings of the Memcached token storage plugin of Spring Security REST: the defaults, beneath the settings of
 * the test, as in Grails 9.
 */
class RestMemcachedDefaultSettingsUnitTestSpec extends Specification implements GrailsUnitTest {

    static final String TEST_DO_WITH_SPRING = 'the doWithSpring of the test'
    static final String TEST_REGISTRAR = 'the beanRegistrar() of the test'

    @Override
    Set<String> getIncludePlugins() {
        ['springSecurityCore', 'springSecurityRest', 'springSecurityRestMemcached'] as Set<String>
    }

    @Override
    Closure doWithConfig() {
        { config ->
            RestMemcachedDefaultSettingsVisibilitySpec.SETTINGS.each { String name, Object value ->
                List<String> parts = name.tokenize('.')
                Object target = config
                for (String part : parts[0..-2]) {
                    target = target."${part}"
                }
                target."${parts[-1]}" = value
            }
        }
    }

    @Override
    Closure doWithSpring() {
        { -> RestMemcachedDefaultSettingsVisibilitySpec.record(TEST_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            RestMemcachedDefaultSettingsVisibilitySpec.record(TEST_REGISTRAR)
        } as BeanRegistrar
    }

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
        RestMemcachedDefaultSettingsVisibilitySpec.SEEN.clear()
    }

    void 'the doWithSpring and the beanRegistrar() of the test see the default settings beneath its own'() {
        expect: 'the test application starts'
        grailsApplication

        and:
        RestMemcachedDefaultSettingsVisibilitySpec.SEEN[TEST_DO_WITH_SPRING] == RestMemcachedDefaultSettingsVisibilitySpec.DEFAULTS
        RestMemcachedDefaultSettingsVisibilitySpec.SEEN[TEST_REGISTRAR] == RestMemcachedDefaultSettingsVisibilitySpec.DEFAULTS
    }
}

class RestMemcachedSettingsApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }

    @Override
    Closure doWithSpring() {
        { -> RestMemcachedDefaultSettingsVisibilitySpec.record(RestMemcachedDefaultSettingsVisibilitySpec.APPLICATION_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            RestMemcachedDefaultSettingsVisibilitySpec.record(RestMemcachedDefaultSettingsVisibilitySpec.APPLICATION_REGISTRAR)
        } as BeanRegistrar
    }
}

class RestMemcachedLoadedBeforeGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityRest']
    def loadBefore = ['springSecurityRestMemcached']

    @Override
    Closure doWithSpring() {
        { -> RestMemcachedDefaultSettingsVisibilitySpec.record(RestMemcachedDefaultSettingsVisibilitySpec.BEFORE_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            RestMemcachedDefaultSettingsVisibilitySpec.record(RestMemcachedDefaultSettingsVisibilitySpec.BEFORE_REGISTRAR)
        } as BeanRegistrar
    }
}

class RestMemcachedLoadedAfterGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityRestMemcached']

    @Override
    Closure doWithSpring() {
        { -> RestMemcachedDefaultSettingsVisibilitySpec.record(RestMemcachedDefaultSettingsVisibilitySpec.AFTER_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            RestMemcachedDefaultSettingsVisibilitySpec.record(RestMemcachedDefaultSettingsVisibilitySpec.AFTER_REGISTRAR)
        } as BeanRegistrar
    }
}

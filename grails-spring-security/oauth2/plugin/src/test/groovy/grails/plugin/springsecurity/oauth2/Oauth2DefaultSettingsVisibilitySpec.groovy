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
package grails.plugin.springsecurity.oauth2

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
 * Pins when the default settings of the Spring Security OAuth2 plugin are in the security configuration for the code
 * that reads it while the application context is set up, as in Grails 9: from the plugin's {@code doWithSpring} on,
 * beneath the settings of the application. The {@code doWithSpring} of a plugin loaded before it does not see them; the
 * {@code doWithSpring} of a plugin loaded after it, the {@code beanRegistrar()} of every plugin, and the
 * {@code doWithSpring} and {@code beanRegistrar()} of the application do, in an application that {@code GrailsApp}
 * starts and in a context assembled by hand from the application class. The static rule the plugin adds for its
 * endpoints is in the configuration from the same time.
 */
class Oauth2DefaultSettingsVisibilitySpec extends Specification {

    static final String GRAILS_APP = 'an application GrailsApp starts'
    static final String HAND_BUILT = 'a context assembled by hand'

    static final String BEFORE_DO_WITH_SPRING = 'the doWithSpring of a plugin loaded before it'
    static final String BEFORE_REGISTRAR = 'the beanRegistrar() of a plugin loaded before it'
    static final String AFTER_DO_WITH_SPRING = 'the doWithSpring of a plugin loaded after it'
    static final String AFTER_REGISTRAR = 'the beanRegistrar() of a plugin loaded after it'
    static final String APPLICATION_DO_WITH_SPRING = 'the doWithSpring of the application'
    static final String APPLICATION_REGISTRAR = 'the beanRegistrar() of the application'

    /** A setting only the plugin's defaults have. */
    static final String DEFAULT_SETTING = 'oauth2.registration.roleNames'

    /** A setting the plugin's defaults have, which the application sets too. */
    static final String APPLICATION_SETTING = 'oauth2.registration.askToLinkOrCreateAccountUri'

    static final Map<String, Object> SETTINGS = [
            'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
            'grails.plugin.springsecurity.printStatusMessages': false,
            ('grails.plugin.springsecurity.' + APPLICATION_SETTING): '/oauth2/link',
    ] as Map<String, Object>

    /** The plugin's defaults, beneath the application's setting. */
    static final Map<String, Object> DEFAULTS = [(DEFAULT_SETTING): ['ROLE_USER'], (APPLICATION_SETTING): '/oauth2/link', rule: true]

    /** The plugin's defaults, beneath the application's setting, without the static rule the plugin adds. */
    static final Map<String, Object> DEFAULTS_WITHOUT_RULE = [(DEFAULT_SETTING): ['ROLE_USER'], (APPLICATION_SETTING): '/oauth2/link', rule: false]

    /** The application's setting alone. */
    static final Map<String, Object> APPLICATION_ONLY = [(DEFAULT_SETTING): null, (APPLICATION_SETTING): '/oauth2/link', rule: false]

    /** What each observer saw: the two settings, or the class of the exception reading the configuration threw. */
    static final Map<String, Object> SEEN = [:]

    AnnotationConfigApplicationContext context

    static void record(String observer) {
        try {
            ConfigObject conf = SpringSecurityUtils.securityConfig
            Map<String, Object> seen = [(DEFAULT_SETTING): setting(conf, DEFAULT_SETTING), (APPLICATION_SETTING): setting(conf, APPLICATION_SETTING)]
            seen.rule = ((setting(conf, 'controllerAnnotations.staticRules') ?: []) as List<Map>)*.pattern.contains('/oauth2/**')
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
        start(route, [SpringSecurityCoreGrailsPlugin, SpringSecurityOauth2GrailsPlugin, Oauth2LoadedBeforeGrailsPlugin, Oauth2LoadedAfterGrailsPlugin])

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
        start(route, [SpringSecurityCoreGrailsPlugin, SpringSecurityOauth2GrailsPlugin, Oauth2LoadedBeforeGrailsPlugin, Oauth2LoadedAfterGrailsPlugin])

        then:
        context.beanFactory.getSingleton(GrailsPluginManager.BEAN_NAME).allPlugins*.name == ['springSecurityCore', 'oauth2LoadedBefore', 'springSecurityOauth2', 'oauth2LoadedAfter']

        where:
        route << [GRAILS_APP, HAND_BUILT]
    }

    @Unroll
    void 'in #route, with the OAuth2 plugin loaded before the core plugin, #observer sees #seen'() {
        when: 'nothing orders the OAuth2 plugin after the core plugin, which sets the configuration up again after it'
        start(route, [SpringSecurityOauth2GrailsPlugin, SpringSecurityCoreGrailsPlugin, Oauth2LoadedAfterGrailsPlugin])

        then:
        context.beanFactory.getSingleton(GrailsPluginManager.BEAN_NAME).allPlugins*.name == ['springSecurityOauth2', 'springSecurityCore', 'oauth2LoadedAfter']
        SEEN[observer] == seen

        where:
        route      | observer                   || seen
        GRAILS_APP | AFTER_DO_WITH_SPRING       || DEFAULTS_WITHOUT_RULE
        GRAILS_APP | AFTER_REGISTRAR            || DEFAULTS_WITHOUT_RULE
        GRAILS_APP | APPLICATION_DO_WITH_SPRING || DEFAULTS_WITHOUT_RULE
        GRAILS_APP | APPLICATION_REGISTRAR      || DEFAULTS_WITHOUT_RULE
        HAND_BUILT | AFTER_DO_WITH_SPRING       || DEFAULTS_WITHOUT_RULE
        HAND_BUILT | AFTER_REGISTRAR            || DEFAULTS_WITHOUT_RULE
        HAND_BUILT | APPLICATION_DO_WITH_SPRING || DEFAULTS_WITHOUT_RULE
        HAND_BUILT | APPLICATION_REGISTRAR      || DEFAULTS_WITHOUT_RULE
    }

    private void start(String route, List<Class> plugins) {
        context = new DefinitionsOnlyApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('security', SETTINGS))
        def discovery = new DefaultPluginDiscovery(plugins as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.register(Oauth2SettingsApplication)
        if (route == GRAILS_APP) {
            context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                    [Oauth2SettingsApplication] as Class<?>[])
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
 * default settings of the Spring Security OAuth2 plugin: the defaults, beneath the settings of the test, without the
 * static rule, as in Grails 9: nothing orders the plugin after the core plugin, which runs after it here and sets the
 * configuration up again, keeping the defaults the plugin loaded into the configuration of the application but not the
 * rule it added.
 */
class Oauth2DefaultSettingsUnitTestSpec extends Specification implements GrailsUnitTest {

    static final String TEST_DO_WITH_SPRING = 'the doWithSpring of the test'
    static final String TEST_REGISTRAR = 'the beanRegistrar() of the test'

    @Override
    Set<String> getIncludePlugins() {
        ['springSecurityCore', 'springSecurityOauth2'] as Set<String>
    }

    @Override
    Closure doWithConfig() {
        { config ->
            Oauth2DefaultSettingsVisibilitySpec.SETTINGS.each { String name, Object value ->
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
        { -> Oauth2DefaultSettingsVisibilitySpec.record(TEST_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            Oauth2DefaultSettingsVisibilitySpec.record(TEST_REGISTRAR)
        } as BeanRegistrar
    }

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
        Oauth2DefaultSettingsVisibilitySpec.SEEN.clear()
    }

    void 'the doWithSpring and the beanRegistrar() of the test see the default settings beneath its own, without the static rule'() {
        expect: 'the test application starts'
        grailsApplication

        and: 'nothing orders the OAuth2 plugin after the core plugin, which runs after it in this test'
        applicationContext.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name.with {
            indexOf('springSecurityOauth2') < indexOf('springSecurityCore')
        }

        and:
        Oauth2DefaultSettingsVisibilitySpec.SEEN[TEST_DO_WITH_SPRING] == Oauth2DefaultSettingsVisibilitySpec.DEFAULTS_WITHOUT_RULE
        Oauth2DefaultSettingsVisibilitySpec.SEEN[TEST_REGISTRAR] == Oauth2DefaultSettingsVisibilitySpec.DEFAULTS_WITHOUT_RULE
    }
}

class Oauth2SettingsApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }

    @Override
    Closure doWithSpring() {
        { -> Oauth2DefaultSettingsVisibilitySpec.record(Oauth2DefaultSettingsVisibilitySpec.APPLICATION_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            Oauth2DefaultSettingsVisibilitySpec.record(Oauth2DefaultSettingsVisibilitySpec.APPLICATION_REGISTRAR)
        } as BeanRegistrar
    }
}

class Oauth2LoadedBeforeGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityCore']
    def loadBefore = ['springSecurityOauth2']

    @Override
    Closure doWithSpring() {
        { -> Oauth2DefaultSettingsVisibilitySpec.record(Oauth2DefaultSettingsVisibilitySpec.BEFORE_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            Oauth2DefaultSettingsVisibilitySpec.record(Oauth2DefaultSettingsVisibilitySpec.BEFORE_REGISTRAR)
        } as BeanRegistrar
    }
}

class Oauth2LoadedAfterGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityOauth2']

    @Override
    Closure doWithSpring() {
        { -> Oauth2DefaultSettingsVisibilitySpec.record(Oauth2DefaultSettingsVisibilitySpec.AFTER_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            Oauth2DefaultSettingsVisibilitySpec.record(Oauth2DefaultSettingsVisibilitySpec.AFTER_REGISTRAR)
        } as BeanRegistrar
    }
}

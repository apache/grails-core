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
package grails.plugin.springsecurity.cas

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
 * Pins when the default settings of the Spring Security CAS plugin are in the security configuration for the code that
 * reads it while the application context is set up, as in Grails 9: from the plugin's {@code doWithSpring} on, beneath
 * the settings of the application. The {@code doWithSpring} of a plugin loaded before it does not see them; the
 * {@code doWithSpring} of a plugin loaded after it, the {@code beanRegistrar()} of every plugin, and the
 * {@code doWithSpring} and {@code beanRegistrar()} of the application do, in an application that {@code GrailsApp}
 * starts and in a context assembled by hand from the application class.
 */
class CasDefaultSettingsVisibilitySpec extends Specification {

    static final String GRAILS_APP = 'an application GrailsApp starts'
    static final String HAND_BUILT = 'a context assembled by hand'

    static final String BEFORE_DO_WITH_SPRING = 'the doWithSpring of a plugin loaded before it'
    static final String BEFORE_REGISTRAR = 'the beanRegistrar() of a plugin loaded before it'
    static final String AFTER_DO_WITH_SPRING = 'the doWithSpring of a plugin loaded after it'
    static final String AFTER_REGISTRAR = 'the beanRegistrar() of a plugin loaded after it'
    static final String APPLICATION_DO_WITH_SPRING = 'the doWithSpring of the application'
    static final String APPLICATION_REGISTRAR = 'the beanRegistrar() of the application'

    /** A setting only the plugin's defaults have. */
    static final String DEFAULT_SETTING = 'cas.serverUrlEncoding'

    /** A setting the plugin's defaults have, which the application sets too. */
    static final String APPLICATION_SETTING = 'cas.sendRenew'

    static final Map<String, Object> SETTINGS = [
            'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
            'grails.plugin.springsecurity.printStatusMessages': false,
            ('grails.plugin.springsecurity.' + APPLICATION_SETTING): true,
            'grails.plugin.springsecurity.cas.serverUrlPrefix': 'https://cas.example.com/cas',
            'grails.plugin.springsecurity.cas.loginUri': '/login',
            'grails.plugin.springsecurity.cas.serviceUrl': 'https://app.example.com/login/cas',
    ] as Map<String, Object>

    /** The plugin's defaults, beneath the application's setting. */
    static final Map<String, Object> DEFAULTS = [(DEFAULT_SETTING): 'UTF-8', (APPLICATION_SETTING): true]

    /** The application's setting alone. */
    static final Map<String, Object> APPLICATION_ONLY = [(DEFAULT_SETTING): null, (APPLICATION_SETTING): true]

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
        start(route, [SpringSecurityCoreGrailsPlugin, SpringSecurityCasGrailsPlugin, CasLoadedBeforeGrailsPlugin, CasLoadedAfterGrailsPlugin])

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
        start(route, [SpringSecurityCoreGrailsPlugin, SpringSecurityCasGrailsPlugin, CasLoadedBeforeGrailsPlugin, CasLoadedAfterGrailsPlugin])

        then:
        context.beanFactory.getSingleton(GrailsPluginManager.BEAN_NAME).allPlugins*.name == ['springSecurityCore', 'casLoadedBefore', 'springSecurityCas', 'casLoadedAfter']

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
        context.register(CasSettingsApplication)
        if (route == GRAILS_APP) {
            context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                    [CasSettingsApplication] as Class<?>[])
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
 * default settings of the Spring Security CAS plugin: the defaults, beneath the settings of the test, as in Grails 9.
 */
class CasDefaultSettingsUnitTestSpec extends Specification implements GrailsUnitTest {

    static final String TEST_DO_WITH_SPRING = 'the doWithSpring of the test'
    static final String TEST_REGISTRAR = 'the beanRegistrar() of the test'

    @Override
    Set<String> getIncludePlugins() {
        ['springSecurityCore', 'springSecurityCas'] as Set<String>
    }

    @Override
    Closure doWithConfig() {
        { config ->
            CasDefaultSettingsVisibilitySpec.SETTINGS.each { String name, Object value ->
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
        { -> CasDefaultSettingsVisibilitySpec.record(TEST_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            CasDefaultSettingsVisibilitySpec.record(TEST_REGISTRAR)
        } as BeanRegistrar
    }

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
        CasDefaultSettingsVisibilitySpec.SEEN.clear()
    }

    void 'the doWithSpring and the beanRegistrar() of the test see the default settings beneath its own'() {
        expect: 'the test application starts'
        grailsApplication

        and:
        CasDefaultSettingsVisibilitySpec.SEEN[TEST_DO_WITH_SPRING] == CasDefaultSettingsVisibilitySpec.DEFAULTS
        CasDefaultSettingsVisibilitySpec.SEEN[TEST_REGISTRAR] == CasDefaultSettingsVisibilitySpec.DEFAULTS
    }
}

class CasSettingsApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }

    @Override
    Closure doWithSpring() {
        { -> CasDefaultSettingsVisibilitySpec.record(CasDefaultSettingsVisibilitySpec.APPLICATION_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            CasDefaultSettingsVisibilitySpec.record(CasDefaultSettingsVisibilitySpec.APPLICATION_REGISTRAR)
        } as BeanRegistrar
    }
}

class CasLoadedBeforeGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityCore']
    def loadBefore = ['springSecurityCas']

    @Override
    Closure doWithSpring() {
        { -> CasDefaultSettingsVisibilitySpec.record(CasDefaultSettingsVisibilitySpec.BEFORE_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            CasDefaultSettingsVisibilitySpec.record(CasDefaultSettingsVisibilitySpec.BEFORE_REGISTRAR)
        } as BeanRegistrar
    }
}

class CasLoadedAfterGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityCas']

    @Override
    Closure doWithSpring() {
        { -> CasDefaultSettingsVisibilitySpec.record(CasDefaultSettingsVisibilitySpec.AFTER_DO_WITH_SPRING) }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, env ->
            CasDefaultSettingsVisibilitySpec.record(CasDefaultSettingsVisibilitySpec.AFTER_REGISTRAR)
        } as BeanRegistrar
    }
}

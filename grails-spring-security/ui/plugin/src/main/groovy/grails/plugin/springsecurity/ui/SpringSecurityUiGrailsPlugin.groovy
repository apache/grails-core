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
package grails.plugin.springsecurity.ui

import groovy.util.logging.Slf4j

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.SearchStrategy
import org.springframework.context.annotation.Conditional
import org.springframework.core.env.Environment

import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.strategy.DefaultAclStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultPersistentLoginStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultPropertiesStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultQueryStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultRegistrationCodeStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultRequestmapStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultRoleStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultUserStrategy
import grails.plugin.springsecurity.ui.strategy.MailPluginMailStrategy
import grails.plugin.springsecurity.ui.strategy.PropertiesStrategy
import grails.plugins.ConditionalOnGrailsPlugin
import grails.plugins.Plugin
import grails.spring.BeanBuilder

/**
 * The plugin declares its beans in its {@code beans} block, which compiles to
 * {@code SpringSecurityUiAutoConfiguration}. They are registered only while this plugin is loaded and
 * Spring Security is active, each only when the context has no other bean of its name, so a bean that an
 * application or another plugin registers under one of these names is the one the application gets. A bean
 * registered before Spring Boot reads the auto-configuration, by a plugin or by an {@code @Bean} method or
 * the {@code beans} block of the application, stands, and the plugin registers no second definition;
 * {@code resources.groovy}, {@code doWithSpring} and {@code beanRegistrar()} of the application register
 * theirs afterwards and replace the plugin's, which needs bean definition overriding.
 *
 * @author Burt Beckwith
 */
@Slf4j
@AutoConfiguration
@ConditionalOnGrailsPlugin('springSecurityUi')
@Conditional(SpringSecurityActiveCondition)
class SpringSecurityUiGrailsPlugin extends Plugin {

    String grailsVersion = '7.0.0-SNAPSHOT > *'
    String author = 'Burt Beckwith'
    String authorEmail = ''
    String title = 'Spring Security UI plugin'
    String description = 'User interface extensions for the Spring Security plugin'
    String documentation = 'https://grails.apache.org/documentation.html'
    String license = 'APACHE'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org']
    def issueManagement = [url: 'https://github.com/apache/grails-core/issues']
    def scm = [ url: 'https://github.com/apache/grails-core']
    def loadAfter = ['springSecurityCore', 'springSecurityAcl']
    def profiles = ['web']

    def beans = {
        bean('uiAclStrategy', DefaultAclStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('springSecurityUiService') SpringSecurityUiService springSecurityUiService ->
            new DefaultAclStrategy(springSecurityUiService: springSecurityUiService)
        }
        bean('uiPersistentLoginStrategy', DefaultPersistentLoginStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('springSecurityUiService') SpringSecurityUiService springSecurityUiService ->
            new DefaultPersistentLoginStrategy(springSecurityUiService: springSecurityUiService)
        }
        bean('uiQueryStrategy', DefaultQueryStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('springSecurityUiService') SpringSecurityUiService springSecurityUiService ->
            new DefaultQueryStrategy(springSecurityUiService: springSecurityUiService)
        }
        bean('uiRegistrationCodeStrategy', DefaultRegistrationCodeStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('springSecurityUiService') SpringSecurityUiService springSecurityUiService ->
            new DefaultRegistrationCodeStrategy(springSecurityUiService: springSecurityUiService)
        }
        bean('uiRequestmapStrategy', DefaultRequestmapStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('springSecurityUiService') SpringSecurityUiService springSecurityUiService ->
            new DefaultRequestmapStrategy(springSecurityUiService: springSecurityUiService)
        }
        bean('uiRoleStrategy', DefaultRoleStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('springSecurityUiService') SpringSecurityUiService springSecurityUiService ->
            new DefaultRoleStrategy(springSecurityUiService: springSecurityUiService)
        }
        bean('uiUserStrategy', DefaultUserStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('springSecurityUiService') SpringSecurityUiService springSecurityUiService ->
            new DefaultUserStrategy(springSecurityUiService: springSecurityUiService)
        }

        // The service is given these two strategies, which handle errors and properties without the service. Each
        // is given the beans it needs through its @Autowired properties, as is an application's subclass of either.
        bean('uiErrorsStrategy', DefaultErrorsStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)
        bean('uiPropertiesStrategy', DefaultPropertiesStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        // Given the mail plugin's mailService by name, where the mail plugin is installed, and left without one
        // where it is not
        bean('uiMailStrategy', MailPluginMailStrategy).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)
                .autowireByName()

        bean('springSecurityUiInterceptor', SpringSecurityUiInterceptor).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('uiPropertiesStrategy') PropertiesStrategy uiPropertiesStrategy ->
            new SpringSecurityUiInterceptor(uiPropertiesStrategy: uiPropertiesStrategy)
        }
    }

    private boolean securityConfigLoaded

    /**
     * Defines no beans: it loads the plugin's default settings into the security configuration, where the plugin's
     * controllers, tag library and service read them, while the plugins run their {@code doWithSpring}, so the
     * {@code doWithSpring} of a plugin loaded after this one, every bean registrar and the application read them too.
     * The application's own settings take precedence over them.
     */
    @Override
    void doWithSpring(BeanBuilder beans) {
        loadSecurityConfig()
    }

    /**
     * Registers no beans: it loads the plugin's default settings, as {@code doWithSpring} does, only where the plugin
     * was applied without its {@code doWithSpring}.
     */
    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment env ->
            if (!securityConfigLoaded) {
                loadSecurityConfig()
            }
        } as BeanRegistrar
    }

    private void loadSecurityConfig() {
        securityConfigLoaded = true

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return
        }

        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true

        if (printStatusMessages) {
            println '\nConfiguring Spring Security UI ...'
        }

        SpringSecurityUtils.loadSecondaryConfig 'DefaultUiSecurityConfig'

        if (printStatusMessages) {
            println '... finished configuring Spring Security UI\n'
        }
    }

    void doWithApplicationContext() {

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return
        }

        if (log.traceEnabled) {
            // redisplay here to show the merged config
            def sb = new StringBuilder('Spring Security configuration:\n')
            def flatConf = conf.flatten()
            for (key in flatConf.keySet().sort()) {
                def value = flatConf[key]
                sb << '\t' << key << ': '
                if (value instanceof Closure) {
                    sb << '(closure)'
                } else {
                    try {
                        sb << value.toString() // eagerly convert to string to catch individual exceptions
                    }
                    catch (e) {
                        sb << '(an error occurred: ' << e.message << ')'
                    }
                }
                sb << '\n'
            }
            log.trace sb.toString()
        }

        // not an InitializingBean: a strategy an application gives the service may refer to the service, and
        // might not be ready while the service is created
        applicationContext.springSecurityUiService.initialize()
    }
}

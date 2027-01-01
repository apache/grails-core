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
import org.springframework.core.env.Environment

import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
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
import grails.plugins.Plugin

import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.ref

/**
 * @author Burt Beckwith
 */
@Slf4j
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

    private static final String PLUGIN_NAME = 'springSecurityUi'
    private static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'springSecurityUiBeanDefinitionsPostProcessor'

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment env ->
            SpringSecurityBeanDefinitionsPostProcessor definitions = buildBeanDefinitions()
            definitions?.registerWith(registry, BEAN_DEFINITIONS_POST_PROCESSOR)
        } as BeanRegistrar
    }

    private SpringSecurityBeanDefinitionsPostProcessor buildBeanDefinitions() {

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return null
        }

        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true

        if (printStatusMessages) {
            println '\nConfiguring Spring Security UI ...'
        }

        SpringSecurityUtils.loadSecondaryConfig 'DefaultUiSecurityConfig'

        def beans = new SpringSecurityBeanDefinitionsPostProcessor(PLUGIN_NAME, SpringSecurityBeanDefinitionsPostProcessor.EXTENSION_ORDER)

        [uiAclStrategy: DefaultAclStrategy,
         uiPersistentLoginStrategy: DefaultPersistentLoginStrategy,
         uiQueryStrategy: DefaultQueryStrategy,
         uiRegistrationCodeStrategy: DefaultRegistrationCodeStrategy,
         uiRequestmapStrategy: DefaultRequestmapStrategy,
         uiRoleStrategy: DefaultRoleStrategy,
         uiUserStrategy: DefaultUserStrategy].each { String beanName, Class strategyClass ->
            beans.bean(beanName, strategyClass)
                    .property('springSecurityUiService', ref('springSecurityUiService'))
        }

        // The service is given these two strategies, which handle errors and properties without the service. Each
        // is given the beans it needs through its @Autowired properties, as is an application's subclass of either.
        beans.bean('uiErrorsStrategy', DefaultErrorsStrategy)
        beans.bean('uiPropertiesStrategy', DefaultPropertiesStrategy)

        // can't explicitly add a dependency for the mailService bean (mailService = ref('mailService'))
        // since the mail plugin might not be installed
        beans.bean('uiMailStrategy', MailPluginMailStrategy)
                .autowireByName()

        beans.bean('springSecurityUiInterceptor', SpringSecurityUiInterceptor)
                .property('uiPropertiesStrategy', ref('uiPropertiesStrategy'))

        if (printStatusMessages) {
            println '... finished configuring Spring Security UI\n'
        }

        beans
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

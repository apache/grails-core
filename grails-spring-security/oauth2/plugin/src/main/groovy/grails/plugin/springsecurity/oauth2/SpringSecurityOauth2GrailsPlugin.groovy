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

import groovy.util.logging.Slf4j

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment

import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugins.Plugin
import grails.spring.BeanBuilder

@Slf4j
class SpringSecurityOauth2GrailsPlugin extends Plugin {

    // the version or versions of Grails the plugin is designed for
    def grailsVersion = '7.0.0 > *'
    List loadAfter = ['spring-security-core']

    // TODO Fill in these fields
    def title = 'Spring Security Oauth2' // Headline display name of the plugin
    def author = 'Apache Grails Team'
    def authorEmail = ''
    def description = '''\
This plugin provides the capability to authenticate via oauth. Depends on grails-spring-security.
'''
    def profiles = ['web']
    def license = 'APACHE'

    private boolean securityConfigured

    /**
     * Defines no beans: it loads the OAuth2 defaults into the security configuration and opens the OAuth2
     * endpoints while the plugins run their {@code doWithSpring}, as it did when it defined its beans there, so the
     * {@code doWithSpring} of a plugin loaded after this one, every bean registrar and the application read them,
     * and the core plugin reads the static rules when the application context is ready. The application's own
     * settings take precedence over the defaults.
     *
     * <p>Nothing orders the plugin after the core plugin. Where it runs first, it sets {@link SpringSecurityUtils}
     * up for the application, which the core plugin then does again. Where the core plugin has run, it leaves
     * {@link SpringSecurityUtils} as it is, with the filters and providers the plugins whose {@code doWithSpring}
     * ran since have registered there.</p>
     */
    @Override
    void doWithSpring(BeanBuilder beans) {
        if (!corePluginHasRun()) {
            ReflectionUtils.application = grailsApplication
            SpringSecurityUtils.application = grailsApplication
        }
        configureSecurity()
    }

    /**
     * Registers no beans: it configures the security of the plugin, as {@code doWithSpring} does, only where the
     * plugin was applied without its {@code doWithSpring}. The core plugin has set up {@link SpringSecurityUtils} for
     * the application by then, and the plugins may have registered their filters and providers there, so it is left
     * as it is.
     */
    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment env ->
            if (!securityConfigured) {
                configureSecurity()
            }
        } as BeanRegistrar
    }

    private boolean corePluginHasRun() {
        List<String> names = manager.allPlugins*.name
        int core = names.indexOf('springSecurityCore')
        core >= 0 && core < names.indexOf(plugin.name)
    }

    private void configureSecurity() {
        securityConfigured = true
        // Check if there is an SpringSecurity configuration
        def coreConf = SpringSecurityUtils.securityConfig
        boolean printStatusMessages = (coreConf.printStatusMessages instanceof Boolean) ? coreConf.printStatusMessages : true
        if (!coreConf || !coreConf.active) {
            if (printStatusMessages) {
                println('ERROR: There is no SpringSecurity configuration or SpringSecurity is disabled')
                println('ERROR: Stopping configuration of SpringSecurity Oauth2')
            }
            return
        }

        if (printStatusMessages) {
            println('Configuring Spring Security OAuth2 plugin...')
        }

        SpringSecurityUtils.loadSecondaryConfig('DefaultSpringSecurityOAuth2Config')
        SpringSecurityUtils.securityConfig.controllerAnnotations.staticRules.add([pattern: '/oauth2/**', access: ['permitAll']])

        grailsApplication.getArtefact('Domain', 'User')

        if (printStatusMessages) {
            println('... finished configuring Spring Security OAuth2\n')
        }
    }

}

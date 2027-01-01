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

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.apereo.cas.client.proxy.Cas20ProxyRetriever
import org.apereo.cas.client.proxy.ProxyGrantingTicketStorageImpl
import org.apereo.cas.client.session.SingleSignOutFilter
import org.apereo.cas.client.session.SingleSignOutHttpSessionListener
import org.apereo.cas.client.validation.Cas20ServiceTicketValidator

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean
import org.springframework.core.env.Environment
import org.springframework.security.cas.ServiceProperties
import org.springframework.security.cas.authentication.CasAuthenticationProvider
import org.springframework.security.cas.authentication.NullStatelessTicketCache
import org.springframework.security.cas.web.CasAuthenticationEntryPoint
import org.springframework.security.cas.web.CasAuthenticationFilter
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy

import grails.plugin.springsecurity.BeanTypeResolver
import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugins.Plugin
import grails.spring.BeanBuilder
import org.grails.web.config.http.GrailsFilters

import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.ref

@Slf4j
@CompileStatic
class SpringSecurityCasGrailsPlugin extends Plugin {

    String grailsVersion = '8.0.0-SNAPSHOT > *'
    String title = 'Apereo CAS support for the Spring Security plugin.'
    String description = 'Apereo CAS support for the Spring Security plugin.'
    String documentation = 'https://apache.github.io/grails-spring-security'
    String license = 'APACHE'
    List loadAfter = ['springSecurityCore']
    def organization = [name: 'Grails', url: 'https://grails.apache.org/']
    def issueManagement = [system: 'Github', url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']
    def profiles = ['web']

    private static final String PLUGIN_NAME = 'springSecurityCas'
    private static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'springSecurityCasBeanDefinitionsPostProcessor'

    private boolean defaultSettingsLoaded

    /**
     * Defines no beans. Loads the default settings of the plugin into the security configuration while the plugins
     * run their {@code doWithSpring}, so the {@code doWithSpring} of a plugin loaded after this one, every
     * {@link #beanRegistrar() bean registrar} and the application read them. The application's own settings take
     * precedence over them.
     */
    @Override
    void doWithSpring(BeanBuilder beans) {
        loadDefaultSettings()
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment env ->
            SpringSecurityBeanDefinitionsPostProcessor definitions = buildBeanDefinitions()
            definitions?.registerWith(registry, BEAN_DEFINITIONS_POST_PROCESSOR)
        } as BeanRegistrar
    }

    @CompileDynamic
    private void loadDefaultSettings() {
        defaultSettingsLoaded = true
        def conf = SpringSecurityUtils.securityConfig
        if (conf && conf.active) {
            SpringSecurityUtils.loadSecondaryConfig 'DefaultCasSecurityConfig'
        }
    }

    @CompileDynamic
    private SpringSecurityBeanDefinitionsPostProcessor buildBeanDefinitions() {

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return null
        }

        if (!defaultSettingsLoaded) {
            // the plugin was applied without its doWithSpring
            loadDefaultSettings()
        }
        // have to get again after overlaying DefaultCasSecurityConfig
        conf = SpringSecurityUtils.securityConfig

        if (!conf.cas.active) {
            return null
        }

        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true

        if (printStatusMessages) {
            println '\nConfiguring Spring Security CAS ...'
        }

        ['serverUrlPrefix', 'loginUri', 'serviceUrl'].each { requiredConfigKey ->
            if (!conf.cas[requiredConfigKey]) {
                throw new IllegalStateException("cas.${requiredConfigKey} is not set: this is a required configuration value when cas.active is true")
            }
        }

        def beans = new SpringSecurityBeanDefinitionsPostProcessor(PLUGIN_NAME, SpringSecurityBeanDefinitionsPostProcessor.EXTENSION_ORDER)

        if (conf.cas.useSingleSignout) {

            // Session fixation prevention breaks single signout because the service ticket is
            // mapped to the session id, which changes when the session is replaced on login.
            // Disabling it is a security trade-off the application has opted into, so say so.
            String message = '''
    WARNING: cas.useSingleSignout is enabled, so session fixation prevention has been disabled.
    CAS maps the service ticket to the HTTP session id, and a logout request cannot be matched to a
    session that was replaced when the user authenticated. Set cas.useSingleSignout to false to keep
    session fixation prevention and handle logout in the application instead.
    '''
            println message
            log.warn message

            // Setting the config value is not enough on its own: springSecurityCore has already
            // read it to define sessionAuthenticationStrategy, as this plugin loads after it. The
            // bean is therefore defined here, the same way the core plugin defines it when the
            // setting is off, and the core plugin leaves its own out. The value is still updated
            // so that anything reading the config later sees what is actually in effect.
            conf.useSessionFixationPrevention = false

            Class beanTypeResolverClass = (conf.beanTypeResolverClass ?: BeanTypeResolver) as Class
            def casBeanTypeResolver = beanTypeResolverClass.newInstance(conf, grailsApplication)
            beans.bean('sessionAuthenticationStrategy', casBeanTypeResolver.resolveType(
                    'sessionAuthenticationStrategy', NullAuthenticatedSessionStrategy))

            beans.bean('singleSignOutFilter', SingleSignOutFilter)
                    .property('ignoreInitConfiguration', true)

            beans.bean('singleSignOutFilterRegistrationBean', FilterRegistrationBean)
                    .property('name', 'CAS Single Sign Out Filter')
                    .property('filter', ref('singleSignOutFilter'))
                    .property('order', GrailsFilters.CAS_SINGLE_SIGN_OUT_FILTER.order)

            beans.bean('singleSignOutHttpSessionListener', ServletListenerRegistrationBean)
                    .constructorArg(new SingleSignOutHttpSessionListener())
        }

        SpringSecurityUtils.registerProvider 'casAuthenticationProvider'
        SpringSecurityUtils.registerFilter 'casAuthenticationFilter', SecurityFilterPosition.CAS_FILTER

        // TODO  document NullProxyGrantingTicketStorage
        beans.bean('casProxyGrantingTicketStorage', ProxyGrantingTicketStorageImpl)

        beans.bean('authenticationEntryPoint', CasAuthenticationEntryPoint)
                .property('serviceProperties', ref('casServiceProperties'))
                .property('loginUrl', conf.cas.serverUrlPrefix + conf.cas.loginUri)

        beans.bean('casServiceProperties', ServiceProperties)
                .property('service', conf.cas.serviceUrl)
                .property('sendRenew', conf.cas.sendRenew) // false
                .property('artifactParameter', conf.cas.artifactParameter) // 'ticket'
                .property('serviceParameter', conf.cas.serviceParameter) // 'service'

        def casAuthenticationFilter = beans.bean('casAuthenticationFilter', CasAuthenticationFilter)
                .property('authenticationManager', ref('authenticationManager'))
                .property('sessionAuthenticationStrategy', ref('sessionAuthenticationStrategy'))
                .property('authenticationSuccessHandler', ref('authenticationSuccessHandler'))
                .property('authenticationFailureHandler', ref('authenticationFailureHandler'))
                .property('rememberMeServices', ref('rememberMeServices'))
                .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                .property('serviceProperties', ref('casServiceProperties'))
                .property('proxyGrantingTicketStorage', ref('casProxyGrantingTicketStorage'))
                .property('filterProcessesUrl', conf.cas.filterProcessesUrl) // '/login/cas'
                .property('continueChainBeforeSuccessfulAuthentication', conf.apf.continueChainBeforeSuccessfulAuthentication)
                // false
                .property('allowSessionCreation', conf.apf.allowSessionCreation) // true
        // Only set when configured: CasAuthenticationFilter rejects a null pattern, and an
        // unset receptor is how the filter expresses that proxy support is disabled.
        if (conf.cas.proxyReceptorUrl) {
            casAuthenticationFilter.property('proxyReceptorUrl', conf.cas.proxyReceptorUrl)
        }

        beans.bean('casProxyRetriever', Cas20ProxyRetriever)
                .constructorArg(conf.cas.serverUrlPrefix)
                .constructorArg(conf.cas.serverUrlEncoding) // 'UTF-8'

        beans.bean('casTicketValidator', Cas20ServiceTicketValidator)
                .constructorArg(conf.cas.serverUrlPrefix)
                .property('proxyRetriever', ref('casProxyRetriever'))
                .property('proxyGrantingTicketStorage', ref('casProxyGrantingTicketStorage'))
                .property('proxyCallbackUrl', conf.cas.proxyCallbackUrl)
                .property('renew', conf.cas.sendRenew) // false

        beans.bean('casStatelessTicketCache', NullStatelessTicketCache)

        beans.bean('casAuthenticationProvider', CasAuthenticationProvider)
                .property('authenticationUserDetailsService', ref('authenticationUserDetailsService'))
                .property('serviceProperties', ref('casServiceProperties'))
                .property('ticketValidator', ref('casTicketValidator'))
                .property('statelessTicketCache', ref('casStatelessTicketCache'))
                .property('key', conf.cas.key) // 'grails-spring-security-cas'

        if (printStatusMessages) {
            println '... finished configuring Spring Security CAS\n'
        }

        beans
    }
}

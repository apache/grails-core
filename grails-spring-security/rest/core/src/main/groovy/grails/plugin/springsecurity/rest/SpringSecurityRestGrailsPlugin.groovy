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

import java.util.function.Function

import groovy.util.logging.Slf4j

import jakarta.servlet.http.HttpServletResponse

import com.nimbusds.jose.EncryptionMethod
import com.nimbusds.jose.JWEAlgorithm
import com.nimbusds.jose.JWSAlgorithm

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment
import org.springframework.security.authentication.DefaultAuthenticationEventPublisher
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.access.AccessDeniedHandlerImpl
import org.springframework.security.web.access.ExceptionTranslationFilter
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint
import org.springframework.security.web.savedrequest.NullRequestCache

import grails.core.GrailsApplication
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.BeanTypeResolver
import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.rest.authentication.DefaultRestAuthenticationEventPublisher
import grails.plugin.springsecurity.rest.authentication.NullRestAuthenticationEventPublisher
import grails.plugin.springsecurity.rest.authentication.RestAuthenticationEventPublisher
import grails.plugin.springsecurity.rest.credentials.DefaultJsonPayloadCredentialsExtractor
import grails.plugin.springsecurity.rest.credentials.RequestParamsCredentialsExtractor
import grails.plugin.springsecurity.rest.error.DefaultCallbackErrorHandler
import grails.plugin.springsecurity.rest.oauth.DefaultOauthUserDetailsService
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenAccessDeniedHandler
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenAuthenticationEntryPoint
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenAuthenticationFailureHandler
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenReader
import grails.plugin.springsecurity.rest.token.generation.SecureRandomTokenGenerator
import grails.plugin.springsecurity.rest.token.generation.TokenGenerator
import grails.plugin.springsecurity.rest.token.generation.jwt.AbstractJwtTokenGenerator
import grails.plugin.springsecurity.rest.token.generation.jwt.CustomClaimProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.DefaultRSAKeyProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.EncryptedJwtTokenGenerator
import grails.plugin.springsecurity.rest.token.generation.jwt.FileRSAKeyProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.IssuerClaimProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.RSAKeyProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.SignedJwtTokenGenerator
import grails.plugin.springsecurity.rest.token.reader.HttpHeaderTokenReader
import grails.plugin.springsecurity.rest.token.rendering.DefaultAccessTokenJsonRenderer
import grails.plugin.springsecurity.rest.token.storage.jwt.JwtTokenStorageService
import grails.plugin.springsecurity.userdetails.NoStackUsernameNotFoundException
import grails.plugins.Plugin
import grails.spring.BeanBuilder

import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.ref

@Slf4j
class SpringSecurityRestGrailsPlugin extends Plugin {

    // the version or versions of Grails the plugin is designed for
    String grailsVersion = '7.0.0 > *'
    List loadAfter = ['springSecurityCore']
    List pluginExcludes = [
            'grails-app/views/**'
    ]

    String title = 'Spring Security REST Plugin'
    String author = 'Apache Grails Team'
    String authorEmail = ''
    String description = 'Implements authentication for REST APIs based on Spring Security. It uses a token-based workflow'

    def profiles = ['web']

    // URL to the plugin's documentation
    String documentation = 'https://grails.apache.org/documentation.html'

    // Extra (optional) plugin metadata
    String license = 'APACHE'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org']

    def issueManagement = [system: 'GitHub', url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']
    GrailsApplication grailsApplication

    private static final String PLUGIN_NAME = 'springSecurityRest'
    private static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'springSecurityRestBeanDefinitionsPostProcessor'

    /**
     * The order of the post-processor that registers the beans of this plugin: after those of the plugins that extend
     * this one, such as the token storage plugins, so a bean one of them defines in place of one of these, such as
     * {@code tokenStorageService} or {@code tokenGenerator}, is the only definition of its name, and before the one of
     * the core plugin, which leaves out the beans this plugin defines in place of its own.
     */
    private static final int BEAN_DEFINITIONS_ORDER = SpringSecurityBeanDefinitionsPostProcessor.EXTENSION_ORDER + 1

    private boolean defaultSettingsLoaded

    /**
     * Defines no beans. Loads the default settings of the plugin into the security configuration while the plugins
     * run their {@code doWithSpring}, so the {@code doWithSpring} of a plugin loaded after this one, such as a token
     * storage plugin, every {@link #beanRegistrar() bean registrar} and the application read them. The application's
     * own settings take precedence over them.
     */
    @Override
    void doWithSpring(BeanBuilder beans) {
        loadDefaultSettings()
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment env ->
            SpringSecurityBeanDefinitionsPostProcessor definitions = buildBeanDefinitions(registry)
            definitions?.registerWith(registry, BEAN_DEFINITIONS_POST_PROCESSOR)
        } as BeanRegistrar
    }

    private SpringSecurityBeanDefinitionsPostProcessor buildBeanDefinitions(BeanRegistry registry) {
        if (!defaultSettingsLoaded) {
            // the plugin was applied without its doWithSpring
            loadDefaultSettings()
        }
        if (!restIsActive()) {
            return null
        }

        def conf = SpringSecurityUtils.securityConfig

        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true

        if (printStatusMessages) {
            println "\nConfiguring Spring Security REST ${plugin.version}..."
        }

        def beans = new SpringSecurityBeanDefinitionsPostProcessor(PLUGIN_NAME, BEAN_DEFINITIONS_ORDER)

        SpringSecurityUtils.registerProvider 'restAuthenticationProvider'

        /* restAuthenticationFilter */
        if (conf.rest.login.active) {
            SpringSecurityUtils.registerFilter 'restAuthenticationFilter', SecurityFilterPosition.FORM_LOGIN_FILTER.order + 1

            beans.bean('restAuthenticationFilterRequestMatcher', SpringSecurityRestFilterRequestMatcher)
                    .constructorArg(conf.rest.login.endpointUrl)

            beans.bean('restAuthenticationFilter', RestAuthenticationFilter)
                    .property('authenticationManager', ref('authenticationManager'))
                    .property('authenticationSuccessHandler', ref('restAuthenticationSuccessHandler'))
                    .property('authenticationFailureHandler', ref('restAuthenticationFailureHandler'))
                    .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                    .property('credentialsExtractor', ref('credentialsExtractor'))
                    .property('endpointUrl', conf.rest.login.endpointUrl)
                    .property('tokenGenerator', ref('tokenGenerator'))
                    .property('tokenStorageService', ref('tokenStorageService'))
                    .property('authenticationEventPublisher', ref('authenticationEventPublisher'))
                    .property('requestMatcher', ref('restAuthenticationFilterRequestMatcher'))

            Class credentialsExtractorClass = null
            if (conf.rest.login.useRequestParamsCredentials) {
                credentialsExtractorClass = RequestParamsCredentialsExtractor
            } else if (conf.rest.login.useJsonCredentials) {
                credentialsExtractorClass = DefaultJsonPayloadCredentialsExtractor
            }
            if (credentialsExtractorClass) {
                beans.bean('credentialsExtractor', credentialsExtractorClass)
                        .property('usernamePropertyName', conf.rest.login.usernamePropertyName) // username
                        .property('passwordPropertyName', conf.rest.login.passwordPropertyName) // password
            }

            /* restLogoutFilter */
            beans.bean('restLogoutFilterRequestMatcher', SpringSecurityRestFilterRequestMatcher)
                    .constructorArg(conf.rest.logout.endpointUrl)

            beans.bean('restLogoutFilter', RestLogoutFilter)
                    .property('endpointUrl', conf.rest.logout.endpointUrl)
                    .property('headerName', conf.rest.token.validation.headerName)
                    .property('tokenStorageService', ref('tokenStorageService'))
                    .property('tokenReader', ref('tokenReader'))
                    .property('requestMatcher', ref('restLogoutFilterRequestMatcher'))
        }

        beans.bean('restAuthenticationSuccessHandler', RestAuthenticationSuccessHandler)
                .property('renderer', ref('accessTokenJsonRenderer'))

        beans.bean('accessTokenJsonRenderer', DefaultAccessTokenJsonRenderer)
                .property('usernamePropertyName', conf.rest.token.rendering.usernamePropertyName)
                .property('tokenPropertyName', conf.rest.token.rendering.tokenPropertyName)
                .property('authoritiesPropertyName', conf.rest.token.rendering.authoritiesPropertyName)
                .property('useBearerToken', conf.rest.token.validation.useBearerToken)

        if (conf.rest.token.validation.useBearerToken) {
            beans.bean('tokenReader', BearerTokenReader)
            beans.bean('restAuthenticationFailureHandler', BearerTokenAuthenticationFailureHandler)
                    .property('tokenReader', ref('tokenReader'))
            beans.bean('restAuthenticationEntryPoint', BearerTokenAuthenticationEntryPoint)
                    .property('tokenReader', ref('tokenReader'))
            beans.bean('restAccessDeniedHandler', BearerTokenAccessDeniedHandler)
                    .property('errorPage', null) // 403
        } else {
            beans.bean('restAuthenticationEntryPoint', Http403ForbiddenEntryPoint)
            beans.bean('tokenReader', HttpHeaderTokenReader)
                    .property('headerName', conf.rest.token.validation.headerName)
            beans.bean('restAuthenticationFailureHandler', RestAuthenticationFailureHandler)
                    .property('statusCode', conf.rest.login.failureStatusCode ?: HttpServletResponse.SC_UNAUTHORIZED)
            beans.bean('restAccessDeniedHandler', AccessDeniedHandlerImpl)
                    .property('errorPage', null) // 403
        }

        /* restTokenValidationFilter */
        SpringSecurityUtils.registerFilter 'restTokenValidationFilter', SecurityFilterPosition.ANONYMOUS_FILTER.order + 1
        SpringSecurityUtils.registerFilter 'restExceptionTranslationFilter', SecurityFilterPosition.EXCEPTION_TRANSLATION_FILTER.order - 5

        beans.bean('restTokenValidationFilterRequestMatcher', SpringSecurityRestFilterRequestMatcher)
                .constructorArg(conf.rest.token.validation.endpointUrl)

        beans.bean('restTokenValidationFilter', RestTokenValidationFilter)
                .property('headerName', conf.rest.token.validation.headerName)
                .property('validationEndpointUrl', conf.rest.token.validation.endpointUrl)
                .property('active', conf.rest.token.validation.active)
                .property('tokenReader', ref('tokenReader'))
                .property('enableAnonymousAccess', conf.rest.token.validation.enableAnonymousAccess)
                .property('authenticationSuccessHandler', ref('restAuthenticationSuccessHandler'))
                .property('authenticationFailureHandler', ref('restAuthenticationFailureHandler'))
                .property('restAuthenticationProvider', ref('restAuthenticationProvider'))
                .property('authenticationEventPublisher', ref('authenticationEventPublisher'))
                .property('requestMatcher', ref('restTokenValidationFilterRequestMatcher'))

        beans.bean('restExceptionTranslationFilter', ExceptionTranslationFilter)
                .constructorArg(ref('restAuthenticationEntryPoint'))
                .constructorArg(ref('restRequestCache'))
                .property('accessDeniedHandler', ref('restAccessDeniedHandler'))
                .property('authenticationTrustResolver', ref('authenticationTrustResolver'))
                .property('throwableAnalyzer', ref('throwableAnalyzer'))

        beans.bean('restRequestCache', NullRequestCache)

        beans.bean('callbackErrorHandler', DefaultCallbackErrorHandler)

        configureTokenBeans(beans, registry, conf)

        /* restAuthenticationProvider */
        beans.bean('restAuthenticationProvider', RestAuthenticationProvider)
                .property('tokenStorageService', ref('tokenStorageService'))
                .property('useJwt', true)
                .property('jwtService', ref('jwtService'))

        /* oauthUserDetailsService */
        beans.bean('oauthUserDetailsService', DefaultOauthUserDetailsService)
                .property('userDetailsService', ref('userDetailsService'))
                .property('preAuthenticationChecks', ref('preAuthenticationChecks'))

        // SecurityEventListener
        if (conf.useSecurityEventListener) {
            beans.bean('restSecurityEventListener', RestSecurityEventListener)

            Class publisherClass = restAuthenticationEventPublisherClass(conf)
            def publisher = beans.bean('authenticationEventPublisher', publisherClass)
            if (DefaultAuthenticationEventPublisher.isAssignableFrom(publisherClass)) {
                publisher.property('additionalExceptionMappings',
                        ([(NoStackUsernameNotFoundException.name): AuthenticationFailureBadCredentialsEvent.name] as Properties))
            }
        } else {
            beans.bean('authenticationEventPublisher', NullRestAuthenticationEventPublisher)
        }

        if (printStatusMessages) {
            println '... finished configuring Spring Security REST\n'
        }

        beans
    }

    /**
     * The class of the {@code authenticationEventPublisher} bean: the one set with
     * {@code authenticationEventPublisherBeanClass} when it implements {@link RestAuthenticationEventPublisher}, which
     * the plugin needs to publish the creation of a token, and {@link DefaultRestAuthenticationEventPublisher}
     * otherwise, with a warning when a class that does not implement it is configured.
     */
    private Class restAuthenticationEventPublisherClass(conf) {
        Class beanTypeResolverClass = conf.beanTypeResolverClass ?: BeanTypeResolver
        Class configured = beanTypeResolverClass.newInstance(conf, grailsApplication)
                .resolveType('authenticationEventPublisher', DefaultRestAuthenticationEventPublisher)
        if (RestAuthenticationEventPublisher.isAssignableFrom(configured)) {
            return configured
        }
        log.warn('The class {} set with authenticationEventPublisherBeanClass does not implement {}, which the Spring Security REST plugin needs to publish the creation of a token, so the authenticationEventPublisher bean stays a {}',
                configured.name, RestAuthenticationEventPublisher.name, DefaultRestAuthenticationEventPublisher.name)
        DefaultRestAuthenticationEventPublisher
    }

    /**
     * Defines the beans that generate, sign or encrypt, and store the tokens: JWTs by default, which are not stored,
     * signed unless {@code rest.token.storage.jwt.useEncryptedJwt} is set, in which case they are encrypted. A token
     * storage plugin defines its own {@code tokenStorageService} and {@code tokenGenerator} in place of these.
     */
    private void configureTokenBeans(SpringSecurityBeanDefinitionsPostProcessor beans, BeanRegistry registry, conf) {
        String jwtSecretValue = conf.rest.token.storage.jwt.secret

        /* tokenStorageService - defaults to JWT */
        beans.bean('tokenStorageService', JwtTokenStorageService)
                .property('jwtService', ref('jwtService'))
                .property('userDetailsService', ref('userDetailsService'))

        beans.bean('issuerClaimProvider', IssuerClaimProvider)
                .property('issuerName', conf.rest.token.generation.jwt.issuer)

        if (conf.rest.token.storage.jwt.useEncryptedJwt) {
            final jweAlgorithmValue = JWEAlgorithm.parse(conf.rest.token.generation.jwt.jweAlgorithm)
            registerJwtService(registry) { BeanRegistry.SupplierContext context ->
                new JwtService(keyProvider: context.bean('keyProvider', RSAKeyProvider), jweAlgorithm: jweAlgorithmValue)
            }
            beans.bean('tokenGenerator', EncryptedJwtTokenGenerator)
                    .property('jwtTokenStorageService', ref('tokenStorageService'))
                    .property('keyProvider', ref('keyProvider'))
                    .property('defaultExpiration', conf.rest.token.storage.jwt.expiration)
                    .property('defaultRefreshExpiration', conf.rest.token.storage.jwt.refreshExpiration)
                    .property('jweAlgorithm', jweAlgorithmValue)
                    .property('encryptionMethod', EncryptionMethod.parse(conf.rest.token.generation.jwt.encryptionMethod))

            if (conf.rest.token.storage.jwt.privateKeyPath instanceof CharSequence &&
                    conf.rest.token.storage.jwt.publicKeyPath instanceof CharSequence) {
                beans.bean('keyProvider', FileRSAKeyProvider)
                        .property('privateKeyPath', conf.rest.token.storage.jwt.privateKeyPath)
                        .property('publicKeyPath', conf.rest.token.storage.jwt.publicKeyPath)
            } else {
                beans.bean('keyProvider', DefaultRSAKeyProvider)
            }
            return
        }

        registerJwtService(registry) { BeanRegistry.SupplierContext context ->
            new JwtService(jwtSecret: jwtSecretValue)
        }

        if (conf.rest.token.storage.jwt.useSignedJwt) {
            checkJwtSecret(jwtSecretValue)

            beans.bean('tokenGenerator', SignedJwtTokenGenerator)
                    .property('jwtTokenStorageService', ref('tokenStorageService'))
                    .property('jwtSecret', jwtSecretValue)
                    .property('defaultExpiration', conf.rest.token.storage.jwt.expiration)
                    .property('defaultRefreshExpiration', conf.rest.token.storage.jwt.refreshExpiration)
                    .property('jwsAlgorithm', JWSAlgorithm.parse(conf.rest.token.generation.jwt.algorithm))
        } else {
            beans.bean('tokenGenerator', SecureRandomTokenGenerator)
        }
    }

    /**
     * Registers {@code jwtService} when no other bean has the name. It is registered here, before any bean
     * definitions post-processor runs, because {@link JwtService} is also a service of this plugin, which the services
     * plugin would otherwise register under the same name first, without the secret or the key provider.
     */
    private static void registerJwtService(BeanRegistry registry, Closure<JwtService> supplier) {
        if (registry.containsBean('jwtService')) {
            return
        }
        registry.registerBean('jwtService', JwtService) { BeanRegistry.Spec<JwtService> spec ->
            spec.supplier(supplier as Function<BeanRegistry.SupplierContext, JwtService>)
        }
    }

    @Override
    void doWithApplicationContext() {
        if (!springSecurityPluginsAreActive()) {
            return
        }
        def customClaimProvidersList = applicationContext.getBeanNamesForType(CustomClaimProvider).collect {
            applicationContext.getBean(it, CustomClaimProvider)
        }
        log.debug 'customClaimProvidersList = {}', customClaimProvidersList

        TokenGenerator tokenGenerator = applicationContext.getBean('tokenGenerator') as TokenGenerator

        if (tokenGenerator instanceof AbstractJwtTokenGenerator) {
            tokenGenerator.customClaimProviders = customClaimProvidersList
        }

    }

    private void checkJwtSecret(String jwtSecretValue) {
        if (!jwtSecretValue &&
                !pluginManager.hasGrailsPlugin('springSecurityRestGorm') &&
                !pluginManager.hasGrailsPlugin('springSecurityRestGrailsCache') &&
                !pluginManager.hasGrailsPlugin('springSecurityRestRedis') &&
                !pluginManager.hasGrailsPlugin('springSecurityRestMemcached')) {
            throw new Exception('A JWT secret must be defined. Please provide a value for the config property: grails.plugin.springsecurity.rest.token.storage.jwt.secret')
        }
    }

    /**
     * The encoders the {@code passwordEncoder} of the Spring Security core plugin chooses between by id.
     *
     * @deprecated the Spring Security core plugin defines {@code passwordEncoder}; use
     * {@link SpringSecurityCoreGrailsPlugin#idToPasswordEncoder(ConfigObject)}
     */
    @Deprecated
    Map<String, PasswordEncoder> idToPasswordEncoder(ConfigObject conf) {
        SpringSecurityCoreGrailsPlugin.idToPasswordEncoder(conf)
    }

    private boolean springSecurityPluginsAreActive() {
        loadDefaultSettings()
        restIsActive()
    }

    private void loadDefaultSettings() {
        defaultSettingsLoaded = true
        def conf = SpringSecurityUtils.securityConfig
        if (conf && conf.active) {
            SpringSecurityUtils.loadSecondaryConfig 'DefaultRestSecurityConfig'
        }
    }

    private static boolean restIsActive() {
        def conf = SpringSecurityUtils.securityConfig
        conf && conf.active && conf.rest.active
    }

}

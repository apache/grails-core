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

import com.nimbusds.jose.JWEAlgorithm

import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.core.env.MapPropertySource
import org.springframework.core.type.AnnotationMetadata
import org.springframework.security.authentication.DefaultAuthenticationEventPublisher
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent
import org.springframework.security.crypto.password.DelegatingPasswordEncoder
import org.springframework.security.crypto.password.NoOpPasswordEncoder
import org.springframework.security.web.access.AccessDeniedHandlerImpl
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.User
import spock.lang.Specification
import spock.lang.Unroll

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.rest.authentication.DefaultRestAuthenticationEventPublisher
import grails.plugin.springsecurity.rest.authentication.NullRestAuthenticationEventPublisher
import grails.plugin.springsecurity.rest.credentials.DefaultJsonPayloadCredentialsExtractor
import grails.plugin.springsecurity.rest.credentials.RequestParamsCredentialsExtractor
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenAccessDeniedHandler
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenAuthenticationEntryPoint
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenAuthenticationFailureHandler
import grails.plugin.springsecurity.rest.token.bearer.BearerTokenReader
import grails.plugin.springsecurity.rest.token.AccessToken
import grails.plugin.springsecurity.rest.token.generation.SecureRandomTokenGenerator
import grails.plugin.springsecurity.rest.token.generation.TokenGenerator
import grails.plugin.springsecurity.rest.token.generation.jwt.DefaultRSAKeyProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.EncryptedJwtTokenGenerator
import grails.plugin.springsecurity.rest.token.generation.jwt.FileRSAKeyProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.IssuerClaimProvider
import grails.plugin.springsecurity.rest.token.generation.jwt.SignedJwtTokenGenerator
import grails.plugin.springsecurity.rest.token.reader.HttpHeaderTokenReader
import grails.plugin.springsecurity.rest.token.storage.jwt.JwtTokenStorageService
import grails.plugin.springsecurity.userdetails.NoStackUsernameNotFoundException
import grails.plugin.springsecurity.web.GrailsSecurityFilterChain
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.plugins.services.ServicesGrailsPlugin

/**
 * Starts applications with the core and REST plugins through the plugin lifecycle an application starts with, to see
 * which plugin or application defines each bean of the REST plugin.
 */
class RestPluginBeanRegistrationSpec extends Specification {

    private static final String SECRET = 'a-jwt-secret-that-is-long-enough-for-hs256'
    private static final Map<String, Object> ENCRYPTED = ['rest.token.storage.jwt.useEncryptedJwt': true]
    private static final Map<String, Object> KEY_FILES = ['rest.token.storage.jwt.privateKeyPath': 'private.der',
                                                          'rest.token.storage.jwt.publicKeyPath' : 'public.der']

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the plugin defines each of its beans once, in place of the core ones, and its provider and filters are used'() {
        when: 'an application that does not allow a bean definition to be replaced starts with both plugins'
        start(['rest.token.storage.jwt.secret': SECRET], [], false, RestSecurityApplication)

        then: 'the REST plugin defines the event publisher, and the core plugin the password encoder and its other beans'
        context.getBean('passwordEncoder') instanceof DelegatingPasswordEncoder
        definedBy('passwordEncoder') == 'springSecurityCore'
        context.getBean('authenticationEventPublisher') instanceof NullRestAuthenticationEventPublisher
        definedBy('authenticationEventPublisher') == 'springSecurityRest'
        definedBy('userDetailsService') == 'springSecurityCore'

        and: 'the token beans are the JWT ones, and the plugin gave the token generator its claim providers'
        context.getBean('tokenStorageService') instanceof JwtTokenStorageService
        definedBy('tokenStorageService') == 'springSecurityRest'
        context.getBean('tokenGenerator') instanceof SignedJwtTokenGenerator
        context.getBean('tokenGenerator').customClaimProviders*.class == [IssuerClaimProvider]

        and: 'the provider the plugin registered is the first of the authentication manager'
        SpringSecurityUtils.providerNames.first() == 'restAuthenticationProvider'
        context.getBean('authenticationManager').providers.first().is(context.getBean('restAuthenticationProvider'))

        and: 'the filters the plugin registered are in the filter chain, at their positions'
        SpringSecurityUtils.orderedFilters[SecurityFilterPosition.FORM_LOGIN_FILTER.order + 1] == 'restAuthenticationFilter'
        SpringSecurityUtils.orderedFilters[SecurityFilterPosition.ANONYMOUS_FILTER.order + 1] == 'restTokenValidationFilter'
        SpringSecurityUtils.orderedFilters[SecurityFilterPosition.EXCEPTION_TRANSLATION_FILTER.order - 5] == 'restExceptionTranslationFilter'
        List filters = context.getBean('securityFilterChains', List).collect { GrailsSecurityFilterChain chain -> chain.filters }.first()
        filters.indexOf(context.getBean('restAuthenticationFilter')) == filters.indexOf(context.getBean('authenticationProcessingFilter')) + 1
        filters.indexOf(context.getBean('restTokenValidationFilter')) == filters.indexOf(context.getBean('anonymousAuthenticationFilter')) + 1
        filters.indexOf(context.getBean('restExceptionTranslationFilter')) < filters.indexOf(context.getBean('exceptionTranslationFilter'))
    }

    @Unroll
    void 'the token beans follow the configuration: #description'() {
        when:
        start(config)

        then:
        definition('tokenGenerator').beanClass == tokenGenerator
        definedBy('tokenGenerator') == 'springSecurityRest'
        definition('jwtService').beanClass == JwtService
        context.containsBeanDefinition('keyProvider') == (keyProvider != null)
        keyProvider == null || definition('keyProvider').beanClass == keyProvider
        definition('tokenStorageService').beanClass == JwtTokenStorageService

        where:
        description            | config                                         || tokenGenerator             | keyProvider
        'signed tokens'        | ['rest.token.storage.jwt.secret': SECRET]      || SignedJwtTokenGenerator    | null
        'random tokens'        | ['rest.token.storage.jwt.useSignedJwt': false] || SecureRandomTokenGenerator | null
        'encrypted tokens'     | ENCRYPTED                                      || EncryptedJwtTokenGenerator | DefaultRSAKeyProvider
        'encrypted, key files' | ENCRYPTED + KEY_FILES                          || EncryptedJwtTokenGenerator | FileRSAKeyProvider
    }

    void 'the JWT service of the plugin reads the tokens, also where the services plugin registers the services of the plugin: #description'() {
        when: 'the application starts with the services plugin, and the JWT service is one of the services it registers'
        start(config, [ServicesGrailsPlugin], false, ServiceArtefactsApplication)
        JwtService jwtService = context.getBean('jwtService', JwtService)

        then: 'the JWT service is the one of the REST plugin, with the secret, or the key provider and the algorithm'
        context.getBeanNamesForType(JwtService) == ['jwtService'] as String[]
        jwtService.jwtSecret == jwtSecret
        jwtService.keyProvider.is(encrypted ? context.getBean('keyProvider') : null)
        jwtService.jweAlgorithm == (encrypted ? JWEAlgorithm.RSA_OAEP_256 : null)

        and: 'it reads the tokens the token generator generates'
        AccessToken token = context.getBean('tokenGenerator', TokenGenerator).generateAccessToken(
                new User('user', 'password', [new SimpleGrantedAuthority('ROLE_USER')]))
        jwtService.parse(token.accessToken).JWTClaimsSet.subject == 'user'

        where:
        description        | config                                                                                       || jwtSecret | encrypted
        'signed tokens'    | ['rest.token.storage.jwt.secret': SECRET]                                                     || SECRET    | false
        'encrypted tokens' | ENCRYPTED + ['rest.token.generation.jwt.jweAlgorithm': JWEAlgorithm.RSA_OAEP_256.name]       || null      | true
    }

    void 'the services plugin registers jwtService before a bean that backs off when the name is taken is read'() {
        when: 'the REST plugin registers nothing, and a configuration read with the auto-configurations declares jwtService as a beans block does'
        start(['rest.active': false], [ServicesGrailsPlugin], false, BackingOffJwtServiceApplication)

        then: 'the JWT service is the service the services plugin registers, which has no secret'
        context.getBeanNamesForType(JwtService) == ['jwtService'] as String[]
        context.getBean('jwtService', JwtService).jwtSecret == null
        !(context.beanFactory.getBeanDefinition('jwtService') instanceof AnnotatedBeanDefinition)
    }

    @Unroll
    void 'the token reader and the handlers follow useBearerToken #useBearerToken'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, 'rest.token.validation.useBearerToken': useBearerToken,
               'rest.token.validation.enableAnonymousAccess': true])

        then:
        definition('tokenReader').beanClass == tokenReader
        definition('restAuthenticationEntryPoint').beanClass == entryPoint
        definition('restAccessDeniedHandler').beanClass == accessDeniedHandler
        definition('restAuthenticationFailureHandler').beanClass == failureHandler
        property('restTokenValidationFilter', 'enableAnonymousAccess') == true
        property('accessTokenJsonRenderer', 'useBearerToken') == useBearerToken

        where:
        useBearerToken || tokenReader           | entryPoint                          | accessDeniedHandler            | failureHandler
        true           || BearerTokenReader     | BearerTokenAuthenticationEntryPoint | BearerTokenAccessDeniedHandler | BearerTokenAuthenticationFailureHandler
        false          || HttpHeaderTokenReader | Http403ForbiddenEntryPoint          | AccessDeniedHandlerImpl        | RestAuthenticationFailureHandler
    }

    void 'without bearer tokens the failure handler answers with the configured status, or 401 when none is set'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, 'rest.token.validation.useBearerToken': false,
               'rest.login.failureStatusCode': failureStatusCode])

        then:
        property('restAuthenticationFailureHandler', 'statusCode') == statusCode

        where:
        failureStatusCode || statusCode
        403               || 403
        0                 || 401
    }

    @Unroll
    void 'the login beans follow the configuration: #description'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET] + config)

        then:
        context.containsBeanDefinition('restAuthenticationFilter') == login
        context.containsBeanDefinition('restLogoutFilter') == login
        (SpringSecurityUtils.orderedFilters[SecurityFilterPosition.FORM_LOGIN_FILTER.order + 1] == 'restAuthenticationFilter') == login
        context.containsBeanDefinition('credentialsExtractor') == (credentialsExtractor != null)
        credentialsExtractor == null || definition('credentialsExtractor').beanClass == credentialsExtractor

        where:
        description           | config                                           || login | credentialsExtractor
        'JSON credentials'    | [:]                                              || true  | DefaultJsonPayloadCredentialsExtractor
        'request parameters'  | ['rest.login.useRequestParamsCredentials': true] || true  | RequestParamsCredentialsExtractor
        'no extractor'        | ['rest.login.useJsonCredentials': false]         || true  | null
        'login inactive'      | ['rest.login.active': false]                     || false | null
    }

    void 'with the security event listener the REST event publisher and listener are defined'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, useSecurityEventListener: true])

        then:
        definition('authenticationEventPublisher').beanClass == DefaultRestAuthenticationEventPublisher
        definedBy('authenticationEventPublisher') == 'springSecurityRest'
        definition('restSecurityEventListener').beanClass == RestSecurityEventListener
    }

    void 'the REST event publisher maps the exceptions the core event publisher maps'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, useSecurityEventListener: true])

        then:
        property('authenticationEventPublisher', 'additionalExceptionMappings') ==
                ([(NoStackUsernameNotFoundException.name): AuthenticationFailureBadCredentialsEvent.name] as Properties)
    }

    void 'the class of the event publisher can be configured to one that implements the REST event publisher'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, useSecurityEventListener: true,
               authenticationEventPublisherBeanClass: CustomRestEventPublisher.name])

        then:
        definition('authenticationEventPublisher').beanClass == CustomRestEventPublisher
        property('authenticationEventPublisher', 'additionalExceptionMappings') ==
                ([(NoStackUsernameNotFoundException.name): AuthenticationFailureBadCredentialsEvent.name] as Properties)
    }

    void 'a configured event publisher class that does not implement the REST event publisher is not used'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, useSecurityEventListener: true,
               authenticationEventPublisherBeanClass: DefaultAuthenticationEventPublisher.name])

        then:
        definition('authenticationEventPublisher').beanClass == DefaultRestAuthenticationEventPublisher
    }

    void 'the REST event publisher is used when no event publisher class is configured'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, useSecurityEventListener: true])

        then:
        definition('authenticationEventPublisher').beanClass == DefaultRestAuthenticationEventPublisher
    }

    void 'the class of the password encoder can be configured'() {
        when:
        start(['rest.token.storage.jwt.secret': SECRET, passwordEncoderBeanClass: PasswordEncoderSubclass.name])

        then:
        definition('passwordEncoder').beanClass == PasswordEncoderSubclass
        definedBy('passwordEncoder') == 'springSecurityCore'
    }

    void 'signed tokens need a JWT secret'() {
        when:
        start([:])

        then:
        Exception e = thrown()
        rootCause(e).message.contains('grails.plugin.springsecurity.rest.token.storage.jwt.secret')
    }

    void 'when the REST plugin is not active it defines no beans and registers nothing'() {
        when:
        start(['rest.active': false])

        then:
        !context.containsBeanDefinition('restAuthenticationProvider')
        !context.containsBeanDefinition('tokenStorageService')
        definedBy('passwordEncoder') == 'springSecurityCore'
        !SpringSecurityUtils.providerNames.contains('restAuthenticationProvider')
        !SpringSecurityUtils.orderedFilters.containsValue('restTokenValidationFilter')
    }

    @Unroll
    void 'a bean a plugin defines in doWithSpring is the one the application gets when the plugin loads #when the REST plugin'() {
        when: 'an application that does not allow a bean definition to be replaced starts with the plugin'
        start(['rest.token.storage.jwt.secret': SECRET], [pluginClass])

        then: 'the beans of that plugin are the only definitions of their names'
        definition('tokenStorageService').beanClass == ReplacingTokenStorageService
        definedBy('tokenStorageService') == null
        definition('tokenGenerator').beanClass == ReplacingTokenGenerator
        definedBy('tokenGenerator') == null
        definition('passwordEncoder').beanClass == NoOpPasswordEncoder
        definedBy('passwordEncoder') == null

        and: 'the REST plugin defined its other beans'
        definedBy('restAuthenticationProvider') == 'springSecurityRest'
        definition('jwtService').beanClass == ReplacingJwtService

        where:
        when     | pluginClass
        'before' | BeforeRestReplacingGrailsPlugin
        'after'  | AfterRestReplacingGrailsPlugin
    }

    void 'a bean the application defines replaces the one of the plugin, as one in resources.groovy does'() {
        when: 'the application defines tokenStorageService in doWithSpring, which registers where resources.groovy does'
        start(['rest.token.storage.jwt.secret': SECRET], [], true, TokenStorageApplication)

        then:
        definition('tokenStorageService').beanClass == ReplacingTokenStorageService
        definedBy('tokenStorageService') == null
    }

    /**
     * Starts an application with the core and REST plugins, and the given ones between them. Without an application
     * class only the bean definitions are registered; with one the application starts and creates its beans.
     */
    private void start(Map<String, Object> securityConfig, List<Class> extraPlugins = [], boolean allowBeanDefinitionOverriding = false,
                       Class<? extends GrailsAutoConfiguration> applicationClass = null) {
        context = applicationClass ? new AnnotationConfigApplicationContext() : new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = allowBeanDefinitionOverriding
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false,
                'grails.plugin.springsecurity.interceptUrlMap'   : [[pattern: '/**', access: ['permitAll']]]]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        def discovery = new DefaultPluginDiscovery(([SpringSecurityCoreGrailsPlugin] + extraPlugins + [SpringSecurityRestGrailsPlugin]) as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [applicationClass ?: RestPluginBeanRegistrationSpec] as Class<?>[])
        if (applicationClass) {
            context.register(applicationClass)
        }
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.refresh()
    }

    private BeanDefinition definition(String beanName) {
        context.beanFactory.getBeanDefinition(beanName)
    }

    private String definedBy(String beanName) {
        definition(beanName).getAttribute(SpringSecurityBeanDefinitionsPostProcessor.DEFINED_BY_ATTRIBUTE)
    }

    private Object property(String beanName, String propertyName) {
        Object value = definition(beanName).propertyValues.get(propertyName)
        value instanceof RuntimeBeanReference ? ((RuntimeBeanReference) value).beanName : value
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause.cause != null && !cause.cause.is(cause)) {
            cause = cause.cause
        }
        cause
    }

    /** Registers the bean definitions and creates no beans, many of which need services the plugins do not have here. */
    static class DefinitionsOnlyApplicationContext extends AnnotationConfigApplicationContext {

        @Override
        protected void finishBeanFactoryInitialization(ConfigurableListableBeanFactory beanFactory) {
            beanFactory.freezeConfiguration()
        }
    }
}

class RestSecurityApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

class TokenStorageApplication extends RestSecurityApplication {

    @Override
    Closure doWithSpring() {
        { ->
            tokenStorageService(ReplacingTokenStorageService)
        }
    }
}

class BeforeRestReplacingGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityCore']
    def loadBefore = ['springSecurityRest']

    @Override
    Closure doWithSpring() {
        ReplacingRestBeans.DEFINITIONS
    }
}

class AfterRestReplacingGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityRest']

    @Override
    Closure doWithSpring() {
        ReplacingRestBeans.DEFINITIONS
    }
}

class ReplacingRestBeans {

    static final Closure DEFINITIONS = { ->
        jwtService(ReplacingJwtService)
        tokenStorageService(ReplacingTokenStorageService)
        tokenGenerator(ReplacingTokenGenerator)
        passwordEncoder(NoOpPasswordEncoder) { bean ->
            bean.factoryMethod = 'getInstance'
        }
    }
}

class ReplacingTokenStorageService extends JwtTokenStorageService {
}

class ReplacingJwtService extends JwtService {
}

class ServiceArtefactsApplication extends RestSecurityApplication {

    @Override
    Collection<Class> classes() {
        [JwtService, RestOauthService]
    }
}

/** Imports the configuration with the conditional jwtService the way the auto-configurations are imported, after the application's own. */
@Import(BackingOffJwtServiceImports)
class BackingOffJwtServiceApplication extends ServiceArtefactsApplication {
}

class BackingOffJwtServiceImports implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        [BackingOffJwtServiceConfiguration.name] as String[]
    }
}

/** What {@code bean('jwtService', JwtService).conditionalOnMissingBeanName()} in a beans block compiles to. */
@Configuration(proxyBeanMethods = false)
class BackingOffJwtServiceConfiguration {

    @Bean('jwtService')
    @ConditionalOnMissingBean(name = 'jwtService')
    JwtService jwtService() {
        new JwtService(jwtSecret: 'the secret of the configuration')
    }
}

class ReplacingTokenGenerator extends SecureRandomTokenGenerator {
}

class CustomRestEventPublisher extends DefaultRestAuthenticationEventPublisher {
}

class PasswordEncoderSubclass extends DelegatingPasswordEncoder {

    PasswordEncoderSubclass(String idForEncode, Map encoders) {
        super(idForEncode, encoders)
    }
}

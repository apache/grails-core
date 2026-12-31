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
package grails.plugin.springsecurity

import grails.plugin.springsecurity.access.NullAfterInvocationProvider
import grails.plugin.springsecurity.access.intercept.NullAfterInvocationManager
import grails.plugin.springsecurity.access.vote.AuthenticatedVetoableDecisionManager
import grails.plugin.springsecurity.access.vote.ClosureVoter
import grails.plugin.springsecurity.authentication.DigestDaoAuthenticationProvider
import grails.plugin.springsecurity.authentication.GrailsAnonymousAuthenticationProvider
import grails.plugin.springsecurity.authentication.NullAuthenticationEventPublisher
import grails.plugin.springsecurity.cache.SpringUserCacheFactoryBean
import grails.plugin.springsecurity.componentbased.ComponentBasedConfigBlender
import grails.plugin.springsecurity.userdetails.DefaultPostAuthenticationChecks
import grails.plugin.springsecurity.userdetails.DefaultPreAuthenticationChecks
import grails.plugin.springsecurity.userdetails.GormUserDetailsService
import grails.plugin.springsecurity.userdetails.NoStackUsernameNotFoundException
import grails.plugin.springsecurity.web.GrailsRedirectStrategy
import grails.plugin.springsecurity.web.NullFilterChainValidator
import grails.plugin.springsecurity.web.SavedRequestMatcher
import grails.plugin.springsecurity.web.SecurityRequestHolderFilter
import grails.plugin.springsecurity.web.UpdateRequestContextHolderExceptionTranslationFilter
import grails.plugin.springsecurity.web.access.AjaxAwareAccessDeniedHandler
import grails.plugin.springsecurity.web.access.DefaultThrowableAnalyzer
import grails.plugin.springsecurity.web.access.GrailsWebInvocationPrivilegeEvaluator
import grails.plugin.springsecurity.web.access.expression.WebExpressionVoter
import grails.plugin.springsecurity.web.access.intercept.AnnotationFilterInvocationDefinition
import grails.plugin.springsecurity.web.access.intercept.ChannelFilterInvocationSecurityMetadataSourceFactoryBean
import grails.plugin.springsecurity.web.access.intercept.InterceptUrlMapFilterInvocationDefinition
import grails.plugin.springsecurity.web.access.intercept.RequestmapFilterInvocationDefinition
import grails.plugin.springsecurity.web.authentication.AjaxAwareAuthenticationEntryPoint
import grails.plugin.springsecurity.web.authentication.AjaxAwareAuthenticationFailureHandler
import grails.plugin.springsecurity.web.authentication.AjaxAwareAuthenticationSuccessHandler
import grails.plugin.springsecurity.web.authentication.FilterProcessUrlRequestMatcher
import grails.plugin.springsecurity.web.authentication.GrailsUsernamePasswordAuthenticationFilter
import grails.plugin.springsecurity.web.authentication.LoginFormOrFallbackEntryPointFactoryBean
import grails.plugin.springsecurity.web.authentication.logout.MutableLogoutFilter
import grails.plugin.springsecurity.web.authentication.preauth.x509.ClosureX509PrincipalExtractor
import grails.plugin.springsecurity.web.authentication.preauth.x509.NullAuthenticationFailureHandler
import grails.plugin.springsecurity.web.authentication.preauth.x509.NullAuthenticationSuccessHandler
import grails.plugin.springsecurity.web.authentication.rememberme.GormPersistentTokenRepository
import grails.plugin.springsecurity.web.authentication.switchuser.NullSwitchUserAuthorityChanger
import grails.plugin.springsecurity.web.filter.DebugFilter
import grails.plugin.springsecurity.web.filter.GrailsAnonymousAuthenticationFilter

import grails.plugin.springsecurity.web.filter.GrailsRememberMeAuthenticationFilter
import grails.plugin.springsecurity.web.filter.IpAddressFilter
import grails.plugin.springsecurity.web.filter.StartupGateFilter
import grails.plugins.Plugin
import grails.spring.BeanBuilder
import groovy.util.logging.Slf4j
import org.grails.web.config.http.GrailsFilters
import org.grails.web.mime.HttpServletResponseExtension
import org.springframework.beans.SimpleTypeConverter
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean
import org.springframework.cache.jcache.JCacheCacheManager
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import org.springframework.expression.spel.standard.SpelExpressionParser
import org.springframework.security.authentication.event.LoggerListener
import org.springframework.security.access.expression.DenyAllPermissionEvaluator
import org.springframework.security.access.hierarchicalroles.RoleHierarchyAuthoritiesMapper
import org.springframework.security.access.intercept.AfterInvocationProviderManager
import org.springframework.security.access.intercept.NullRunAsManager
import org.springframework.security.access.vote.AuthenticatedVoter
import org.springframework.security.access.vote.RoleHierarchyVoter
import org.springframework.security.authentication.AccountStatusUserDetailsChecker
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.authentication.AuthenticationTrustResolverImpl
import org.springframework.security.authentication.DefaultAuthenticationEventPublisher
import org.springframework.security.authentication.ProviderManager
import org.springframework.security.authentication.RememberMeAuthenticationProvider
import org.springframework.security.authentication.dao.DaoAuthenticationProvider
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent
import org.springframework.security.core.context.SecurityContextHolder as SCH
import org.springframework.security.core.userdetails.UserDetailsByNameServiceWrapper
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.cache.NullUserCache
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.DelegatingPasswordEncoder
import org.springframework.security.crypto.password.LdapShaPasswordEncoder
import org.springframework.security.crypto.password.Md4PasswordEncoder
import org.springframework.security.crypto.password.MessageDigestPasswordEncoder
import org.springframework.security.crypto.password.NoOpPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder
import org.springframework.security.crypto.password.StandardPasswordEncoder
import org.springframework.security.crypto.scrypt.SCryptPasswordEncoder
import org.springframework.security.web.FilterChainProxy
import org.springframework.security.web.PortMapperImpl
import org.springframework.security.web.PortResolverImpl
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandlerImpl
import org.springframework.security.web.access.channel.ChannelDecisionManagerImpl
import org.springframework.security.web.access.channel.ChannelProcessingFilter
import org.springframework.security.web.access.channel.InsecureChannelProcessor
import org.springframework.security.web.access.channel.RetryWithHttpEntryPoint
import org.springframework.security.web.access.channel.RetryWithHttpsEntryPoint
import org.springframework.security.web.access.channel.SecureChannelProcessor
import org.springframework.security.web.access.expression.DefaultWebSecurityExpressionHandler
import org.springframework.security.web.access.intercept.FilterSecurityInterceptor
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler
import org.springframework.security.web.authentication.logout.SimpleUrlLogoutSuccessHandler
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationProvider
import org.springframework.security.web.authentication.preauth.x509.SubjectDnX509PrincipalExtractor
import org.springframework.security.web.authentication.preauth.x509.X509AuthenticationFilter
import org.springframework.security.web.authentication.rememberme.InMemoryTokenRepositoryImpl
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices
import org.springframework.security.web.authentication.rememberme.TokenBasedRememberMeServices
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy
import org.springframework.security.web.authentication.session.SessionFixationProtectionStrategy
import org.springframework.security.web.authentication.switchuser.SwitchUserFilter
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter
import org.springframework.security.web.authentication.www.DigestAuthenticationEntryPoint
import org.springframework.security.web.authentication.www.DigestAuthenticationFilter
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.SecurityContextPersistenceFilter
import org.springframework.security.web.firewall.DefaultHttpFirewall
import org.springframework.security.web.savedrequest.HttpSessionRequestCache
import org.springframework.security.web.savedrequest.NullRequestCache
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter
import org.springframework.security.web.session.HttpSessionEventPublisher

import jakarta.servlet.DispatcherType

import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.innerBean
import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.ref

/**
 * @author Burt Beckwith
 */
@Slf4j
class SpringSecurityCoreGrailsPlugin extends Plugin {

    public static final String ENCODING_ID_BCRYPT = 'bcrypt'
    private static final String LOGIN_FORM_ENTRY_POINT_BEAN = 'loginFormAuthenticationEntryPoint'
    private static final String PLUGIN_NAME = 'springSecurityCore'
    private static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'springSecurityCoreBeanDefinitionsPostProcessor'
    public static final String ENCODING_ID_LDAP = 'ldap'
    public static final String ENCODING_ID_MD4 = 'MD4'
    public static final String ENCODING_ID_MD5 = 'MD5'
    public static final String ENCODING_ID_NOOP = 'noop'
    public static final String ENCODING_ID_PBKDF2 = 'pbkdf2'
    public static final String ENCODING_ID_SCRYPT = 'scrypt'
    public static final String ENCODING_ID_ARGON2 = 'argon2'
    public static final String ENCODING_ID_SHA1 = 'SHA-1'
    public static final String ENCODING_IDSHA256 = 'SHA-256'

    String grailsVersion = '7.0.0 > *'
    List observe = ['controllers']
    List loadAfter = ['controllers', 'hibernate', 'services']
    String author = 'Burt Beckwith'
    String authorEmail = ''
    String title = 'Spring Security Core Plugin'
    String description = 'Spring Security Core plugin'
    String documentation = 'https://grails.apache.org/documentation.html'
    String license = 'APACHE'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org']
    def issueManagement = [url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']
    def profiles = ['web']

    private beanTypeResolver
    private boolean securityUtilsInitialized

    /**
     * Defines no beans. The plugins that extend this one, and applications, read the security
     * configuration and register their filters, providers, voters and handlers through
     * {@link SpringSecurityUtils} from their own {@code doWithSpring} hooks, which all run before any
     * {@link #beanRegistrar() bean registrar}, so it is set up for this application here, ahead of them.
     */
    @Override
    void doWithSpring(BeanBuilder beans) {
        initializeSecurityUtils()
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment env ->
            SpringSecurityBeanDefinitionsPostProcessor definitions = buildBeanDefinitions()
            definitions?.registerWith(registry, BEAN_DEFINITIONS_POST_PROCESSOR)
        } as BeanRegistrar
    }

    private void initializeSecurityUtils() {
        ReflectionUtils.application = SpringSecurityUtils.application = grailsApplication
        SpringSecurityUtils.resetSecurityConfig()
        securityUtilsInitialized = true
    }

    private SpringSecurityBeanDefinitionsPostProcessor buildBeanDefinitions() {
        if (!securityUtilsInitialized) {
            initializeSecurityUtils()
        }

        ConfigObject conf = SpringSecurityUtils.securityConfig
        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true
        if (!conf || !conf.active) {
            if (printStatusMessages) {
                String message = '\n\nSpring Security is disabled, not loading\n\n'
                log.info message
                println message
            }
            return null
        }

        log.trace 'beanRegistrar'

        if (printStatusMessages) {
            String message = '\nConfiguring Spring Security Core ...'
            log.info message
            println message
        }

        if (log.traceEnabled) {
            def sb = new StringBuilder('Spring Security configuration:\n')
            def flatConf = conf.flatten()
            for (key in flatConf.keySet().sort()) {
                def value = flatConf[key]
                sb << '\t' << key << ': '
                if (value instanceof Closure) {
                    sb << '(closure)'
                }
                else {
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

        def strategyName = conf.sch.strategyName
        if (strategyName instanceof CharSequence) {
            SCH.strategyName = strategyName.toString()
        }
        log.trace 'Using SecurityContextHolder strategy {}', SCH.strategyName

        Class beanTypeResolverClass = conf.beanTypeResolverClass ?: BeanTypeResolver
        beanTypeResolver = beanTypeResolverClass.newInstance(conf, grailsApplication)

        def beans = new SpringSecurityBeanDefinitionsPostProcessor(PLUGIN_NAME, SpringSecurityBeanDefinitionsPostProcessor.CORE_ORDER)

        beans.bean('springSecurityBeanFactoryPostProcessor', classFor('springSecurityBeanFactoryPostProcessor', SpringSecurityBeanFactoryPostProcessor))

        if (conf.rejectRequestsDuringStartup) {
            // the embedded server accepts requests before doWithApplicationContext builds the security
            // filter chains, so reject all requests until the application has started instead of serving them unsecured
            beans.bean('springSecurityStartupGateFilter', classFor('springSecurityStartupGateFilter', StartupGateFilter))

            beans.bean('springSecurityStartupGateRegistrationBean', classFor('springSecurityStartupGateRegistrationBean', FilterRegistrationBean))
                    .property('filter', ref('springSecurityStartupGateFilter'))
                    .property('urlPatterns', ['/*'])
                    .property('dispatcherTypes', EnumSet.of(DispatcherType.ERROR, DispatcherType.REQUEST))
                    // leave the highest precedence to filters that answer requests themselves while
                    // the application starts, such as a startup progress page
                    .property('order', Ordered.HIGHEST_PRECEDENCE + 1)
        }

        // configure the filter and optionally the listener
        beans.bean('springSecurityFilterChainRegistrationBean', classFor('springSecurityFilterChainRegistrationBean', FilterRegistrationBean))
                .property('filter', ref('springSecurityFilterChain'))
                .property('urlPatterns', ['/*'])
                .property('dispatcherTypes', EnumSet.of(DispatcherType.ERROR, DispatcherType.REQUEST))
                .property('order', GrailsFilters.SPRING_SECURITY_FILTER_CHAIN.order)

        if (conf.useHttpSessionEventPublisher) {
            log.trace 'Configuring HttpSessionEventPublisher'
            beans.bean('httpSessionEventPublisher', classFor('httpSessionEventPublisher', ServletListenerRegistrationBean))
                    .property('listener', innerBean(HttpSessionEventPublisher))
        }

        /** springSecurityFilterChain */
        configureFilterChain beans, conf

        // securityRequestHolderFilter
        beans.bean('securityRequestHolderFilter', classFor('securityRequestHolderFilter', SecurityRequestHolderFilter))
                .property('useHeaderCheckChannelSecurity', conf.secureChannel.useHeaderCheckChannelSecurity)
                .property('secureHeaderName', conf.secureChannel.secureHeaderName) // 'X-Forwarded-Proto'
                .property('secureHeaderValue', conf.secureChannel.secureHeaderValue) // 'http'
                .property('insecureHeaderName', conf.secureChannel.insecureHeaderName) // 'X-Forwarded-Proto'
                .property('insecureHeaderValue', conf.secureChannel.insecureHeaderValue) // 'https'
                .property('portMapper', ref('portMapper'))
                .property('portResolver', ref('portResolver'))

        // logout
        configureLogout beans, conf

        /** securityContextRepository */
        beans.bean('securityContextRepository', classFor('securityContextRepository', HttpSessionSecurityContextRepository))
                .property('allowSessionCreation', conf.scr.allowSessionCreation) // true
                .property('disableUrlRewriting', conf.scr.disableUrlRewriting) // true
                .property('springSecurityContextKey', conf.scr.springSecurityContextKey) // SPRING_SECURITY_CONTEXT
                .property('trustResolver', ref('authenticationTrustResolver'))

        /** securityContextPersistenceFilter */
        beans.bean('securityContextPersistenceFilter', classFor('securityContextPersistenceFilter', SecurityContextPersistenceFilter))
                .constructorArg(ref('securityContextRepository'))
                .property('forceEagerSessionCreation', conf.scpf.forceEagerSessionCreation) // false

        /** authenticationProcessingFilter */
        configureAuthenticationProcessingFilter beans, conf

        /** securityContextHolderAwareRequestFilter */
        beans.bean('securityContextHolderAwareRequestFilter', classFor('securityContextHolderAwareRequestFilter', SecurityContextHolderAwareRequestFilter))
                .property('authenticationEntryPoint', ref('authenticationEntryPoint'))
                .property('authenticationManager', ref('authenticationManager'))
                .property('logoutHandlers', ref('logoutHandlers'))
                .property('trustResolver', ref('authenticationTrustResolver'))

        /** rememberMeAuthenticationFilter */
        beans.bean('rememberMeAuthenticationFilter', classFor('rememberMeAuthenticationFilter', GrailsRememberMeAuthenticationFilter))
                .constructorArg(ref('authenticationManager'))
                .constructorArg(ref('rememberMeServices'))
                .constructorArg(ref('requestCache'))
                .property('authenticationSuccessHandler', ref('authenticationSuccessHandler'))
                .property('createSessionOnSuccess', conf.rememberMe.createSessionOnSuccess) // true

        beans.bean('userDetailsChecker', classFor('userDetailsChecker', AccountStatusUserDetailsChecker))

        beans.bean('authoritiesMapper', classFor('authoritiesMapper', RoleHierarchyAuthoritiesMapper))
                .constructorArg(ref('roleHierarchy'))

        /** rememberMeServices */
        if (conf.rememberMe.persistent) {
            log.trace 'Configuring persistent remember-me'
            def rememberMeServices = beans.bean('rememberMeServices', classFor('rememberMeServices', PersistentTokenBasedRememberMeServices))
                    .constructorArg(conf.rememberMe.key)
                    .constructorArg(ref('userDetailsService'))
                    .constructorArg(ref('tokenRepository'))
            configureRememberMeServices rememberMeServices, conf
            rememberMeServices
                    .property('seriesLength', conf.rememberMe.persistentToken.seriesLength) // 16
                    .property('tokenLength', conf.rememberMe.persistentToken.tokenLength) // 16

            beans.bean('tokenRepository', classFor('tokenRepository', GormPersistentTokenRepository))
        }
        else {
            log.trace 'Configuring non-persistent remember-me'
            def rememberMeServices = beans.bean('rememberMeServices', classFor('rememberMeServices', TokenBasedRememberMeServices))
                    .constructorArg(conf.rememberMe.key)
                    .constructorArg(ref('userDetailsService'))
            configureRememberMeServices rememberMeServices, conf

            // register a lightweight impl so there's a bean in either case
            beans.bean('tokenRepository', classFor('tokenRepository', InMemoryTokenRepositoryImpl))
        }

        /** anonymousAuthenticationFilter */
        beans.bean('anonymousAuthenticationFilter', classFor('anonymousAuthenticationFilter', GrailsAnonymousAuthenticationFilter))
                .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                .property('key', conf.anon.key)

        beans.bean('throwableAnalyzer', classFor('throwableAnalyzer', DefaultThrowableAnalyzer))

        /** exceptionTranslationFilter */
        beans.bean('exceptionTranslationFilter', classFor('exceptionTranslationFilter', UpdateRequestContextHolderExceptionTranslationFilter))
                .constructorArg(ref('authenticationEntryPoint'))
                .constructorArg(ref('requestCache'))
                .property('accessDeniedHandler', ref('accessDeniedHandler'))
                .property('authenticationTrustResolver', ref('authenticationTrustResolver'))
                .property('throwableAnalyzer', ref('throwableAnalyzer'))
        beans.bean('accessDeniedHandler', classFor('accessDeniedHandler', AjaxAwareAccessDeniedHandler))
                .property('errorPage', conf.adh.errorPage == 'null' ? null : conf.adh.errorPage) // '/login/denied' or 403
                .property('ajaxErrorPage', conf.adh.ajaxErrorPage)
                .property('useForward', conf.adh.useForward)
                .property('portResolver', ref('portResolver'))
                .property('authenticationTrustResolver', ref('authenticationTrustResolver'))
                .property('requestCache', ref('requestCache'))

        /** authenticationTrustResolver */
        beans.bean('authenticationTrustResolver', classFor('authenticationTrustResolver', AuthenticationTrustResolverImpl))
                .property('anonymousClass', conf.atr.anonymousClass)
                .property('rememberMeClass', conf.atr.rememberMeClass)

        // 'authenticationEntryPoint', the login form unless X.509 decides it
        boolean x509ContinuesFilterChain = conf.useX509 ? x509ContinuesFilterChain(conf) : true
        if (conf.useX509) {
            configureX509EntryPoint beans, x509ContinuesFilterChain
        }
        else {
            configureLoginFormEntryPoint beans, 'authenticationEntryPoint', conf
        }

        /** filterInvocationInterceptor */

        // TODO doc new
        if (conf.afterInvocationManagerProviderNames) {
            log.trace 'Configuring AfterInvocationProviderManager'
            beans.bean('nullAfterInvocationProvider', NullAfterInvocationProvider)
            beans.bean('afterInvocationManager', classFor('afterInvocationManager', AfterInvocationProviderManager))
                    .property('providers', [ref('nullAfterInvocationProvider')]) // will be replaced in doWithApplicationContext
        }
        else {
            // register a lightweight impl so there's a bean in either case
            beans.bean('afterInvocationManager', classFor('afterInvocationManager', NullAfterInvocationManager))
        }

        beans.bean('filterInvocationInterceptor', classFor('filterInvocationInterceptor', FilterSecurityInterceptor))
                .property('authenticationManager', ref('authenticationManager'))
                .property('accessDecisionManager', ref('accessDecisionManager'))
                .property('securityMetadataSource', ref('objectDefinitionSource'))
                .property('runAsManager', ref('runAsManager'))
                .property('afterInvocationManager', ref('afterInvocationManager'))
                .property('alwaysReauthenticate', conf.fii.alwaysReauthenticate) // false
                .property('rejectPublicInvocations', conf.fii.rejectPublicInvocations) // true
                .property('validateConfigAttributes', conf.fii.validateConfigAttributes) // true
                .property('publishAuthorizationSuccess', conf.fii.publishAuthorizationSuccess) // false
                .property('observeOncePerRequest', conf.fii.observeOncePerRequest) // true

        String securityConfigType = SpringSecurityUtils.securityConfigType
        log.trace "Using security config type '{}'", securityConfigType
        if (securityConfigType != 'Annotation' &&
                securityConfigType != 'Requestmap' &&
                securityConfigType != 'InterceptUrlMap') {

            String message = """
    ERROR: the 'securityConfigType' property must be one of
    'Annotation', 'Requestmap', or 'InterceptUrlMap' or left unspecified
    to default to 'Annotation'; setting value to 'Annotation'
    """
            println message
            log.warn message

            securityConfigType = 'Annotation'
        }

        beans.bean('httpServletResponseExtension', classFor('httpServletResponseExtension', HttpServletResponseExtension)) // used to be responseMimeTypesApi

        if (securityConfigType == 'Annotation') {
            def objectDefinitionSource = beans.bean('objectDefinitionSource', classFor('objectDefinitionSource', AnnotationFilterInvocationDefinition))
                    .property('application', ref('grailsApplication'))
                    .property('grailsUrlConverter', ref('grailsUrlConverter'))
                    .property('httpServletResponseExtension', ref('httpServletResponseExtension'))
            if (conf.rejectIfNoRule instanceof Boolean) {
                objectDefinitionSource.property('rejectIfNoRule', conf.rejectIfNoRule)
            }
        }
        else if (securityConfigType == 'Requestmap') {
            def objectDefinitionSource = beans.bean('objectDefinitionSource', classFor('objectDefinitionSource', RequestmapFilterInvocationDefinition))
            if (conf.rejectIfNoRule instanceof Boolean) {
                objectDefinitionSource.property('rejectIfNoRule', conf.rejectIfNoRule)
            }
        }
        else if (securityConfigType == 'InterceptUrlMap') {
            def objectDefinitionSource = beans.bean('objectDefinitionSource', classFor('objectDefinitionSource', InterceptUrlMapFilterInvocationDefinition))
            if (conf.rejectIfNoRule instanceof Boolean) {
                objectDefinitionSource.property('rejectIfNoRule', conf.rejectIfNoRule)
            }
        }

        beans.bean('webInvocationPrivilegeEvaluator', classFor('webInvocationPrivilegeEvaluator', GrailsWebInvocationPrivilegeEvaluator))
                .constructorArg(ref('filterInvocationInterceptor'))

        // voters
        configureVoters beans, conf

        /** anonymousAuthenticationProvider */
        beans.bean('anonymousAuthenticationProvider', classFor('anonymousAuthenticationProvider', GrailsAnonymousAuthenticationProvider))

        /** rememberMeAuthenticationProvider */
        beans.bean('rememberMeAuthenticationProvider', classFor('rememberMeAuthenticationProvider', RememberMeAuthenticationProvider))
                .constructorArg(conf.rememberMe.key)

        // authenticationManager
        configureAuthenticationManager beans, conf

        /** daoAuthenticationProvider */
        beans.bean('preAuthenticationChecks', classFor('preAuthenticationChecks', DefaultPreAuthenticationChecks))
        beans.bean('postAuthenticationChecks', classFor('postAuthenticationChecks', DefaultPostAuthenticationChecks))

        if (conf.useDigestAuth && !conf.digest.useCleartextPasswords) {
            // what is stored is the hash a browser computes, which no PasswordEncoder can make since it is not given
            // the username, so the application makes it
            conf.digest.passwordAlreadyEncoded = true
        }

        // with Digest authentication what is stored is what the filter needs, which passwordEncoder cannot compare
        // with a password, so the provider compares it itself and passwordEncoder stays as configured
        Class daoAuthenticationProviderClass = classFor('daoAuthenticationProvider',
                conf.useDigestAuth ? DigestDaoAuthenticationProvider : DaoAuthenticationProvider)
        boolean digestProvider = DigestDaoAuthenticationProvider.isAssignableFrom(daoAuthenticationProviderClass)
        def daoAuthenticationProvider = beans.bean('daoAuthenticationProvider', daoAuthenticationProviderClass)
                .constructorArg(ref('userDetailsService'))
        if (digestProvider) {
            daoAuthenticationProvider
                    .property('realmName', conf.digest.realmName) // 'Grails Realm'
                    .property('passwordAlreadyEncoded', conf.digest.passwordAlreadyEncoded)
        }
        else {
            daoAuthenticationProvider.property('passwordEncoder', ref('passwordEncoder'))
        }
        daoAuthenticationProvider
                .property('userCache', ref('userCache'))
                .property('preAuthenticationChecks', ref('preAuthenticationChecks'))
                .property('postAuthenticationChecks', ref('postAuthenticationChecks'))
                .property('authoritiesMapper', ref('authoritiesMapper'))
                .property('hideUserNotFoundExceptions', conf.dao.hideUserNotFoundExceptions) // true

        /** passwordEncoder */
        String algorithm = conf.password.algorithm

        log.trace 'Using {} algorithm', algorithm
        beans.bean('passwordEncoders', SpringSecurityCoreGrailsPlugin)
                .constructorArg(conf.password.encodeHashAsBase64)
                .constructorArg(conf.password.hash.iterations)
                .constructorArg(conf.password.bcrypt.logrounds)
                .factoryMethod('passwordEncoders')
        Class passwordEncoderClass = classFor('passwordEncoder', DelegatingPasswordEncoder)
        boolean defaultEncoder = passwordEncoderClass == DelegatingPasswordEncoder
        def passwordEncoder = beans.bean('passwordEncoder', defaultEncoder ? SpringSecurityCoreGrailsPlugin : passwordEncoderClass)
                .constructorArg(algorithm)
                .constructorArg(ref('passwordEncoders'))
        if (defaultEncoder) {
            passwordEncoder.factoryMethod('delegatingPasswordEncoder')
        }

        /** userDetailsService */
        beans.bean('userDetailsService', classFor('userDetailsService', GormUserDetailsService))
                .property('grailsApplication', ref('grailsApplication'))

        /** authenticationUserDetailsService */
        beans.bean('authenticationUserDetailsService', classFor('authenticationUserDetailsService', UserDetailsByNameServiceWrapper))
                .constructorArg(ref('userDetailsService'))

        // port mappings for channel security, etc.
        beans.bean('portMapper', classFor('portMapper', PortMapperImpl))
                .property('portMappings', [(conf.portMapper.httpPort.toString()): conf.portMapper.httpsPort.toString()]) // 8080, 8443
        beans.bean('portResolver', classFor('portResolver', PortResolverImpl))
                .property('portMapper', ref('portMapper'))

        // SecurityEventListener
        if (conf.useSecurityEventListener) {
            log.trace 'Configuring SecurityEventListener'
            beans.bean('securityEventListener', classFor('authenticationEventPublisher', SecurityEventListener))

            beans.bean('authenticationEventPublisher', classFor('authenticationEventPublisher', DefaultAuthenticationEventPublisher))
                    .property('additionalExceptionMappings',
                            ([(NoStackUsernameNotFoundException.name): AuthenticationFailureBadCredentialsEvent.name] as Properties))
        }
        else {
            beans.bean('authenticationEventPublisher', classFor('authenticationEventPublisher', NullAuthenticationEventPublisher))
        }

        // Basic Auth
        if (conf.useBasicAuth) {
            log.trace 'Configuring Basic auth'
            configureBasicAuth beans, conf
        }

        // Digest Auth
        if (conf.useDigestAuth) {
            log.trace 'Configuring Digest auth'
            configureDigestAuth beans, conf
        }

        // Switch User
        if (conf.useSwitchUserFilter) {

            log.trace 'Configuring SwitchUserFilter'

            // TODO doc new
            beans.bean('switchUserAuthorityChanger', classFor('switchUserAuthorityChanger', NullSwitchUserAuthorityChanger))

            def switchUserProcessingFilter = beans.bean('switchUserProcessingFilter', classFor('switchUserProcessingFilter', SwitchUserFilter))
                    .property('userDetailsService', ref('userDetailsService'))
                    .property('userDetailsChecker', ref('userDetailsChecker'))
                    .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                    .property('switchUserAuthorityChanger', ref('switchUserAuthorityChanger'))
                    .property('switchUserUrl', conf.switchUser.switchUserUrl) // '/login/impersonate'
                    .property('exitUserUrl', conf.switchUser.exitUserUrl) // '/logout/impersonate'
                    .property('usernameParameter', conf.switchUser.usernameParameter) // 'username'
            if (conf.switchUser.targetUrl) {
                switchUserProcessingFilter.property('targetUrl', conf.switchUser.targetUrl)
            }
            else {
                switchUserProcessingFilter.property('successHandler', ref('authenticationSuccessHandler'))
            }
            if (conf.switchUser.switchFailureUrl) {
                switchUserProcessingFilter.property('switchFailureUrl', conf.switchUser.switchFailureUrl)
            }
            else {
                switchUserProcessingFilter.property('failureHandler', ref('authenticationFailureHandler'))
            }
            if (conf.switchUser.switchUserMatcher) {
                switchUserProcessingFilter.property('switchUserMatcher', conf.switchUser.switchUserMatcher)
            }
            if (conf.switchUser.exitUserMatcher) {
                switchUserProcessingFilter.property('exitUserMatcher', conf.switchUser.exitUserMatcher)
            }
        }

        // per-method run-as, defined here so it can be overridden
        beans.bean('runAsManager', classFor('runAsManager', NullRunAsManager))

        // X.509
        if (conf.useX509) {
            log.trace 'Configuring X.509'
            configureX509 beans, conf, x509ContinuesFilterChain
        }

        // channel (http/https) security
        if (conf.secureChannel.definition) {
            log.trace 'Configuring channel security'
            configureChannelProcessingFilter beans, conf
        }

        // IP filter
        if (conf.ipRestrictions) {
            log.trace 'Configuring IP restrictions'
            configureIpFilter beans, conf
        }

        // user details cache
        if (conf.cacheUsers) {
            log.trace 'Configuring user cache'
            beans.bean('userCache', classFor('userCache', SpringUserCacheFactoryBean))
                    .property('cacheManager', ref('cacheManager'))
                    .property('cacheName', 'userCache')
            beans.bean('cacheManager', classFor('cacheManager', JCacheCacheManager))
        }
        else {
            beans.bean('userCache', classFor('userCache', NullUserCache))
        }

        /** loggerListener */
        if (conf.registerLoggerListener) {
            log.trace 'Register LoggerListener'
            beans.bean('loggerListener', classFor('loggerListener', LoggerListener))
        }

        if (conf.debug.useFilter) {
            log.trace 'Register DebugFilter'
            beans.bean('securityDebugFilter', classFor('securityDebugFilter', DebugFilter))
                    .constructorArg(ref('springSecurityFilterChain'))
        }

        beans.bean('permissionEvaluator', classFor('permissionEvaluator', DenyAllPermissionEvaluator))

        if (printStatusMessages) {
            String message = '... finished configuring Spring Security Core\n'
            log.info message
            println message
        }

        beans
    }

    void doWithApplicationContext() {
        ReflectionUtils.application = grailsApplication

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return
        }

        log.trace 'doWithApplicationContext'

        if (SpringSecurityUtils.securityConfigType == 'Annotation') {
            initializeFromAnnotations conf
        }

        /**
         * Specify the field of the role hierarchy bean
         * if the role hierarchy is backed by a domain object use this instead of roleHierarchy config param
         * @author fpape
         */
        String roleHierarchy
        if (conf.roleHierarchyEntryClassName) {
            log.trace 'Loading persistent role hierarchy'
            Class roleHierarchyEntryClass = Class.forName(conf.roleHierarchyEntryClassName)
            roleHierarchyEntryClass.withTransaction {
                roleHierarchy = roleHierarchyEntryClass.list()*.entry.join('\n')
            }
        }
        else {
            roleHierarchy = conf.roleHierarchy
        }

        applicationContext.roleHierarchy.hierarchy = RoleHierarchyNormalizer.normalize(roleHierarchy)

        // build filters here to give dependent plugins a chance to register some
        SortedMap<Integer, String> filterNames = ReflectionUtils.findFilterChainNames(conf)
        def securityFilterChains = applicationContext.securityFilterChains

        // if sitemesh 3 is installed, the filter should be applied a second time
        // as part of the security filter chain so that pages are decorated using the security context
        if (applicationContext.containsBean('sitemesh')) {
            filterNames[SecurityFilterPosition.EXCEPTION_TRANSLATION_FILTER.order - 4] = 'sitemesh'
        }

        SpringSecurityUtils.buildFilterChains filterNames, conf.filterChain.chainMap ?: [], securityFilterChains, applicationContext
        log.trace 'Filter chain: {}', securityFilterChains

        // build voters list here to give dependent plugins a chance to register some
        def voterNames = conf.voterNames ?: SpringSecurityUtils.voterNames
        def decisionVoters = applicationContext.accessDecisionManager.decisionVoters
        decisionVoters.clear()
        decisionVoters.addAll createBeanList(voterNames)
        log.trace 'AccessDecisionVoters: {}', decisionVoters

        // build providers list here to give dependent plugins a chance to register some
        def providerNames = []
        if (conf.providerNames) {
            providerNames.addAll conf.providerNames
        }
        else {
            providerNames.addAll SpringSecurityUtils.providerNames
            if (conf.useX509) {
                providerNames << 'x509AuthenticationProvider'
            }
        }
        applicationContext.authenticationManager.providers = createBeanList(providerNames)
        log.trace 'AuthenticationProviders: {}', applicationContext.authenticationManager.providers

        applyComponentBasedConfigBlending conf, applicationContext, securityFilterChains

        // build handlers list here to give dependent plugins a chance to register some
        def logoutHandlerNames = (conf.logout.handlerNames ?: SpringSecurityUtils.logoutHandlerNames) +
                (conf.logout.additionalHandlerNames ?: [])
        applicationContext.logoutHandlers.clear()
        applicationContext.logoutHandlers.addAll createBeanList(logoutHandlerNames)
        log.trace 'LogoutHandlers: {}', applicationContext.logoutHandlers

        // build after-invocation provider names here to give dependent plugins a chance to register some
        def afterInvocationManagerProviderNames = conf.afterInvocationManagerProviderNames ?: SpringSecurityUtils.afterInvocationManagerProviderNames
        if (afterInvocationManagerProviderNames) {
            applicationContext.afterInvocationManager.providers = createBeanList(afterInvocationManagerProviderNames)
            log.trace 'AfterInvocationProviders: {}', applicationContext.afterInvocationManager.providers
        }

        if (conf.debug.useFilter) {
            applicationContext.removeAlias 'springSecurityFilterChain'
            applicationContext.registerAlias 'securityDebugFilter', 'springSecurityFilterChain'
        }

        if (conf.rejectRequestsDuringStartup) {
            // the filter chains are built, so the startup gate can open once the application has started
            applicationContext.springSecurityStartupGateFilter.markInitialized()
        }
    }

    void onChange(Map<String, Object> event) {
        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return
        }

        if (event.source && grailsApplication.isControllerClass(event.source)) {

            log.trace 'onChange for controller {}', event.source.name

            if (SpringSecurityUtils.securityConfigType == 'Annotation') {
                initializeFromAnnotations conf
            }
        }
    }

    void onConfigChange(Map<String, Object> event) {
        SpringSecurityUtils.resetSecurityConfig()

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return
        }

        log.trace 'onConfigChange'

        if (SpringSecurityUtils.securityConfigType == 'Annotation') {
            // might have changed controllerAnnotations.staticRules
            initializeFromAnnotations conf
        }
        else if (SpringSecurityUtils.securityConfigType == 'InterceptUrlMap') {
            event.ctx.objectDefinitionSource.reset()
        }
    }

    private void initializeFromAnnotations(conf) {
        AnnotationFilterInvocationDefinition afid = applicationContext.objectDefinitionSource
        afid.initialize conf.controllerAnnotations.staticRules,
                applicationContext.grailsUrlMappingsHolder, grailsApplication.controllerClasses,
                grailsApplication.domainClasses
    }

    private static List createRefList(names) { names.collect { name -> ref(name) } }

    private createBeanList(names) { names.collect { name -> applicationContext.getBean(name) } }

    private void applyComponentBasedConfigBlending(conf, applicationContext, securityFilterChains) {
        def cb = conf.componentBased
        boolean mergeFilterChains = cb?.containsKey('autoMergeSecurityFilterChain') ? cb.autoMergeSecurityFilterChain : true
        boolean mergeProviders = cb?.containsKey('autoMergeAuthenticationProviders') ? cb.autoMergeAuthenticationProviders : true
        boolean chainUds = cb?.containsKey('autoChainUserDetailsServices') ? cb.autoChainUserDetailsServices : true
        boolean bridgeUserProps = cb?.containsKey('bridgeSpringSecurityUserProperties') ? cb.bridgeSpringSecurityUserProperties : true

        if (mergeFilterChains) {
            ComponentBasedConfigBlender.mergeUserSecurityFilterChains applicationContext, securityFilterChains
        }

        if (mergeProviders) {
            ComponentBasedConfigBlender.mergeUserAuthenticationProviders applicationContext, applicationContext.authenticationManager
        }

        if (chainUds || bridgeUserProps) {
            def primary = applicationContext.userDetailsService
            List<UserDetailsService> additional = []

            if (bridgeUserProps) {
                def env = applicationContext.environment
                String userName = env.getProperty('spring.security.user.name', String)
                String userPassword = env.getProperty('spring.security.user.password', String)
                List<String> userRoles = Binder.get(env).bind('spring.security.user.roles', Bindable.listOf(String)).orElse(null)
                def bridged = ComponentBasedConfigBlender.bridgeSpringSecurityUserProperties(userName, userPassword, userRoles)
                if (bridged != null) {
                    additional << (UserDetailsService) bridged
                }
            }

            if (chainUds) {
                def others = applicationContext.getBeansOfType(UserDetailsService).values().findAll { it !== primary }
                additional.addAll(others)
            }

            if (additional) {
                def passwordEncoder = applicationContext.containsBean('passwordEncoder') ? applicationContext.passwordEncoder : null
                List<DaoAuthenticationProvider> additionalProviders = additional.collect { UserDetailsService uds ->
                    def provider = new DaoAuthenticationProvider(uds)
                    if (passwordEncoder != null) {
                        provider.passwordEncoder = passwordEncoder
                    }
                    provider
                }
                applicationContext.authenticationManager.providers.addAll additionalProviders
                log.info 'Added {} DaoAuthenticationProvider(s) for additional UserDetailsService sources to authenticationManager (the plugin GORM-backed provider remains primary)',
                        additionalProviders.size()
            }
        }
    }

    private void configureRememberMeServices(SpringSecurityBeanDefinitionsPostProcessor.Bean rememberMeServices, conf) {
        rememberMeServices.property('cookieName', conf.rememberMe.cookieName)
        if (conf.rememberMe.cookieDomain) {
            rememberMeServices.property('cookieDomain', conf.rememberMe.cookieDomain)
        }
        rememberMeServices
                .property('alwaysRemember', conf.rememberMe.alwaysRemember)
                .property('tokenValiditySeconds', conf.rememberMe.tokenValiditySeconds)
                .property('parameter', conf.rememberMe.parameter)
        if (conf.rememberMe.useSecureCookie instanceof Boolean) {
            rememberMeServices.property('useSecureCookie', conf.rememberMe.useSecureCookie) // null
        }
        rememberMeServices
                .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                .property('userDetailsChecker', ref('userDetailsChecker'))
                .property('authoritiesMapper', ref('authoritiesMapper'))
    }

    private void configureLogout(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        beans.bean('securityContextLogoutHandler', classFor('securityContextLogoutHandler', SecurityContextLogoutHandler))
                .property('clearAuthentication', conf.logout.clearAuthentication) // true
                .property('invalidateHttpSession', conf.logout.invalidateHttpSession) // true

        // create an initially empty list here, will be populated in doWithApplicationContext
        beans.bean('logoutHandlers', classFor('logoutHandlers', ArrayList))

        beans.bean('logoutSuccessHandler', classFor('logoutSuccessHandler', SimpleUrlLogoutSuccessHandler))
                .property('redirectStrategy', ref('redirectStrategy'))
                .property('defaultTargetUrl', conf.logout.afterLogoutUrl) // '/'
                .property('alwaysUseDefaultTargetUrl', conf.logout.alwaysUseDefaultTargetUrl) // false
                .property('targetUrlParameter', conf.logout.targetUrlParameter) // null
                .property('useReferer', conf.logout.redirectToReferer) // false

        /** logoutFilter */
        beans.bean('logoutFilter', classFor('logoutFilter', MutableLogoutFilter))
                .constructorArg(ref('logoutSuccessHandler'))
                .property('filterProcessesUrl', conf.logout.filterProcessesUrl) // '/logoff'
                .property('handlers', ref('logoutHandlers'))
    }

    private void configureBasicAuth(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        beans.bean('basicAuthenticationEntryPoint', classFor('basicAuthenticationEntryPoint', BasicAuthenticationEntryPoint))
                .property('realmName', conf.basic.realmName) // 'Grails Realm'

        beans.bean('basicAuthenticationFilter', classFor('basicAuthenticationFilter', BasicAuthenticationFilter))
                .constructorArg(ref('authenticationManager'))
                .constructorArg(ref('basicAuthenticationEntryPoint'))
                .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                .property('rememberMeServices', ref('rememberMeServices'))
                .property('credentialsCharset', conf.basic.credentialsCharset) // 'UTF-8'

        beans.bean('basicAccessDeniedHandler', classFor('basicAccessDeniedHandler', AccessDeniedHandlerImpl))

        beans.bean('basicRequestCache', classFor('basicRequestCache', NullRequestCache))

        beans.bean('basicExceptionTranslationFilter', classFor('basicExceptionTranslationFilter', UpdateRequestContextHolderExceptionTranslationFilter))
                .constructorArg(ref('basicAuthenticationEntryPoint'))
                .constructorArg(ref('basicRequestCache'))
                .property('accessDeniedHandler', ref('basicAccessDeniedHandler'))
                .property('authenticationTrustResolver', ref('authenticationTrustResolver'))
                .property('throwableAnalyzer', ref('throwableAnalyzer'))
    }

    private void configureDigestAuth(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        beans.bean('digestAuthenticationEntryPoint', classFor('digestAuthenticationEntryPoint', DigestAuthenticationEntryPoint))
                .property('realmName', conf.digest.realmName) // 'Grails Realm'
                .property('key', conf.digest.key) // 'changeme'
                .property('nonceValiditySeconds', conf.digest.nonceValiditySeconds) // 300

        beans.bean('digestAuthenticationFilter', classFor('digestAuthenticationFilter', DigestAuthenticationFilter))
                .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                .property('authenticationEntryPoint', ref('digestAuthenticationEntryPoint'))
                .property('userCache', ref('userCache'))
                .property('userDetailsService', ref('userDetailsService'))
                .property('passwordAlreadyEncoded', conf.digest.passwordAlreadyEncoded) // false
                .property('createAuthenticatedToken', conf.digest.createAuthenticatedToken) // false

        beans.bean('digestAccessDeniedHandler', classFor('digestAccessDeniedHandler', AccessDeniedHandlerImpl))

        beans.bean('digestExceptionTranslationFilter', classFor('digestExceptionTranslationFilter', UpdateRequestContextHolderExceptionTranslationFilter))
                .constructorArg(ref('digestAuthenticationEntryPoint'))
                .constructorArg(ref('requestCache'))
                .property('accessDeniedHandler', ref('digestAccessDeniedHandler'))
                .property('authenticationTrustResolver', ref('authenticationTrustResolver'))
                .property('throwableAnalyzer', ref('throwableAnalyzer'))
    }

    private void configureVoters(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        // the hierarchy string is set in doWithApplicationContext to support building
        // from the database using GORM if roleHierarchyEntryClassName is set
        beans.bean('roleHierarchy', classFor('roleHierarchy', MutableRoleHierarchy))

        beans.bean('roleVoter', classFor('roleVoter', RoleHierarchyVoter))
                .constructorArg(ref('roleHierarchy'))

        beans.bean('authenticatedVoter', classFor('authenticatedVoter', AuthenticatedVoter))
                .property('authenticationTrustResolver', ref('authenticationTrustResolver'))

        beans.bean('voterExpressionParser', classFor('voterExpressionParser', SpelExpressionParser))

        beans.bean('webExpressionHandler', classFor('webExpressionHandler', DefaultWebSecurityExpressionHandler))
                .property('expressionParser', ref('voterExpressionParser'))
                .property('permissionEvaluator', ref('permissionEvaluator'))
                .property('roleHierarchy', ref('roleHierarchy'))
                .property('trustResolver', ref('authenticationTrustResolver'))

        beans.bean('webExpressionVoter', classFor('webExpressionVoter', WebExpressionVoter))
                .property('expressionHandler', ref('webExpressionHandler'))

        beans.bean('closureVoter', classFor('closureVoter', ClosureVoter))

        // create the default list here, will be replaced in doWithApplicationContext
        def voters = createRefList(SpringSecurityUtils.voterNames)

        /** accessDecisionManager */
        beans.bean('accessDecisionManager', classFor('accessDecisionManager', AuthenticatedVetoableDecisionManager))
                .constructorArg(voters)
                .property('allowIfAllAbstainDecisions', false)
    }

    private void configureAuthenticationManager(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        // create the default list here, will be replaced in doWithApplicationContext
        def providerRefs = createRefList(SpringSecurityUtils.providerNames)

        /** authenticationManager */
        Class authenticationManagerClass = classFor('authenticationManager', ProviderManager)
        boolean defaultManager = authenticationManagerClass == ProviderManager
        def authenticationManager = beans.bean('authenticationManager', defaultManager ? SpringSecurityCoreGrailsPlugin : authenticationManagerClass)
                .constructorArg(providerRefs)
        if (defaultManager) {
            authenticationManager.factoryMethod('providerManager')
        }
        authenticationManager
                .property('authenticationEventPublisher', ref('authenticationEventPublisher'))
                .property('eraseCredentialsAfterAuthentication', conf.providerManager.eraseCredentialsAfterAuthentication) // true
    }

    private void configureFilterChain(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        beans.bean('filterChainValidator', classFor('filterChainValidator', NullFilterChainValidator))

        beans.bean('httpFirewall', classFor('httpFirewall', DefaultHttpFirewall))

        beans.bean('securityFilterChains', classFor('securityFilterChains', ArrayList))

        Class filterChainProxyClass = classFor('springSecurityFilterChainProxy', FilterChainProxy)
        boolean defaultProxy = filterChainProxyClass == FilterChainProxy
        def springSecurityFilterChainProxy = beans.bean('springSecurityFilterChainProxy', defaultProxy ? SpringSecurityCoreGrailsPlugin : filterChainProxyClass)
                .constructorArg(ref('securityFilterChains'))
        if (defaultProxy) {
            springSecurityFilterChainProxy.factoryMethod('filterChainProxy')
        }
        springSecurityFilterChainProxy
                .property('filterChainValidator', ref('filterChainValidator'))
                .property('firewall', ref('httpFirewall'))

        beans.alias 'springSecurityFilterChain', 'springSecurityFilterChainProxy'
    }

    private void configureChannelProcessingFilter(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        beans.bean('retryWithHttpEntryPoint', classFor('retryWithHttpEntryPoint', RetryWithHttpEntryPoint))
                .property('portMapper', ref('portMapper'))
                .property('portResolver', ref('portResolver'))
                .property('redirectStrategy', ref('redirectStrategy'))

        beans.bean('retryWithHttpsEntryPoint', classFor('retryWithHttpsEntryPoint', RetryWithHttpsEntryPoint))
                .property('portMapper', ref('portMapper'))
                .property('portResolver', ref('portResolver'))
                .property('redirectStrategy', ref('redirectStrategy'))

        beans.bean('secureChannelProcessor', classFor('secureChannelProcessor', SecureChannelProcessor))
                .property('entryPoint', ref('retryWithHttpsEntryPoint'))
                .property('secureKeyword', conf.secureChannel.secureConfigAttributeKeyword) // 'REQUIRES_SECURE_CHANNEL'

        beans.bean('insecureChannelProcessor', classFor('insecureChannelProcessor', InsecureChannelProcessor))
                .property('entryPoint', ref('retryWithHttpEntryPoint'))
                .property('insecureKeyword', conf.secureChannel.insecureConfigAttributeKeyword) // 'REQUIRES_INSECURE_CHANNEL'

        beans.bean('channelDecisionManager', classFor('channelDecisionManager', ChannelDecisionManagerImpl))
                .property('channelProcessors', [ref('insecureChannelProcessor'), ref('secureChannelProcessor')])

        if (conf.secureChannel.definition instanceof Map) {
            throw new IllegalArgumentException('secureChannel.definition defined as a Map is not supported; must be specified as a ' +
                    "List of Maps as described in section 'Channel Security' of the reference documentation")
        }
        beans.bean('channelFilterInvocationSecurityMetadataSource', classFor('channelFilterInvocationSecurityMetadataSource', ChannelFilterInvocationSecurityMetadataSourceFactoryBean))
                .property('definition', conf.secureChannel.definition)
        beans.bean('channelProcessingFilter', classFor('channelProcessingFilter', ChannelProcessingFilter))
                .property('channelDecisionManager', ref('channelDecisionManager'))
                .property('securityMetadataSource', ref('channelFilterInvocationSecurityMetadataSource'))
    }

    private void configureIpFilter(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        if (conf.ipRestrictions instanceof Map) {
            throw new IllegalArgumentException('ipRestrictions defined as a Map is not supported; must be specified as a ' +
                    "List of Maps as described in section 'IP Address Restrictions' of the reference documentation")
        }

        if (!(conf.ipRestrictions instanceof List)) {
            return
        }

        beans.bean('ipAddressFilter', classFor('ipAddressFilter', IpAddressFilter))
                .property('ipRestrictions', conf.ipRestrictions)
    }

    private void configureAuthenticationProcessingFilter(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        // TODO create plugin version that overrides extractAttributes
        if (conf.useSessionFixationPrevention) {
            log.trace 'Configuring session fixation prevention'
            beans.bean('sessionAuthenticationStrategy', classFor('sessionAuthenticationStrategy', SessionFixationProtectionStrategy))
                    .property('migrateSessionAttributes', conf.sessionFixationPrevention.migrate) // true
                    .property('alwaysCreateSession', conf.sessionFixationPrevention.alwaysCreateSession) // false
        }
        else {
            beans.bean('sessionAuthenticationStrategy', classFor('sessionAuthenticationStrategy', NullAuthenticatedSessionStrategy))
        }

        if (conf.failureHandler.exceptionMappings instanceof Map) {
            throw new IllegalArgumentException('failureHandler.exceptionMappings defined as a Map is not supported; ' +
                    '''must be specified as a List of Maps, e.g.
[
   [exception: 'org.springframework.security.authentication.LockedException',             url: '/user/accountLocked'],
   [exception: 'org.springframework.security.authentication.DisabledException',           url: '/user/accountDisabled'],
   [exception: 'org.springframework.security.authentication.AccountExpiredException',     url: '/user/accountExpired'],
   [exception: 'org.springframework.security.authentication.CredentialsExpiredException', url: '/user/passwordExpired']
]
''')
        }
        beans.bean('authenticationFailureHandler', classFor('authenticationFailureHandler', AjaxAwareAuthenticationFailureHandler))
                .property('redirectStrategy', ref('redirectStrategy'))
                .property('defaultFailureUrl', conf.failureHandler.defaultFailureUrl) //'/login/authfail?login_error=1'
                .property('useForward', conf.failureHandler.useForward) // false
                .property('ajaxAuthenticationFailureUrl', conf.failureHandler.ajaxAuthFailUrl) // '/login/authfail?ajax=true'
                .property('exceptionMappingsList', conf.failureHandler.exceptionMappings) // []
                .property('allowSessionCreation', conf.failureHandler.allowSessionCreation) // true

        beans.bean('filterProcessUrlRequestMatcher', classFor('filterProcessUrlRequestMatcher', FilterProcessUrlRequestMatcher))
                .constructorArg(conf.apf.filterProcessesUrl) // '/login/authenticate'

        beans.bean('authenticationProcessingFilter', classFor('authenticationProcessingFilter', GrailsUsernamePasswordAuthenticationFilter))
                .property('authenticationManager', ref('authenticationManager'))
                .property('sessionAuthenticationStrategy', ref('sessionAuthenticationStrategy'))
                .property('authenticationSuccessHandler', ref('authenticationSuccessHandler'))
                .property('authenticationFailureHandler', ref('authenticationFailureHandler'))
                .property('rememberMeServices', ref('rememberMeServices'))
                .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                .property('requiresAuthenticationRequestMatcher', ref('filterProcessUrlRequestMatcher'))
                .property('usernameParameter', conf.apf.usernameParameter) // username
                .property('passwordParameter', conf.apf.passwordParameter) // password
                .property('continueChainBeforeSuccessfulAuthentication', conf.apf.continueChainBeforeSuccessfulAuthentication) // false
                .property('allowSessionCreation', conf.apf.allowSessionCreation) // true
                .property('postOnly', conf.apf.postOnly) // true
                .property('storeLastUsername', conf.apf.storeLastUsername) // false

        beans.bean('authenticationDetailsSource', classFor('authenticationDetailsSource', WebAuthenticationDetailsSource))

        Class requestMatcherClass = classFor('requestMatcher', SavedRequestMatcher)
        def requestMatcher = beans.bean('requestMatcher', requestMatcherClass)
        // a class the application configures in its place need not have this property
        if (SavedRequestMatcher.isAssignableFrom(requestMatcherClass)) {
            requestMatcher.property('ignoredPatterns', conf.requestCache.ignoredPatterns ?: [])
        }

        beans.bean('requestCache', classFor('requestCache', HttpSessionRequestCache))
                .property('createSessionAllowed', conf.requestCache.createSession) // true
                .property('requestMatcher', ref('requestMatcher'))

        beans.bean('authenticationSuccessHandler', classFor('authenticationSuccessHandler', AjaxAwareAuthenticationSuccessHandler))
                .property('requestCache', ref('requestCache'))
                .property('defaultTargetUrl', conf.successHandler.defaultTargetUrl) // '/'
                .property('alwaysUseDefaultTargetUrl', conf.successHandler.alwaysUseDefault) // false
                .property('targetUrlParameter', conf.successHandler.targetUrlParameter) // 'spring-security-redirect'
                .property('ajaxSuccessUrl', conf.successHandler.ajaxSuccessUrl) // '/login/ajaxSuccess'
                .property('useReferer', conf.successHandler.useReferer) // false
                .property('redirectStrategy', ref('redirectStrategy'))

        beans.bean('redirectStrategy', classFor('redirectStrategy', GrailsRedirectStrategy))
                .property('useHeaderCheckChannelSecurity', conf.secureChannel.useHeaderCheckChannelSecurity) // false
                .property('portResolver', ref('portResolver'))
    }

    /**
     * A value from application.properties or the command line is a string, and the filter has always been given it for
     * Spring to convert to its primitive boolean property (true, on, yes and 1, with any letter case and surrounding space,
     * are true; false, off, no and 0 are false, and anything else, a blank value included, is "Invalid boolean value"), so the
     * entry point is decided by the same conversion to the primitive, not by Groovy truth or Boolean.parseBoolean.
     */
    private static boolean x509ContinuesFilterChain(conf) {
        Object configuredContinue = conf.x509.continueFilterChainOnUnsuccessfulAuthentication
        configuredContinue == null ? true : (boolean) new SimpleTypeConverter().convertIfNecessary(configuredContinue, Boolean.TYPE)
    }

    /**
     * The flag only decides which entry point answers an unauthenticated request: with false it is a bare 403, otherwise the
     * default entry point stays, which sends the request to the login form (or the Ajax equivalent). The form login,
     * remember-me and basic filters stay in the chain, and a request without a certificate passes the X.509 filter whatever
     * the flag says, as Spring consults it only when a certificate was presented and rejected.
     */
    private void configureX509EntryPoint(SpringSecurityBeanDefinitionsPostProcessor beans, boolean continueFilterChain) {
        if (continueFilterChain) {
            // the login form entry point is defined as the default one is, under its own name, and Spring creates it when the entry
            // point is first needed. If it cannot be created (a class of the application that does not take the login URL, a setter
            // or the initialization that throws) the entry point is the class that is configured, or Http403ForbiddenEntryPoint,
            // built without a constructor argument as it always was with X.509, so that an application that started with X.509
            // still starts
            beans.bean('authenticationEntryPoint', LoginFormOrFallbackEntryPointFactoryBean)
                    .property('loginFormBeanName', LOGIN_FORM_ENTRY_POINT_BEAN)
                    .property('fallbackType', classFor('authenticationEntryPoint', Http403ForbiddenEntryPoint))
        }
        else {
            beans.bean('authenticationEntryPoint', classFor('authenticationEntryPoint', Http403ForbiddenEntryPoint))
        }
    }

    private void configureX509(SpringSecurityBeanDefinitionsPostProcessor beans, conf, boolean continueFilterChain) {

        beans.bean('x509AuthenticationFailureHandler', NullAuthenticationFailureHandler)
        beans.bean('x509AuthenticationSuccessHandler', NullAuthenticationSuccessHandler)

        beans.bean('x509ProcessingFilter', classFor('x509ProcessingFilter', X509AuthenticationFilter))
                .property('authenticationDetailsSource', ref('authenticationDetailsSource'))
                .property('authenticationFailureHandler', ref('x509AuthenticationFailureHandler'))
                .property('authenticationManager', ref('authenticationManager'))
                .property('authenticationSuccessHandler', ref('x509AuthenticationSuccessHandler'))
                .property('principalExtractor', ref('x509PrincipalExtractor'))
                .property('checkForPrincipalChanges', conf.x509.checkForPrincipalChanges) // false
                .property('continueFilterChainOnUnsuccessfulAuthentication', continueFilterChain) // true
                .property('invalidateSessionOnPrincipalChange', conf.x509.invalidateSessionOnPrincipalChange) // true

        if (conf.x509.subjectDnClosure) {
            beans.bean('x509PrincipalExtractor', classFor('x509PrincipalExtractor', ClosureX509PrincipalExtractor))
        }
        else {
            beans.bean('x509PrincipalExtractor', classFor('x509PrincipalExtractor', SubjectDnX509PrincipalExtractor))
                    .property('subjectDnRegex', conf.x509.subjectDnRegex) // 'CN=(.*?)(?:,|$)'
        }

        beans.bean('x509AuthenticationProvider', classFor('x509AuthenticationProvider', PreAuthenticatedAuthenticationProvider))
                .property('preAuthenticatedUserDetailsService', ref('authenticationUserDetailsService'))
                .property('userDetailsChecker', ref('userDetailsChecker'))
                .property('throwExceptionWhenTokenRejected', conf.x509.throwExceptionWhenTokenRejected) // false

        if (continueFilterChain) {
            configureLoginFormEntryPoint beans, LOGIN_FORM_ENTRY_POINT_BEAN, conf
        }
    }

    private void configureLoginFormEntryPoint(SpringSecurityBeanDefinitionsPostProcessor beans, String beanName, conf) {
        Class entryPointType = classFor('authenticationEntryPoint', AjaxAwareAuthenticationEntryPoint)
        def entryPoint = beans.bean(beanName, entryPointType)
                .constructorArg(conf.auth.loginFormUrl) // '/login/auth'
                .property('ajaxLoginFormUrl', conf.auth.ajaxLoginFormUrl) // '/login/authAjax'
                .property('forceHttps', conf.auth.forceHttps) // false
                .property('useForward', conf.auth.useForward) // false
                .property('portMapper', ref('portMapper'))
                .property('redirectStrategy', ref('redirectStrategy'))
        if (beanName == LOGIN_FORM_ENTRY_POINT_BEAN) {
            // created when the entry point asks for it, and never chosen by type next to it
            entryPoint.lazy().notAutowireCandidate()
        }
    }

    private Class classFor(String beanName, Class defaultType) {
        beanTypeResolver.resolveType beanName, defaultType
    }

    /**
     * The default {@code passwordEncoder}. Its constructors overlap, so ahead-of-time processing cannot choose one for
     * the reference a bean definition holds, and an application cannot build a native image.
     *
     * @since 9.0
     */
    static DelegatingPasswordEncoder delegatingPasswordEncoder(String algorithm, Map<String, PasswordEncoder> encoders) {
        new DelegatingPasswordEncoder(algorithm, encoders)
    }

    /**
     * The default {@code authenticationManager}. Its constructors overlap, so ahead-of-time processing cannot choose one
     * for the list of references a bean definition holds, and an application cannot build a native image.
     *
     * @since 9.0
     */
    static ProviderManager providerManager(List<AuthenticationProvider> providers) {
        new ProviderManager(providers)
    }

    /**
     * The default {@code springSecurityFilterChainProxy}, whose constructors overlap as {@code ProviderManager}'s do.
     *
     * @since 9.0
     */
    static FilterChainProxy filterChainProxy(List<SecurityFilterChain> filterChains) {
        new FilterChainProxy(filterChains)
    }

    static Map<String, PasswordEncoder> idToPasswordEncoder(ConfigObject conf) {
        passwordEncoders((boolean) conf.password.encodeHashAsBase64, (int) conf.password.hash.iterations,
                (int) conf.password.bcrypt.logrounds)
    }

    /**
     * The encoders {@code passwordEncoder} chooses between by id, as a bean created from plain values. Ahead-of-time
     * processing cannot write out a bean definition that holds the encoders themselves, so an application with them in
     * one cannot build a native image.
     *
     * @since 9.0
     */
    static Map<String, PasswordEncoder> passwordEncoders(boolean encodeHashAsBase64, int iterations, int bcryptLogRounds) {

        MessageDigestPasswordEncoder messageDigestPasswordEncoderMD5 = new MessageDigestPasswordEncoder(ENCODING_ID_MD5)
        messageDigestPasswordEncoderMD5.encodeHashAsBase64 = encodeHashAsBase64
        messageDigestPasswordEncoderMD5.iterations = iterations

        MessageDigestPasswordEncoder messageDigestPasswordEncoderSHA1 = new MessageDigestPasswordEncoder(ENCODING_ID_SHA1)
        messageDigestPasswordEncoderSHA1.encodeHashAsBase64 = encodeHashAsBase64
        messageDigestPasswordEncoderSHA1.iterations = iterations

        MessageDigestPasswordEncoder messageDigestPasswordEncoderSHA256 = new MessageDigestPasswordEncoder(ENCODING_IDSHA256)
        messageDigestPasswordEncoderSHA256.encodeHashAsBase64 = encodeHashAsBase64
        messageDigestPasswordEncoderSHA256.iterations = iterations

        [(ENCODING_ID_BCRYPT): new BCryptPasswordEncoder(bcryptLogRounds),
         (ENCODING_ID_LDAP): new LdapShaPasswordEncoder(),
         (ENCODING_ID_MD4): new Md4PasswordEncoder(),
         (ENCODING_ID_MD5): messageDigestPasswordEncoderMD5,
         (ENCODING_ID_NOOP): NoOpPasswordEncoder.getInstance(),
         (ENCODING_ID_PBKDF2): Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8(),
         (ENCODING_ID_SCRYPT): SCryptPasswordEncoder.defaultsForSpringSecurity_v5_8(),
         (ENCODING_ID_ARGON2): Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8(),
         (ENCODING_ID_SHA1): messageDigestPasswordEncoderSHA1,
         (ENCODING_IDSHA256): messageDigestPasswordEncoderSHA256,
         'sha256': new StandardPasswordEncoder()]
    }
}

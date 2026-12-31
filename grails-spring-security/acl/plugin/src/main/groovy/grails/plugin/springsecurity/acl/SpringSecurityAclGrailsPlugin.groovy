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
package grails.plugin.springsecurity.acl

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.cache.jcache.JCacheCacheManager
import org.springframework.core.env.Environment
import org.springframework.expression.spel.standard.SpelExpressionParser
import org.springframework.security.access.annotation.SecuredAnnotationSecurityMetadataSource as SpringSecuredAnnotationSecurityMetadataSource
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler
import org.springframework.security.access.expression.method.ExpressionBasedAnnotationAttributeFactory
import org.springframework.security.access.expression.method.ExpressionBasedPostInvocationAdvice
import org.springframework.security.access.expression.method.ExpressionBasedPreInvocationAdvice
import org.springframework.security.access.intercept.AfterInvocationProviderManager
import org.springframework.security.access.intercept.RunAsImplAuthenticationProvider
import org.springframework.security.access.intercept.RunAsManagerImpl
import org.springframework.security.access.intercept.aopalliance.MethodSecurityInterceptor
import org.springframework.security.access.prepost.PostInvocationAdviceProvider
import org.springframework.security.access.prepost.PreInvocationAuthorizationAdviceVoter
import org.springframework.security.access.prepost.PrePostAnnotationSecurityMetadataSource
import org.springframework.security.access.vote.AffirmativeBased
import org.springframework.security.acls.AclEntryVoter
import org.springframework.security.acls.AclPermissionCacheOptimizer
import org.springframework.security.acls.AclPermissionEvaluator
import org.springframework.security.acls.afterinvocation.AclEntryAfterInvocationCollectionFilteringProvider
import org.springframework.security.acls.afterinvocation.AclEntryAfterInvocationProvider
import org.springframework.security.acls.domain.AclAuthorizationStrategyImpl
import org.springframework.security.acls.domain.BasePermission
import org.springframework.security.acls.domain.DefaultPermissionFactory
import org.springframework.security.acls.domain.DefaultPermissionGrantingStrategy
import org.springframework.security.acls.domain.SidRetrievalStrategyImpl
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.AuthorityUtils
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

import grails.plugin.springsecurity.BeanTypeResolver
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.acl.access.GroovyAwareAclVoter
import grails.plugin.springsecurity.acl.access.method.ProxyAwareDelegatingMethodSecurityMetadataSource
import grails.plugin.springsecurity.acl.access.method.SecuredAnnotationSecurityMetadataSource as GrailsSecuredAnnotationSecurityMetadataSource
import grails.plugin.springsecurity.acl.access.method.ServiceStaticMethodSecurityMetadataSource
import grails.plugin.springsecurity.acl.annotation.AclVoter
import grails.plugin.springsecurity.acl.annotation.AclVoters
import grails.plugin.springsecurity.acl.cache.SpringAclCacheFactoryBean
import grails.plugin.springsecurity.acl.domain.NullAclAuditLogger
import grails.plugin.springsecurity.acl.jdbc.GormAclLookupStrategy
import grails.plugin.springsecurity.acl.model.GormObjectIdentityRetrievalStrategy
import grails.plugins.Plugin
import grails.util.GrailsClassUtils as GCU

import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.ref

/**
 * @author <a href='mailto:burt@burtbeckwith.com'>Burt Beckwith</a>
 */
class SpringSecurityAclGrailsPlugin extends Plugin {

    public static final String ENCODING_ID_BCRYPT = 'bcrypt'
    public static final String ENCODING_ID_LDAP = 'ldap'
    public static final String ENCODING_ID_MD4 = 'MD4'
    public static final String ENCODING_ID_MD5 = 'MD5'
    public static final String ENCODING_ID_NOOP = 'noop'
    public static final String ENCODING_ID_PBKDF2 = 'pbkdf2'
    public static final String ENCODING_ID_SCRYPT = 'scrypt'
    public static final String ENCODING_ID_SHA1 = 'SHA-1'
    public static final String ENCODING_IDSHA256 = 'SHA-256'

    String grailsVersion = '7.0.0 > *'
    String author = 'Burt Beckwith'
    String authorEmail = ''
    String title = 'Spring Security ACL plugin'
    String description = 'ACL support for the Spring Security plugin'
    String documentation = 'https://grails.apache.org/documentation.html'
    String license = 'APACHE'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org']
    def issueManagement = [url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']
    def loadAfter = ['springSecurityCore']
    def profiles = ['web']

    private static final String PLUGIN_NAME = 'springSecurityAcl'
    private static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'springSecurityAclBeanDefinitionsPostProcessor'

    private beanTypeResolver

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

        SpringSecurityUtils.loadSecondaryConfig 'DefaultAclSecurityConfig'
        // have to get again after overlaying DefaultAclSecurityConfig
        conf = SpringSecurityUtils.securityConfig

        if (!conf.acl.active) {
            return null
        }

        Class beanTypeResolverClass = conf.beanTypeResolverClass ?: BeanTypeResolver
        beanTypeResolver = beanTypeResolverClass.newInstance(conf, grailsApplication)

        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true

        if (printStatusMessages) {
            println '\nConfiguring Spring Security ACL ...'
        }

        if (conf.useRunAs) {
            SpringSecurityUtils.registerProvider 'runAsAuthenticationProvider'
        }

        Map voterConfig = buildVoterConfig(conf)
        debug "voterConfig: $voterConfig"

        def beans = new SpringSecurityBeanDefinitionsPostProcessor(PLUGIN_NAME, SpringSecurityBeanDefinitionsPostProcessor.EXTENSION_ORDER)

        // core beans
        configureCoreBeans beans, conf

        // expression support
        configureExpressionBeans beans, conf

        // secured beans
        configureSecuredBeans beans, conf

        // MetadataSource
        configureSecurityMetadataSource beans, conf, voterConfig

        if (printStatusMessages) {
            println '... finished configuring Spring Security ACL\n'
        }

        beans
    }

    void doWithApplicationContext() {

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active || !conf.acl.active) {
            return
        }

        applicationContext.aclSecurityMetadataSource.methodSecurityMetadataSources = [
                applicationContext.prePostAnnotationSecurityMetadataSource,
                applicationContext.springSecuredAnnotationSecurityMetadataSource,
                applicationContext.grailsSecuredAnnotationSecurityMetadataSource,
                applicationContext.serviceStaticMethodSecurityMetadataSource
        ]
    }

    private void configureCoreBeans(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        beans.bean('sidRetrievalStrategy', SidRetrievalStrategyImpl)
                .constructorArg(ref('roleHierarchy'))

        beans.bean('objectIdentityRetrievalStrategy', GormObjectIdentityRetrievalStrategy)

        // acl cache
        beans.bean('aclCacheManager', JCacheCacheManager)
        beans.bean('aclCache', SpringAclCacheFactoryBean)
                .property('cacheManager', ref('aclCacheManager'))
                .property('cacheName', 'aclCache')
                .property('permissionGrantingStrategy', ref('aclPermissionGrantingStrategy'))
                .property('aclAuthorizationStrategy', ref('aclAuthorizationStrategy'))

        beans.bean('aclPermissionGrantingStrategy', DefaultPermissionGrantingStrategy)
                .constructorArg(ref('aclAuditLogger'))

        beans.bean('aclAuthorizationStrategy', AclAuthorizationStrategyImpl)
                .constructorArg(AuthorityUtils.createAuthorityList(
                        conf.acl.authority.changeOwnership,
                        conf.acl.authority.modifyAuditingDetails,
                        conf.acl.authority.changeAclDetails) as GrantedAuthority[])
                .property('sidRetrievalStrategy', ref('sidRetrievalStrategy'))

        beans.bean('aclAuditLogger', NullAclAuditLogger)

        def permissionClass = conf.acl.permissionClass
        if (permissionClass instanceof String) {
            permissionClass = grailsApplication.classLoader.loadClass(permissionClass)
        }
        beans.bean('aclPermissionFactory', DefaultPermissionFactory)
                .constructorArg(permissionClass ?: BasePermission)

        beans.bean('aclLookupStrategy', GormAclLookupStrategy)
                .property('aclAuthorizationStrategy', ref('aclAuthorizationStrategy'))
                .property('aclCache', ref('aclCache'))
                .property('permissionFactory', ref('aclPermissionFactory'))
                .property('permissionGrantingStrategy', ref('aclPermissionGrantingStrategy'))
        String algorithm = conf.password.algorithm
        beans.bean('passwordEncoder', classFor('passwordEncoder', DelegatingPasswordEncoder))
                .constructorArg(algorithm)
                .constructorArg(idToPasswordEncoder(conf))
    }

    private void configureExpressionBeans(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        beans.bean('permissionEvaluator', AclPermissionEvaluator)
                .constructorArg(ref('aclService'))
                .property('objectIdentityRetrievalStrategy', ref('objectIdentityRetrievalStrategy'))
                .property('objectIdentityGenerator', ref('objectIdentityRetrievalStrategy'))
                .property('sidRetrievalStrategy', ref('sidRetrievalStrategy'))
                .property('permissionFactory', ref('aclPermissionFactory'))

        beans.bean('expressionParser', SpelExpressionParser)

        beans.bean('aclPermissionCacheOptimizer', AclPermissionCacheOptimizer)
                .constructorArg(ref('aclService'))
                .property('objectIdentityRetrievalStrategy', ref('objectIdentityRetrievalStrategy'))
                .property('sidRetrievalStrategy', ref('sidRetrievalStrategy'))

        beans.bean('expressionHandler', DefaultMethodSecurityExpressionHandler)
                .property('permissionCacheOptimizer', ref('aclPermissionCacheOptimizer'))
                .property('expressionParser', ref('expressionParser'))
                .property('roleHierarchy', ref('roleHierarchy'))
                .property('permissionEvaluator', ref('permissionEvaluator'))
    }

    private void configureSecuredBeans(SpringSecurityBeanDefinitionsPostProcessor beans, conf) {

        debug 'configuring secured services'

        if (conf.useRunAs) {
            beans.bean('runAsManager', RunAsManagerImpl)
                    .property('key', conf.runAs.key)

            beans.bean('runAsAuthenticationProvider', RunAsImplAuthenticationProvider)
                    .property('key', conf.runAs.key)
        }

        beans.bean('securedBeansInterceptor', AclAutoProxyCreator)
                .property('grailsApplication', grailsApplication)
                .property('interceptorNames', ['methodSecurityInterceptor'])
                .property('proxyTargetClass', true)
    }

    private void configureSecurityMetadataSource(SpringSecurityBeanDefinitionsPostProcessor beans, conf, Map voterConfig) {

        // create decision voters

        beans.bean('groovyAwareAclVoter', GroovyAwareAclVoter)

        def aclAccessDecisionManagerDecisionVoters = [
                ref('roleVoter'),
                ref('authenticatedVoter'),
                ref('preInvocationVoter'),
                ref('groovyAwareAclVoter')]

        voterConfig.each { beanName, voterData ->
            beans.bean(beanName as String, AclEntryVoter)
                    .constructorArg(ref('aclService'))
                    .constructorArg(voterData.configAttribute)
                    .constructorArg(voterData.permissions)
                    .property('processDomainObjectClass', voterData.domainObjectClass)
                    .property('internalMethod', voterData.internalMethod)
                    .property('objectIdentityRetrievalStrategy', ref('objectIdentityRetrievalStrategy'))
                    .property('sidRetrievalStrategy', ref('sidRetrievalStrategy'))
            aclAccessDecisionManagerDecisionVoters << ref(beanName as String)
            debug "created AclEntryVoter $beanName for domain class $voterData.domainObjectClass.name with configAttribute $voterData.configAttribute and permissions $voterData.permissions"
        }

        beans.bean('aclAccessDecisionManager', AffirmativeBased)
                .constructorArg(aclAccessDecisionManagerDecisionVoters)
                .property('allowIfAllAbstainDecisions', false)

        // processes AFTER_ACL_COLLECTION_READ configuration settings;
        // filters out records you don't have access to
        beans.bean('afterAclCollectionRead', AclEntryAfterInvocationCollectionFilteringProvider)
                .constructorArg(ref('aclService'))
                .constructorArg([BasePermission.READ])
                .property('objectIdentityRetrievalStrategy', ref('objectIdentityRetrievalStrategy'))
                .property('sidRetrievalStrategy', ref('sidRetrievalStrategy'))

        // processes AFTER_ACL_READ configuration settings;
        // determines access to single instances returned
        beans.bean('afterAclRead', AclEntryAfterInvocationProvider)
                .constructorArg(ref('aclService'))
                .constructorArg([BasePermission.READ])
                .property('objectIdentityRetrievalStrategy', ref('objectIdentityRetrievalStrategy'))
                .property('sidRetrievalStrategy', ref('sidRetrievalStrategy'))

        beans.bean('preInvocationAdvice', ExpressionBasedPreInvocationAdvice)
                .property('expressionHandler', ref('expressionHandler'))

        beans.bean('preInvocationVoter', PreInvocationAuthorizationAdviceVoter)
                .constructorArg(ref('preInvocationAdvice'))

        beans.bean('postInvocationAdvice', ExpressionBasedPostInvocationAdvice)
                .constructorArg(ref('expressionHandler'))

        beans.bean('annotationInvocationFactory', ExpressionBasedAnnotationAttributeFactory)
                .constructorArg(ref('expressionHandler'))

        Map<String, List<String>> classConfigNameMap = [:]
        Map<String, Map<String, List<String>>> methodConfigNameMap = [:]
        findConfigNames classConfigNameMap, methodConfigNameMap

        beans.bean('serviceStaticMethodSecurityMetadataSource', ServiceStaticMethodSecurityMetadataSource)
                .property('classConfigNames', classConfigNameMap)
                .property('methodConfigNames', methodConfigNameMap)

        beans.bean('prePostAnnotationSecurityMetadataSource', PrePostAnnotationSecurityMetadataSource)
                .constructorArg(ref('annotationInvocationFactory'))
        beans.bean('grailsSecuredAnnotationSecurityMetadataSource', GrailsSecuredAnnotationSecurityMetadataSource)
                .property('serviceClassNames', grailsApplication.serviceClasses*.clazz.name)
        beans.bean('springSecuredAnnotationSecurityMetadataSource', SpringSecuredAnnotationSecurityMetadataSource)

        def metadataSources = [
                ref('prePostAnnotationSecurityMetadataSource'),
                ref('springSecuredAnnotationSecurityMetadataSource'),
                ref('grailsSecuredAnnotationSecurityMetadataSource'),
                ref('serviceStaticMethodSecurityMetadataSource')]
        beans.bean('aclSecurityMetadataSource', ProxyAwareDelegatingMethodSecurityMetadataSource)
                .property('methodSecurityMetadataSources', metadataSources)

        beans.bean('aclPostInvocationProvider', PostInvocationAdviceProvider)
                .constructorArg(ref('postInvocationAdvice'))
        beans.bean('aclAfterInvocationManager', AfterInvocationProviderManager)
                .property('providers', [
                        ref('aclPostInvocationProvider'),
                        ref('afterAclRead'),
                        ref('afterAclCollectionRead')])

        beans.bean('methodSecurityInterceptor', MethodSecurityInterceptor)
                .property('accessDecisionManager', ref('aclAccessDecisionManager'))
                .property('authenticationManager', ref('authenticationManager'))
                .property('afterInvocationManager', ref('aclAfterInvocationManager'))
                .property('securityMetadataSource', ref('aclSecurityMetadataSource'))
                .property('runAsManager', ref('runAsManager'))
                .property('validateConfigAttributes', false)

    }

    private void findConfigNames(Map<String, List<String>> classConfigNames,
                                 Map<String, Map<String, List<String>>> methodConfigNames) {

        /*
        Look for configurations like this in services:

        static springSecurityACL = [
            getReportName: ['ROLE_USER', 'ROLE_ADMIN'],
            getAllReports: ['ROLE_USER', 'AFTER_ACL_COLLECTION_READ'],
            getReport: ['ROLE_USER', 'AFTER_ACL_READ'],
            updateReport: ['ACL_REPORT_WRITE'],
            deleteReport: ['ACL_REPORT_DELETE']
        ]
        */

        for (serviceClass in grailsApplication.serviceClasses) {
            //methodConfigNames.put(serviceClass.clazz.name, [:])
            methodConfigNames[serviceClass.clazz.name] = [:]
        }

        for (serviceClass in grailsApplication.serviceClasses) {
            if (!GCU.isStaticProperty(serviceClass.clazz, 'springSecurityACL')) {
                continue
            }

            String className = serviceClass.clazz.name
            def springSecurityACL = serviceClass.clazz.springSecurityACL
            springSecurityACL.each { methodName, configNames ->
                if ('*'.equals(methodName)) {
                    //classConfigNames.put(className,configNames)
                    classConfigNames[className] = configNames
                } else {
                    methodConfigNames[className][methodName] = configNames
                }
            }
        }
    }

    private Map buildVoterConfig(conf) {

        /*
        Look for annotations like this in domain classes:

        @AclVoters([
            @AclVoter(name='aclReportWriteVoter',
                      configAttribute='ACL_REPORT_WRITE',
                      permissions=['ADMINISTRATION', 'WRITE']),
            @AclVoter(name='aclReportDeleteVoter',
                      configAttribute='ACL_REPORT_DELETE',
                      permissions=['ADMINISTRATION', 'DELETE'])
        ])

        In addition you can declare a config attribute 'acl.voters':

        grails.plugin.springsecurity.acl.voters = [
            aclReportWriteVoter: [
                domainObjectClass: Report,
                configAttribute: 'ACL_REPORT_WRITE',
                permissions: [BasePermission.ADMINISTRATION,
                              BasePermission.WRITE]
            ],

            aclReportDeleteVoter: [
                domainObjectClass: Report,
                configAttribute: 'ACL_REPORT_DELETE',
                permissions: [BasePermission.ADMINISTRATION,
                              BasePermission.DELETE]
            ]
        ]
        */

        Map config = conf.acl.voters.clone()

        for (dc in grailsApplication.domainClasses) {
            for (annotation in findAclVoterAnnotations(dc.clazz)) {
                def permissions = []
                for (String permissionName in annotation.permissions()) {
                    permissions << BasePermission."$permissionName"
                }
                config[annotation.name()] = [
                        configAttribute: annotation.configAttribute(),
                        domainObjectClass: dc.clazz,
                        permissions: permissions]
            }
        }

        config
    }

    /**
     * Look for @AclVoter annotations in the specified domain class.
     */
    private List<AclVoter> findAclVoterAnnotations(Class<?> domainClass) {
        List<AclVoter> annotations = []

        AclVoter aclVoterAnnotation = domainClass.getAnnotation(AclVoter)
        if (aclVoterAnnotation) {
            annotations << aclVoterAnnotation
        }

        AclVoters aclVotersAnnotation = domainClass.getAnnotation(AclVoters)
        if (aclVotersAnnotation) {
            annotations.addAll aclVotersAnnotation.value() as List
        }

        annotations
    }

    private void debug(message) {
//      log.debug message
//      println message
    }

    Map<String, PasswordEncoder> idToPasswordEncoder(ConfigObject conf) {

        MessageDigestPasswordEncoder messsageDigestPasswordEncoderMD5 = new MessageDigestPasswordEncoder(ENCODING_ID_MD5)
        messsageDigestPasswordEncoderMD5.encodeHashAsBase64 = conf.password.encodeHashAsBase64 // false
        messsageDigestPasswordEncoderMD5.iterations = conf.password.hash.iterations // 10000

        MessageDigestPasswordEncoder messsageDigestPasswordEncoderSHA1 = new MessageDigestPasswordEncoder(ENCODING_ID_SHA1)
        messsageDigestPasswordEncoderSHA1.encodeHashAsBase64 = conf.password.encodeHashAsBase64 // false
        messsageDigestPasswordEncoderSHA1.iterations = conf.password.hash.iterations // 10000

        MessageDigestPasswordEncoder messsageDigestPasswordEncoderSHA256 = new MessageDigestPasswordEncoder(ENCODING_IDSHA256)
        messsageDigestPasswordEncoderSHA256.encodeHashAsBase64 = conf.password.encodeHashAsBase64 // false
        messsageDigestPasswordEncoderSHA256.iterations = conf.password.hash.iterations // 10000

        int strength = conf.password.bcrypt.logrounds
        [(ENCODING_ID_BCRYPT): new BCryptPasswordEncoder(strength),
         (ENCODING_ID_LDAP): new LdapShaPasswordEncoder(),
         (ENCODING_ID_MD4): new Md4PasswordEncoder(),
         (ENCODING_ID_MD5): messsageDigestPasswordEncoderMD5,
         (ENCODING_ID_NOOP): NoOpPasswordEncoder.getInstance(),
         (ENCODING_ID_PBKDF2): Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8(),
         (ENCODING_ID_SCRYPT): SCryptPasswordEncoder.defaultsForSpringSecurity_v5_8(),
         (ENCODING_ID_SHA1): messsageDigestPasswordEncoderSHA1,
         (ENCODING_IDSHA256): messsageDigestPasswordEncoderSHA256,
         'sha256': new StandardPasswordEncoder()]
    }

    private Class classFor(String beanName, Class defaultType) {
        beanTypeResolver.resolveType beanName, defaultType
    }

}

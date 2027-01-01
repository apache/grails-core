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
package grails.plugin.springsecurity.ldap

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment
import org.springframework.security.core.authority.mapping.NullAuthoritiesMapper
import org.springframework.security.ldap.DefaultLdapUsernameToDnMapper
import org.springframework.security.ldap.DefaultSpringSecurityContextSource
import org.springframework.security.ldap.authentication.BindAuthenticator
import org.springframework.security.ldap.authentication.LdapAuthenticationProvider
import org.springframework.security.ldap.authentication.NullLdapAuthoritiesPopulator
import org.springframework.security.ldap.authentication.PasswordComparisonAuthenticator
import org.springframework.security.ldap.search.FilterBasedLdapUserSearch
import org.springframework.security.ldap.userdetails.InetOrgPersonContextMapper
import org.springframework.security.ldap.userdetails.LdapUserDetailsMapper
import org.springframework.security.ldap.userdetails.PersonContextMapper

import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ldap.core.GrailsLdapRoleMapper
import grails.plugin.springsecurity.ldap.core.GrailsSimpleDirContextAuthenticationStrategy
import grails.plugin.springsecurity.ldap.core.SimpleAuthenticationSource
import grails.plugin.springsecurity.ldap.userdetails.DatabaseOnlyLdapAuthoritiesPopulator
import grails.plugin.springsecurity.ldap.userdetails.GrailsLdapAuthoritiesPopulator
import grails.plugin.springsecurity.ldap.userdetails.GrailsLdapUserDetailsManager
import grails.plugin.springsecurity.userdetails.GormUserDetailsService
import grails.plugins.Plugin
import grails.spring.BeanBuilder

import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.ref

@SuppressWarnings('GroovyUnusedDeclaration')
class SpringSecurityLdapGrailsPlugin extends Plugin {

    String grailsVersion = '7.0.0 > *'
    List loadAfter = ['springSecurityCore']
    String author = 'Burt Beckwith'
    String authorEmail = ''
    String title = 'LDAP authentication support for the Spring Security plugin.'
    String description = 'LDAP authentication support for the Spring Security plugin.'
    String documentation = 'https://grails.apache.org/documentation.html'
    String license = 'APACHE'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org']
    def issueManagement = [url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']

    private static final String PLUGIN_NAME = 'springSecurityLdap'
    private static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'springSecurityLdapBeanDefinitionsPostProcessor'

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

    private void loadDefaultSettings() {
        defaultSettingsLoaded = true
        def conf = SpringSecurityUtils.securityConfig
        if (conf && conf.active) {
            SpringSecurityUtils.loadSecondaryConfig 'DefaultLdapSecurityConfig'
        }
    }

    private SpringSecurityBeanDefinitionsPostProcessor buildBeanDefinitions() {

        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active) {
            return null
        }

        if (!defaultSettingsLoaded) {
            // the plugin was applied without its doWithSpring
            loadDefaultSettings()
        }
        // have to get again after overlaying DefaultLdapSecurityConfig
        conf = SpringSecurityUtils.securityConfig

        if (!conf.ldap.active) {
            return null
        }

        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true

        if (printStatusMessages) {
            println '\nConfiguring Spring Security LDAP ...'
        }

        SpringSecurityUtils.registerProvider 'ldapAuthProvider'

        Class<?> contextFactoryClass = classForName(conf.ldap.context.contextFactoryClassName)
        // com.sun.jndi.ldap.LdapCtxFactory
        Class<?> dirObjectFactoryClass = classForName(conf.ldap.context.dirObjectFactoryClassName)
        // org.springframework.ldap.core.support.DefaultDirObjectFactory

        def beans = new SpringSecurityBeanDefinitionsPostProcessor(PLUGIN_NAME, SpringSecurityBeanDefinitionsPostProcessor.EXTENSION_ORDER)

        beans.bean('authenticationStrategy', GrailsSimpleDirContextAuthenticationStrategy)
                .property('userDn', conf.ldap.context.managerDn) // 'cn=admin,dc=example,dc=com'

        beans.bean('contextSource', DefaultSpringSecurityContextSource)
                .constructorArg(conf.ldap.context.server) // 'ldap://localhost:389'
                .property('authenticationSource', ref('ldapAuthenticationSource'))
                .property('authenticationStrategy', ref('authenticationStrategy'))
                .property('userDn', conf.ldap.context.managerDn) // 'cn=admin,dc=example,dc=com'
                .property('password', conf.ldap.context.managerPassword) // 'secret'
                .property('contextFactory', contextFactoryClass)
                .property('dirObjectFactory', dirObjectFactoryClass)
                .property('baseEnvironmentProperties', conf.ldap.context.baseEnvironmentProperties) // none
                .property('cacheEnvironmentProperties', conf.ldap.context.cacheEnvironmentProperties) // true
                .property('anonymousReadOnly', conf.ldap.context.anonymousReadOnly) // false
                .property('referral', conf.ldap.context.referral) // null

        beans.bean('ldapAuthenticationSource', SimpleAuthenticationSource)
                .property('principal', conf.ldap.context.managerDn) // 'cn=admin,dc=example,dc=com'
                .property('credentials', conf.ldap.context.managerPassword) // 'secret'

        String[] searchAttributesToReturn = toStringArray(conf.ldap.search.attributesToReturn) // null - all
        beans.bean('ldapUserSearch', FilterBasedLdapUserSearch)
                .constructorArg(conf.ldap.search.base)
                .constructorArg(conf.ldap.search.filter)
                .constructorArg(ref('contextSource'))
                .property('searchSubtree', conf.ldap.search.searchSubtree) // true
                .property('derefLinkFlag', conf.ldap.search.derefLink) // false
                .property('searchTimeLimit', conf.ldap.search.timeLimit) // 0 (unlimited)
                .property('returningAttributes', searchAttributesToReturn)

        String[] attributesToReturn = toStringArray(conf.ldap.authenticator.attributesToReturn) // null - all
        String[] dnPatterns = toStringArray(conf.ldap.authenticator.dnPatterns) // null
        if (conf.ldap.authenticator.useBind) {
            def ldapAuthenticator = beans.bean('ldapAuthenticator', BindAuthenticator)
                    .constructorArg(ref('contextSource'))
                    .property('userSearch', ref('ldapUserSearch'))
            if (attributesToReturn != null) {
                ldapAuthenticator.property('userAttributes', attributesToReturn)
            }
            if (dnPatterns) {
                ldapAuthenticator.property('userDnPatterns', dnPatterns)
            }
        } else {
            def ldapAuthenticator = beans.bean('ldapAuthenticator', PasswordComparisonAuthenticator)
                    .constructorArg(ref('contextSource'))
                    .property('userSearch', ref('ldapUserSearch'))
            if (attributesToReturn != null) {
                ldapAuthenticator.property('userAttributes', attributesToReturn)
            }
            if (dnPatterns) {
                ldapAuthenticator.property('userDnPatterns', dnPatterns)
            }
            ldapAuthenticator
                    .property('passwordAttributeName', conf.ldap.authenticator.passwordAttributeName)
                    .property('passwordEncoder', ref('passwordEncoder'))
        }

        if (conf.ldap.mapper.userDetailsClass == 'person') {
            beans.bean('ldapUserDetailsMapper', PersonContextMapper)
        } else if (conf.ldap.mapper.userDetailsClass == 'inetOrgPerson') {
            beans.bean('ldapUserDetailsMapper', InetOrgPersonContextMapper)
        } else {
            def ldapUserDetailsMapper = beans.bean('ldapUserDetailsMapper', LdapUserDetailsMapper)
                    .property('convertToUpperCase', conf.ldap.mapper.convertToUpperCase) // true
                    .property('passwordAttributeName', conf.ldap.mapper.passwordAttributeName) // 'userPassword'
                    .property('rolePrefix', conf.ldap.authorities.prefix) // 'ROLE_'
            if (conf.ldap.mapper.roleAttributes) {
                ldapUserDetailsMapper.property('roleAttributes', conf.ldap.mapper.roleAttributes)
            }
        }

        if (conf.ldap.authorities.retrieveGroupRoles) {
            def ldapAuthoritiesPopulator = beans.bean('ldapAuthoritiesPopulator', GrailsLdapAuthoritiesPopulator)
                    .constructorArg(ref('contextSource'))
                    .constructorArg(conf.ldap.authorities.groupSearchBase)
                    .property('groupRoleAttribute', conf.ldap.authorities.groupRoleAttribute) // 'cn'
                    .property('groupSearchFilter', conf.ldap.authorities.groupSearchFilter) // 'uniquemember={0}'
                    .property('searchSubtree', conf.ldap.authorities.searchSubtree) // true
            if (conf.ldap.authorities.defaultRole) {
                ldapAuthoritiesPopulator.property('defaultRole', conf.ldap.authorities.defaultRole)
            }
            ldapAuthoritiesPopulator.property('ignorePartialResultException', conf.ldap.authorities.ignorePartialResultException) // false
            if (conf.ldap.useRememberMe && conf.ldap.authorities.retrieveDatabaseRoles) { // false
                ldapAuthoritiesPopulator.property('userDetailsService', ref('ldapRememberMeUserDetailsService'))
            } else {
                ldapAuthoritiesPopulator.property('userDetailsService', ref('userDetailsService'))
            }
            ldapAuthoritiesPopulator
                    .property('retrieveDatabaseRoles', conf.ldap.authorities.retrieveDatabaseRoles) // false
                    // Use to cleanup LDAP (Active Directory) Group names
                    // Spaces are automatically converted to underscores
                    .property('rolePrefix', conf.ldap.authorities.prefix) // 'ROLE_'
                    .property('roleStripPrefix', conf.ldap.authorities.clean.prefix) // null
                    .property('roleStripSuffix', conf.ldap.authorities.clean.suffix) // null
                    .property('roleConvertDashes', conf.ldap.authorities.clean.dashes) // false
                    .property('roleToUpperCase', conf.ldap.authorities.clean.uppercase) // false
        } else if (conf.ldap.authorities.retrieveDatabaseRoles) {
            def ldapAuthoritiesPopulator = beans.bean('ldapAuthoritiesPopulator', DatabaseOnlyLdapAuthoritiesPopulator)
            if (conf.ldap.authorities.defaultRole) {
                ldapAuthoritiesPopulator.property('defaultRole', conf.ldap.authorities.defaultRole)
            }
            if (conf.ldap.useRememberMe) {
                ldapAuthoritiesPopulator.property('userDetailsService', ref('ldapRememberMeUserDetailsService'))
            } else {
                ldapAuthoritiesPopulator.property('userDetailsService', ref('userDetailsService'))
            }
        } else {
            beans.bean('ldapAuthoritiesPopulator', NullLdapAuthoritiesPopulator)
        }

        beans.bean('ldapAuthoritiesMapper', NullAuthoritiesMapper)

        beans.bean('ldapAuthProvider', LdapAuthenticationProvider)
                .constructorArg(ref('ldapAuthenticator'))
                .constructorArg(ref('ldapAuthoritiesPopulator'))
                .property('userDetailsContextMapper', ref('ldapUserDetailsMapper'))
                .property('hideUserNotFoundExceptions', conf.ldap.auth.hideUserNotFoundExceptions) // true
                .property('useAuthenticationRequestCredentials', conf.ldap.auth.useAuthPassword) // true
                .property('authoritiesMapper', ref('ldapAuthoritiesMapper'))

        if (conf.ldap.useRememberMe) {
            if (!conf.rememberMe.persistent) {
                println '\n\nERROR: LDAP remember-me requires persistent remember-me; run the s2-create-persistent-token script to configure this\n\n'
                System.exit 1
            }

            // needed just for database role lookups
            if (conf.ldap.authorities.retrieveGroupRoles) {
                beans.bean('ldapRememberMeUserDetailsService', GormUserDetailsService)
                        .property('grailsApplication', grailsApplication)
            }

            String[] detailsAttributesToRetrieve = toStringArray(conf.ldap.rememberMe.detailsManager.attributesToRetrieve)
            // null - all
            def userDetailsService = beans.bean('userDetailsService', GrailsLdapUserDetailsManager)
                    .constructorArg(ref('contextSource'))
                    .property('usernameMapper', ref('ldapUsernameMapper'))
                    .property('userDetailsMapper', ref('ldapUserDetailsMapper'))
                    .property('roleMapper', ref('ldapRoleMapper'))
                    .property('passwordAttributeName', conf.ldap.rememberMe.detailsManager.passwordAttributeName) // 'userPassword'
                    .property('groupSearchBase', conf.ldap.rememberMe.detailsManager.groupSearchBase) // 'cn=groups'
                    .property('groupRoleAttributeName', conf.ldap.rememberMe.detailsManager.groupRoleAttributeName) // 'cn'
                    .property('groupMemberAttributeName', conf.ldap.rememberMe.detailsManager.groupMemberAttributeName)
            // 'uniquemember'
            if (detailsAttributesToRetrieve != null) {
                userDetailsService.property('attributesToRetrieve', detailsAttributesToRetrieve)
            }

            beans.bean('ldapRoleMapper', GrailsLdapRoleMapper)
                    .property('rolePrefix', conf.ldap.authorities.prefix) // 'ROLE_'
                    .property('groupRoleAttributeName', conf.ldap.rememberMe.detailsManager.groupRoleAttributeName) // 'cn'

            beans.bean('ldapUsernameMapper', DefaultLdapUsernameToDnMapper)
                    .constructorArg(conf.ldap.rememberMe.usernameMapper.userDnBase)
                    .constructorArg(conf.ldap.rememberMe.usernameMapper.usernameAttribute)
        }

        if (printStatusMessages) {
            println '... finished configuring Spring Security LDAP\n'
        }

        beans
    }

    private String[] toStringArray(value) {
        if (value == null) {
            return null
        }
        if (value instanceof String) {
            value = [value]
        }
        value as String[]
    }

    private Class<?> classForName(String name) {
        Class.forName name, true, Thread.currentThread().contextClassLoader
    }
}

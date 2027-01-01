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
package grails.plugin.springsecurity.ui.strategy

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.transaction.TransactionStatus
import org.springframework.util.ClassUtils

import grails.core.GrailsApplication
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.InvalidValueException
import grails.plugin.springsecurity.ui.SpringSecurityUiService
import grails.util.GrailsNameUtils
import org.grails.core.artefact.DomainClassArtefactHandler

/**
 * The plugin's default property handling: the 'params' names the plugin uses for the properties of the
 * user, role and requestmap domain classes (e.g. 'username') are mapped to the property names the security
 * configuration sets for them. Registered as the {@code uiPropertiesStrategy} bean.
 *
 * @author <a href='mailto:burt@burtbeckwith.com'>Burt Beckwith</a>
 */
@CompileStatic
class DefaultPropertiesStrategy implements PropertiesStrategy {

    // The messages keep the logger they had when the service handled properties itself, so the logging
    // configuration the plugin documents for them still applies
    private static final Logger log = LoggerFactory.getLogger(SpringSecurityUiService)

    /**
     * Has the domain classes the security configuration names. A bean of this class, or of a subclass, is
     * given the {@code grailsApplication} bean unless its definition sets this property.
     */
    @Autowired(required = false)
    GrailsApplication grailsApplication

    /**
     * Handles a failure to set properties. A bean of this class, or of a subclass, is given the
     * {@code uiErrorsStrategy} bean unless its definition sets this property.
     */
    @Autowired(required = false)
    @Qualifier('uiErrorsStrategy')
    ErrorsStrategy uiErrorsStrategy

    /**
     * Not used: this strategy does not call the service.
     *
     * @deprecated the default property handling is done by this class, so it needs no service
     */
    @Deprecated
    SpringSecurityUiService springSecurityUiService

    private volatile Map<Class<?>, Map<String, String>> classMappings
    private volatile Map<String, Class<?>> domainClassesByControllerName

    /**
     * @return the class mappings this strategy maps names with: those it was given, or else those
     * {@link #findClassMappings()} returns, found the first time they are needed
     */
    Map<Class<?>, Map<String, String>> getClassMappings() {
        Map<Class<?>, Map<String, String>> mappings = classMappings
        if (mappings == null) {
            mappings = findClassMappings().asImmutable()
            classMappings = mappings
        }
        mappings
    }

    /**
     * @param classMappings the class mappings to map names with, in place of those of {@link #findClassMappings()}
     */
    void setClassMappings(Map<Class<?>, Map<String, String>> classMappings) {
        this.classMappings = classMappings == null ? null : classMappings.asImmutable()
    }

    @CompileDynamic
    Map<Class<?>, Map<String, String>> findClassMappings() {
        def conf = SpringSecurityUtils.securityConfig
        Map<String, Class<?>> domainClasses = getDomainClassesByControllerName()

        def mappings = [:]

        def userLookup = conf.userLookup
        mappings[domainClasses.user] = [
                username: userLookup.usernamePropertyName ?: '',
                enabled: userLookup.enabledPropertyName ?: '',
                password: userLookup.passwordPropertyName ?: '',
                authorities: userLookup.authoritiesPropertyName ?: '',
                accountExpired: userLookup.accountExpiredPropertyName ?: '',
                accountLocked: userLookup.accountLockedPropertyName ?: '',
                passwordExpired: userLookup.passwordExpiredPropertyName ?: ''].asImmutable()

        mappings[domainClasses.role] = [authority: conf.authority.nameField ?: ''].asImmutable()

        def requestMap = conf.requestMap
        mappings[domainClasses.requestmap] = [
                url: requestMap.urlField ?: '',
                configAttribute: requestMap.configAttributeField ?: '',
                httpMethod: requestMap.httpMethodField ?: ''].asImmutable()

        mappings
    }

    @CompileDynamic
    def getProperty(instance, String paramName) {
        if (!instance) return

        if (paramName.endsWith('.id')) {
            paramName = paramName[0..-4]
        }

        def value = instance
        String currentPath = ''
        for (String paramNamePart in paramName.split('\\.')) {
            currentPath += paramNamePart

            String classPropertyName = GrailsNameUtils.getPropertyName(
                    unproxy(value.getClass()).name)

            String propertyName = paramNameToPropertyName(
                    paramNamePart, classPropertyName)

            try {
                if (instance.metaClass.getMetaProperty(propertyName)?.getter) {
                    value = value[propertyName]
                    if (value == null) return
                } else {
                    log.error 'Attempted to read non-existent property {} in {}', currentPath as String, instance as String
                    return
                }
            }
            catch (e) {
                throw new InvalidValueException(propertyName, paramNamePart, value, e)
            }

            currentPath += '.'
        }

        value
    }

    @CompileDynamic
    String paramNameToPropertyName(String paramName, String controllerName) {
        // Properties in the ACL classes and RegistrationCode aren't currently
        // configurable, and the PersistentLogin class is generated but its
        // properties also aren't configurable. Since this method is only by
        // the controllers to be able to hard-code param names and lookup the
        // actual domain class property name we can short-circuit the logic here.
        // Additionally there's no need to support nested properties (e.g.
        // 'aclClass.className' for AclObjectIdentity search) since those are
        // not used in GSP for classes with configurable properties.

        if (!paramName) {
            return paramName
        }

        Class<?> clazz = getDomainClassesByControllerName()[controllerName]
        String name
        if (clazz) {
            String key = paramName
            if (paramName.endsWith('.id')) {
                key = paramName[0..-4]
            }
            name = getClassMappings()[clazz][key]
        }
        name ?: paramName
    }

    @CompileDynamic
    def setProperties(Map data, instanceOrClass, TransactionStatus transactionStatus) {
        if (instanceOrClass == null) return

        updateKeys data, instanceOrClass

        def instance
        try {
            if (instanceOrClass instanceof Class) {
                instance = instanceOrClass.newInstance(data)
            } else {
                instance = instanceOrClass
                instance.properties = data
            }
        }
        catch (e) {
            uiErrorsStrategy.handleException e, instance, data, this, 'setProperties', transactionStatus
        }

        instance
    }

    /**
     * Replaces each key of the data that is a 'params' name (e.g. 'username') with the name of the property
     * the class mappings have for it in the class of the instance.
     *
     * @param data the data, whose keys are replaced
     * @param instanceOrClass an instance or Class
     */
    @CompileDynamic
    void updateKeys(Map data, instanceOrClass) {
        Class clazz
        if (instanceOrClass instanceof Class) {
            clazz = instanceOrClass
        } else {
            clazz = instanceOrClass.getClass()
        }

        Map<String, String> mappings = getClassMappings()[unproxy(clazz)]
        if (!mappings) return

        def removed = [:]
        ([] + data.keySet()).each { String paramName ->
            String mappedKey = mappings[paramName]
            if (mappedKey && mappedKey != paramName) {
                removed[mappedKey] = data.remove(paramName)
            }
        }
        data.putAll removed
    }

    /**
     * @param clazz a class, which may be a proxy class
     * @return the class, or the class a proxy class proxies
     */
    Class<?> unproxy(Class<?> clazz) {
        Class<?> current = clazz
        while (isProxy(current)) {
            current = current.superclass
        }
        current
    }

    /**
     * @param clazz a class
     * @return whether the class is a CGLIB or Hibernate proxy class
     */
    boolean isProxy(Class<?> clazz) {
        if (clazz.superclass == Object) {
            return false
        }

        if (ClassUtils.isCglibProxyClass(clazz)) {
            return true
        }

        // Javassist
        clazz.interfaces.any { Class<?> it -> it.name.contains('org.hibernate.proxy.HibernateProxy') }
    }

    /**
     * @return the user, role and requestmap domain classes the security configuration names, under the names
     * of their controllers ('user', 'role' and 'requestmap'), found the first time they are needed
     */
    protected Map<String, Class<?>> getDomainClassesByControllerName() {
        Map<String, Class<?>> domainClasses = domainClassesByControllerName
        if (domainClasses == null) {
            domainClasses = findDomainClassesByControllerName().asImmutable()
            domainClassesByControllerName = domainClasses
        }
        domainClasses
    }

    @CompileDynamic
    private Map<String, Class<?>> findDomainClassesByControllerName() {
        def conf = SpringSecurityUtils.securityConfig
        [requestmap: findDomainClass(conf.requestMap.className),
         role: findDomainClass(conf.authority.className),
         user: findDomainClass(conf.userLookup.userDomainClassName)]
    }

    private Class<?> findDomainClass(Object name) {
        if (!name || grailsApplication == null) {
            return null
        }
        grailsApplication.getArtefact(DomainClassArtefactHandler.TYPE, name.toString())?.clazz
    }
}

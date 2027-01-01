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

import org.springframework.transaction.support.SimpleTransactionStatus
import spock.lang.Specification
import spock.lang.Unroll

import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.plugin.springsecurity.SpringSecurityUtils
import org.grails.core.artefact.DomainClassArtefactHandler

/**
 * The default property handling, which needs the domain classes of the application and an errors strategy,
 * and no UI service.
 */
class DefaultPropertiesStrategySpec extends Specification {

    ErrorsStrategy errors = Mock()
    DefaultPropertiesStrategy strategy = new DefaultPropertiesStrategy(grailsApplication: application(), uiErrorsStrategy: errors)

    void setup() {
        SpringSecurityUtils.securityConfig = new ConfigSlurper().parse('''
            userLookup {
                userDomainClassName = 'test.User'
                usernamePropertyName = 'login'
                enabledPropertyName = 'active'
                passwordPropertyName = 'secret'
            }
            authority {
                className = 'test.Role'
                nameField = 'name'
            }
            requestMap {
                className = 'test.Requestmap'
                urlField = 'pattern'
                configAttributeField = 'access'
            }
        ''')
    }

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
    }

    void 'the class mappings map the params names to the properties the security configuration names'() {
        expect:
        strategy.findClassMappings() == [
                (User): [username: 'login', enabled: 'active', password: 'secret', authorities: '',
                         accountExpired: '', accountLocked: '', passwordExpired: ''],
                (Role): [authority: 'name'],
                (Requestmap): [url: 'pattern', configAttribute: 'access', httpMethod: '']]
    }

    @Unroll
    void "the params name '#paramName' of the #controllerName controller is the property '#propertyName'"() {
        expect:
        strategy.paramNameToPropertyName(paramName, controllerName) == propertyName

        where:
        paramName     | controllerName || propertyName
        'username'    | 'user'         || 'login'
        'username.id' | 'user'         || 'login'
        'enabled'     | 'user'         || 'active'
        'email'       | 'user'         || 'email'
        'authority'   | 'role'         || 'name'
        'url'         | 'requestmap'   || 'pattern'
        'username'    | 'aclClass'     || 'username'
        ''            | 'user'         || ''
        null          | 'user'         || null
    }

    void 'a property is read through the name the security configuration gives it'() {
        given:
        def user = new User(login: 'alice', email: 'alice@example.com')

        expect:
        strategy.getProperty(user, 'username') == 'alice'
        strategy.getProperty(user, 'username.id') == 'alice'
        strategy.getProperty(user, 'email') == 'alice@example.com'
        strategy.getProperty(new Role(name: 'ROLE_ADMIN'), 'authority') == 'ROLE_ADMIN'
        strategy.getProperty(new Requestmap(pattern: '/admin/**'), 'url') == '/admin/**'

        and: 'a property the instance does not have, or no instance, has no value'
        strategy.getProperty(user, 'nickname') == null
        strategy.getProperty(null, 'username') == null
    }

    void 'properties are set through the names the security configuration gives them'() {
        given:
        Map data = [username: 'bob', email: 'bob@example.com']

        when: 'a new instance is created'
        User created = strategy.setProperties(data, User, null)

        then:
        created.login == 'bob'
        created.email == 'bob@example.com'
        data == [login: 'bob', email: 'bob@example.com']

        when: 'an instance is updated'
        def existing = new User(login: 'carol')
        def updated = strategy.setProperties([username: 'dave', enabled: true], existing, null)

        then:
        updated.is(existing)
        existing.login == 'dave'
        existing.active
    }

    void 'a property that cannot be set is handed to the uiErrorsStrategy, with this strategy as the source'() {
        given:
        def status = new SimpleTransactionStatus()

        when:
        def created = strategy.setProperties([nickname: 'eve'], User, status)

        then:
        created == null
        1 * errors.handleException(_ as MissingPropertyException, null, [nickname: 'eve'], strategy, 'setProperties', status)
    }

    void 'the class mappings it is given replace those it would find'() {
        given:
        strategy.classMappings = [(User): [username: 'email']]

        expect:
        strategy.classMappings == [(User): [username: 'email']]
        strategy.paramNameToPropertyName('username', 'user') == 'email'
        strategy.setProperties([username: 'frank@example.com'], User, null).email == 'frank@example.com'
    }

    void 'a subclass that maps names its own way is used for reading and setting properties'() {
        given:
        def custom = new EmailUsernamesStrategy(grailsApplication: application(), uiErrorsStrategy: errors)

        expect:
        custom.getProperty(new User(login: 'grace', email: 'grace@example.com'), 'username') == 'grace@example.com'
        custom.setProperties([username: 'heidi@example.com'], User, null).email == 'heidi@example.com'
        custom.paramNameToPropertyName('username', 'user') == 'email'
    }

    void 'a class that is not a proxy is its own class'() {
        expect:
        !strategy.isProxy(User)
        strategy.unproxy(User) == User
    }

    private GrailsApplication application() {
        Stub(GrailsApplication) {
            getArtefact(DomainClassArtefactHandler.TYPE, 'test.User') >> domainClass(User)
            getArtefact(DomainClassArtefactHandler.TYPE, 'test.Role') >> domainClass(Role)
            getArtefact(DomainClassArtefactHandler.TYPE, 'test.Requestmap') >> domainClass(Requestmap)
        }
    }

    private GrailsClass domainClass(Class<?> type) {
        Stub(GrailsClass) {
            getClazz() >> type
        }
    }

    /** Maps 'username' to the email address, in place of the property the security configuration names. */
    static class EmailUsernamesStrategy extends DefaultPropertiesStrategy {

        @Override
        Map<Class<?>, Map<String, String>> findClassMappings() {
            Map<Class<?>, Map<String, String>> mappings = new LinkedHashMap<>(super.findClassMappings())
            mappings[User] = [username: 'email']
            mappings
        }
    }
}

/** Binds data to its properties as a domain class does. */
class User {

    String login
    String email
    boolean active

    void setProperties(Map data) {
        data.each { String name, value -> setProperty(name, value) }
    }
}

class Role {

    String name
}

class Requestmap {

    String pattern
    String access
}

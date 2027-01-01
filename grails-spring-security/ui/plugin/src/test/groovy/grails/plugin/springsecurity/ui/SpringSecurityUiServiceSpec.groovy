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

import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import spock.lang.Specification
import spock.lang.Unroll

import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.strategy.DefaultErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultPropertiesStrategy
import grails.plugin.springsecurity.ui.strategy.ErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.PropertiesStrategy
import grails.testing.services.ServiceUnitTest

@Unroll
class SpringSecurityUiServiceSpec extends Specification implements ServiceUnitTest<SpringSecurityUiService> {

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
    }

    void "forgot password email subject is loaded from config if config exists"() {
        given: "the subject text exists in messages.properties"
        addForgotPasswordEmailSubjectToMessageSource()

        and: "the legacy config file exists"
        if (hasConfig) {
            SpringSecurityUtils.securityConfig.ui.forgotPassword.emailSubject = 'This is from the config'
        }

        and: "the properties strategy is set"
        service.uiPropertiesStrategy = new DefaultPropertiesStrategy(grailsApplication: grailsApplication)

        and: "the service is initialized"
        updateFromConfig()

        when: "the value of forgotPasswordEmailSubject is requested"
        String results = service.forgotPasswordEmailSubject

        then: "the value from config is used if it exists, else the value from messages.properties is used"
        results == expectedResults

        where:
        hasConfig | expectedResults
        true      | 'This is from the config'
        false     | 'Password Reset'
    }

    void "the service's operations set properties through the uiPropertiesStrategy bean"() {
        given:
        PropertiesStrategy properties = Mock()
        service.uiPropertiesStrategy = properties

        when:
        def user = service.createUser(new RegisterCommand(username: 'alice', email: 'alice@example.com'))

        then:
        1 * properties.setProperties([email: 'alice@example.com', username: 'alice', accountLocked: true, enabled: true], _, null) >> 'a user'
        user == 'a user'
    }

    void "a property the service cannot set is handed to the uiErrorsStrategy bean"() {
        given:
        ErrorsStrategy errors = Mock()
        service.uiErrorsStrategy = errors
        def status = new SimpleTransactionStatus()

        when:
        def command = service.setProperties([nickname: 'eve'], RegisterCommand, status)

        then:
        command == null
        1 * errors.handleException(_ as MissingPropertyException, null, [nickname: 'eve'], _, 'setProperties', status)
    }

    void "the service's own property methods map names with the class mappings of the uiPropertiesStrategy bean"() {
        given:
        service.messageSource = messageSource
        service.uiPropertiesStrategy = new NicknameMappingsStrategy(grailsApplication: grailsApplication)
        service.initialize()

        when:
        Map data = [username: 'alice']
        MappedUser user = service.setProperties(data, MappedUser, null)

        then:
        user.nickname == 'alice'
        data == [nickname: 'alice']
    }

    void 'a strategy that hands a call to the service has it handled the default way, not handed back'() {
        given: 'an errors strategy that hands every call to the service'
        def strategy = new HandingErrorsStrategy(service: service)
        service.uiErrorsStrategy = strategy
        def bean = new DiscardableBean()
        def status = new SimpleTransactionStatus()

        when:
        strategy.handleException(new IllegalStateException('boom'), bean, null, this, 'test', status)

        then:
        strategy.calls == 1
        bean.discards == 1
        status.rollbackOnly

        when: 'the service fails to set a property, which it hands to the strategy'
        status = new SimpleTransactionStatus()
        service.setProperties([nickname: 'eve'], DiscardableBean, status)

        then:
        strategy.calls == 2
        status.rollbackOnly
    }

    void 'the service can be its own error and property strategy'() {
        given:
        service.messageSource = messageSource
        service.uiErrorsStrategy = service
        service.uiPropertiesStrategy = service
        def bean = new DiscardableBean()
        def status = new SimpleTransactionStatus()

        when:
        service.initialize()
        service.handleException(new IllegalStateException('boom'), bean, null, this, 'test', status)

        then:
        bean.discards == 1
        status.rollbackOnly

        when:
        status = new SimpleTransactionStatus()
        def command = service.setProperties([nickname: 'eve'], RegisterCommand, status)

        then:
        command == null
        status.rollbackOnly

        and:
        service.getProperty(new RegisterCommand(username: 'bob'), 'username') == 'bob'
        service.paramNameToPropertyName('username', 'user') == 'username'
    }

    void 'a subclass of the service can be the error strategy, and its overrides that call the default are called once'() {
        given:
        def auditing = new AuditingUiService(messageSource: messageSource)
        auditing.uiErrorsStrategy = auditing
        service.uiErrorsStrategy = auditing
        def status = new SimpleTransactionStatus()

        when: 'the service fails to set a property'
        service.setProperties([nickname: 'eve'], RegisterCommand, status)

        then:
        auditing.operations == ['setProperties']
        status.rollbackOnly

        when: 'the subclass fails to set a property, with itself as its errors strategy'
        status = new SimpleTransactionStatus()
        auditing.setProperties([nickname: 'eve'], RegisterCommand, status)

        then:
        auditing.operations == ['setProperties', 'setProperties']
        status.rollbackOnly
    }

    private void updateFromConfig() {
        service.messageSource = messageSource
        service.initialize()
    }

    protected void addForgotPasswordEmailSubjectToMessageSource() {
        messageSource.addMessage 'spring.security.ui.forgotPassword.email.subject', Locale.US, 'Password Reset'
    }

    /** Hands every call to the service, as a strategy that only adds to the default handling would. */
    static class HandingErrorsStrategy implements ErrorsStrategy {

        SpringSecurityUiService service
        int calls

        void handleException(Throwable t, bean, Map properties, source, String operation, TransactionStatus transactionStatus) {
            calls++
            service.handleException t, bean, properties, source, operation, transactionStatus
        }

        void handleValidationErrors(bean, source, String operation, TransactionStatus transactionStatus) {
            calls++
            service.handleValidationErrors bean, source, operation, transactionStatus
        }
    }

    /** A subclass of the service that records the operations whose exceptions it handles. */
    static class AuditingUiService extends SpringSecurityUiService {

        List<String> operations = []

        @Override
        void handleException(Throwable t, bean, Map properties, source, String operation, TransactionStatus transactionStatus) {
            operations << operation
            super.handleException t, bean, properties, source, operation, transactionStatus
        }
    }

    /** Maps 'username' to the nickname of a MappedUser. */
    static class NicknameMappingsStrategy extends DefaultPropertiesStrategy {

        @Override
        Map<Class<?>, Map<String, String>> findClassMappings() {
            [(MappedUser): [username: 'nickname']]
        }
    }

    static class MappedUser {

        String nickname
    }

    static class DiscardableBean {

        boolean attached
        int discards

        void discard() {
            discards++
        }
    }
}

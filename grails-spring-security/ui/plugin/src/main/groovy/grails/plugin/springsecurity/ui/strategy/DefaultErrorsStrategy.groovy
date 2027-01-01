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
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.transaction.TransactionStatus

import grails.plugin.springsecurity.ui.CommandObject
import grails.plugin.springsecurity.ui.SpringSecurityUiService

/**
 * The plugin's default error handling: logs the problem, discards the bean and marks the transaction
 * rollback-only. Registered as the {@code uiErrorsStrategy} bean.
 *
 * @author <a href='mailto:burt@burtbeckwith.com'>Burt Beckwith</a>
 */
@CompileStatic
class DefaultErrorsStrategy implements ErrorsStrategy {

    // The messages keep the logger they had when the service handled errors itself, so the logging
    // configuration the plugin documents for them still applies
    private static final Logger log = LoggerFactory.getLogger(SpringSecurityUiService)

    /**
     * Resolves the messages of validation errors. A bean of this class, or of a subclass, is given the
     * {@code messageSource} bean unless its definition sets this property.
     */
    @Autowired(required = false)
    @Qualifier('messageSource')
    MessageSource messageSource

    /**
     * Not used: this strategy does not call the service.
     *
     * @deprecated the default error handling is done by this class, so it needs no service
     */
    @Deprecated
    SpringSecurityUiService springSecurityUiService

    @CompileDynamic
    void handleValidationErrors(bean, source, String operation, TransactionStatus transactionStatus) {
        log.warn('Problem in {} at "{}" {} {} : {} {}',
                source as String,
                operation as String,
                isAttached(bean) ? 'updating' : 'creating',
                bean.getClass().simpleName,
                bean as String,
                beanErrors(bean))
        rollbackAndDiscard bean, transactionStatus
    }

    /**
     * @param bean a domain class or @Validateable instance
     * @return the messages of the bean's errors, each on a line of its own
     */
    @CompileDynamic
    String beanErrors(bean) {
        StringBuilder message = new StringBuilder()
        def locale = LocaleContextHolder.getLocale()
        for (fieldErrors in bean.errors) {
            for (error in fieldErrors.allErrors) {
                message << '\n\t' << messageSource.getMessage(error, locale)
            }
        }
        message.toString()
    }

    @CompileDynamic
    void handleException(Throwable t, bean, Map properties, source, String operation,
                         TransactionStatus transactionStatus) {

        boolean attached = bean && !(bean instanceof CommandObject) && bean.attached

        def message = new StringBuilder()
        message << 'Problem in ' << source << ' at "' << operation

        if (bean) {
            message << '" with bean ' << bean.getClass().simpleName << ': ' << bean
        }

        log.error message.toString(), t

        if (transactionStatus) {
            rollbackAndDiscard bean, transactionStatus
        }
    }

    /**
     * @param bean a domain class or @Validateable instance, or null
     * @return whether the bean is a domain class instance attached to the current session
     */
    @CompileDynamic
    boolean isAttached(bean) {
        bean && !(bean instanceof CommandObject) && bean.attached
    }

    /**
     * Discards the bean, unless it is a command object, and marks the transaction rollback-only.
     *
     * @param bean a domain class or @Validateable instance, or null
     * @param transactionStatus the current transaction
     */
    @CompileDynamic
    void rollbackAndDiscard(bean, TransactionStatus transactionStatus) {

        if (bean && !(bean instanceof CommandObject)) {
            bean.discard()
        }

        transactionStatus.setRollbackOnly()
    }
}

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

package grails.plugin.springsecurity.web.authentication

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.security.web.AuthenticationEntryPoint

/**
 * The {@code authenticationEntryPoint} of an application that uses X.509 with the filter chain continuing: the login form
 * entry point when Spring can create the bean the plugin defines for it, which is created exactly as the default
 * {@code authenticationEntryPoint} always is, with the beans of the application and every bean post processor, and otherwise
 * the fallback class, created without a constructor argument as the entry point with X.509 always was. Nothing predicts whether
 * the login form bean can be created: it is created, and the creation answers.
 */
@CompileStatic
@Slf4j
class LoginFormOrFallbackEntryPointFactoryBean implements FactoryBean<AuthenticationEntryPoint>, BeanFactoryAware {

    String loginFormBeanName
    Class<? extends AuthenticationEntryPoint> fallbackType

    private BeanFactory beanFactory

    @Override
    AuthenticationEntryPoint getObject() {
        try {
            return beanFactory.getBean(loginFormBeanName, AuthenticationEntryPoint)
        }
        catch (BeansException e) {
            log.warn 'The login form entry point {} cannot be created ({}), so X.509 keeps the default entry point', loginFormBeanName, (e.mostSpecificCause.message ?: e.mostSpecificCause.class.name)
            return ((AutowireCapableBeanFactory) beanFactory).createBean(fallbackType)
        }
    }

    @Override
    Class<?> getObjectType() {
        AuthenticationEntryPoint
    }

    @Override
    boolean isSingleton() {
        true
    }

    @Override
    void setBeanFactory(BeanFactory beanFactory) {
        this.beanFactory = beanFactory
    }
}

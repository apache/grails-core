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

import groovy.transform.PackageScope

import org.springframework.boot.autoconfigure.condition.ConditionMessage
import org.springframework.boot.autoconfigure.condition.ConditionOutcome
import org.springframework.boot.autoconfigure.condition.SpringBootCondition
import org.springframework.context.annotation.ConditionContext
import org.springframework.core.type.AnnotatedTypeMetadata

import grails.plugin.springsecurity.SpringSecurityUtils

/**
 * Matches when Spring Security is active: the {@code active} setting of the security configuration, with the
 * defaults of the Spring Security plugins merged in, is true in the sense of Groovy truth, which is the test the
 * plugins apply before they register their beans.
 *
 * <p>The security configuration is read rather than the {@code grails.plugin.springsecurity.active} property of the
 * environment, because the two differ: the default comes from {@code DefaultSecurityConfig}, which the environment
 * does not hold; the string {@code 'false'}, as a system property gives it, is true in the sense of Groovy truth, so
 * the plugins stay active; and an environment variable is seen by the environment but not by the security
 * configuration.</p>
 */
@PackageScope
class SpringSecurityActiveCondition extends SpringBootCondition {

    @Override
    ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        ConditionMessage.Builder message = ConditionMessage.forCondition('Spring Security')
        def conf
        try {
            conf = SpringSecurityUtils.securityConfig
        }
        catch (RuntimeException e) {
            return ConditionOutcome.noMatch(message.because("is not active: the security configuration could not be read: ${e.message}".toString()))
        }
        if (!conf || !conf.active) {
            return ConditionOutcome.noMatch(message.because('is not active: the active setting of the security configuration is false'))
        }
        ConditionOutcome.match(message.because('is active'))
    }
}

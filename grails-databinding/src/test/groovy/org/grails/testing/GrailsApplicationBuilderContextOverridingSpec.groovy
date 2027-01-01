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
package org.grails.testing

import org.springframework.beans.factory.BeanCurrentlyInCreationException
import org.springframework.beans.factory.support.BeanDefinitionOverrideException
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.support.StaticMessageSource
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

/**
 * Verifies that the unit test application context built by {@link GrailsApplicationBuilder} defaults to
 * bean definition overriding being enabled (the historical Grails behavior) and circular references being
 * disallowed (as in a Grails application), while honoring the standard {@code spring.main.*} configuration
 * properties when they are set.
 */
@RestoreSystemProperties
class GrailsApplicationBuilderContextOverridingSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        context?.close()
    }

    void "bean definition overriding defaults to true and circular references to false"() {
        when:
        context = buildContext()

        then:
        DefaultListableBeanFactory beanFactory = (DefaultListableBeanFactory) context.beanFactory
        beanFactory.isAllowBeanDefinitionOverriding()
        !beanFactory.isAllowCircularReferences()
    }

    void "spring.main.allow-circular-references set to #value gives a context that allows circular references: #allowed"() {
        given:
        System.setProperty('spring.main.allow-circular-references', value)

        when:
        context = buildContext()

        then:
        DefaultListableBeanFactory beanFactory = (DefaultListableBeanFactory) context.beanFactory
        beanFactory.isAllowBeanDefinitionOverriding()
        beanFactory.isAllowCircularReferences() == allowed

        where:
        value   || allowed
        'true'  || true
        'false' || false
    }

    void "beans of the test that need each other while they are created cannot be created by default"() {
        when:
        buildContext(CIRCULAR_BEANS)

        then:
        Throwable e = thrown()
        causedByCycle(e)
    }

    void "beans of the test that need each other are created when spring.main.allow-circular-references is true"() {
        given:
        System.setProperty('spring.main.allow-circular-references', 'true')

        when:
        context = buildContext(CIRCULAR_BEANS)

        then:
        CircularFirst first = context.getBean('circularFirst', CircularFirst)
        CircularSecond second = context.getBean('circularSecond', CircularSecond)
        first.second.is(second)
        second.first.is(first)
    }

    void "with bean definition overriding disabled the context starts, as it registers no bean twice"() {
        given:
        System.setProperty('spring.main.allow-bean-definition-overriding', 'false')

        when:
        context = buildContext()

        then:
        context.active
        !((DefaultListableBeanFactory) context.beanFactory).isAllowBeanDefinitionOverriding()
    }

    void "disabling bean definition overriding is honored and the strict context rejects a bean the test defines twice"() {
        given: "bean definition overriding is disabled, and the test's doWithSpring defines a bean the context already has"
        System.setProperty('spring.main.allow-bean-definition-overriding', 'false')

        when:
        context = buildContext { ->
            messageSource(StaticMessageSource)
        }

        then: "the stricter bean factory rejects the duplicate registration, proving the setting was applied"
        thrown(BeanDefinitionOverrideException)
    }

    private static final Closure CIRCULAR_BEANS = { ->
        circularFirst(CircularFirst) {
            second = ref('circularSecond')
        }
        circularSecond(CircularSecond) {
            first = ref('circularFirst')
        }
    }

    private static boolean causedByCycle(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.cause) {
            if (cause instanceof BeanCurrentlyInCreationException) {
                return true
            }
        }
        return false
    }

    private static ConfigurableApplicationContext buildContext(Closure doWithSpring = null) {
        def builder = new GrailsApplicationBuilder(doWithSpring: doWithSpring).build()
        return (ConfigurableApplicationContext) builder.grailsApplication.mainContext
    }
}

class CircularFirst {
    CircularSecond second
}

class CircularSecond {
    CircularFirst first
}

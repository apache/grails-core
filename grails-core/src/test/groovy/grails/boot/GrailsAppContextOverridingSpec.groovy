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
package grails.boot

import grails.util.Environment
import grails.util.Holders
import org.springframework.beans.factory.BeanCreationException
import org.springframework.beans.factory.BeanCurrentlyInCreationException
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.WebApplicationType
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

/**
 * Verifies that bean definition overriding defaults to {@code true} (the historical Grails behavior) and
 * circular references to {@code false} (the Spring Boot default), and that both follow the standard
 * {@code spring.main.*} configuration properties.
 */
@RestoreSystemProperties
class GrailsAppContextOverridingSpec extends Specification {

    ConfigurableApplicationContext context

    void setup() {
        System.setProperty(Environment.KEY, Environment.TEST.getName())
    }

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
    }

    void "bean definition overriding defaults to true and circular references to false"() {
        when:
        context = runApplication([:])

        then:
        DefaultListableBeanFactory beanFactory = (DefaultListableBeanFactory) context.beanFactory
        beanFactory.isAllowBeanDefinitionOverriding()
        !beanFactory.isAllowCircularReferences()
    }

    void "overriding=#overriding and circular=#circular give a bean factory that allows overriding: #allowsOverriding and circular references: #allowsCircular"() {
        given:
        Map<String, Object> properties = [:]
        if (overriding != null) {
            properties['spring.main.allow-bean-definition-overriding'] = overriding
        }
        if (circular != null) {
            properties['spring.main.allow-circular-references'] = circular
        }

        when:
        context = runApplication(properties)

        then:
        DefaultListableBeanFactory beanFactory = (DefaultListableBeanFactory) context.beanFactory
        beanFactory.isAllowBeanDefinitionOverriding() == allowsOverriding
        beanFactory.isAllowCircularReferences() == allowsCircular

        where:
        overriding | circular || allowsOverriding | allowsCircular
        null       | null     || true             | false
        'false'    | null     || false            | false
        'true'     | null     || true             | false
        null       | 'true'   || true             | true
        null       | 'false'  || true             | false
        'false'    | 'true'   || false            | true
        'false'    | 'false'  || false            | false
    }

    void "beans that need each other while they are created stop the application from starting by default"() {
        when:
        runApplication([:], GrailsAppCircularTestConfig)

        then:
        BeanCreationException e = thrown()
        causedByCycle(e)
    }

    void "spring.main.allow-circular-references set to true lets beans that need each other start"() {
        when:
        context = runApplication(['spring.main.allow-circular-references': 'true'], GrailsAppCircularTestConfig)

        then:
        cycleWired(context)
    }

    void "setAllowCircularReferences(true) on the GrailsApp lets beans that need each other start"() {
        given:
        GrailsApp app = newApplication([:], GrailsAppCircularTestConfig)
        app.allowCircularReferences = true

        when:
        context = app.run()

        then:
        cycleWired(context)
    }

    void "spring.main.allow-circular-references wins over setAllowCircularReferences on the GrailsApp"() {
        given:
        GrailsApp app = newApplication(['spring.main.allow-circular-references': property], GrailsAppOverridingTestConfig)
        app.allowCircularReferences = programmatic

        when:
        context = app.run()

        then:
        ((DefaultListableBeanFactory) context.beanFactory).isAllowCircularReferences() == Boolean.parseBoolean(property)

        where:
        property | programmatic
        'false'  | true
        'true'   | false
    }

    void "allowCircularReferences(true) on a GrailsAppBuilder lets beans that need each other start"() {
        when:
        context = new GrailsAppBuilder(GrailsAppCircularTestConfig)
                .web(WebApplicationType.NONE)
                .allowCircularReferences(true)
                .run()

        then:
        cycleWired(context)
    }

    private static boolean causedByCycle(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.cause) {
            if (cause instanceof BeanCurrentlyInCreationException) {
                return true
            }
        }
        return false
    }

    private static boolean cycleWired(ConfigurableApplicationContext context) {
        GrailsAppCircularTestConfig.First first = context.getBean(GrailsAppCircularTestConfig.First)
        GrailsAppCircularTestConfig.Second second = context.getBean(GrailsAppCircularTestConfig.Second)
        return first.second.is(second) && second.first.is(first)
    }

    private static ConfigurableApplicationContext runApplication(Map<String, Object> properties,
                                                                 Class<?> source = GrailsAppOverridingTestConfig) {
        return newApplication(properties, source).run()
    }

    private static GrailsApp newApplication(Map<String, Object> properties, Class<?> source) {
        GrailsApp app = new GrailsApp(source)
        app.webApplicationType = WebApplicationType.NONE
        if (properties) {
            app.setDefaultProperties(properties)
        }
        return app
    }
}

@Configuration
class GrailsAppOverridingTestConfig {
}

@Configuration
class GrailsAppCircularTestConfig {

    @Bean
    First first() {
        new First()
    }

    @Bean
    Second second() {
        new Second()
    }

    static class First {

        @Autowired
        Second second
    }

    static class Second {

        @Autowired
        First first
    }
}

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
package grails.plugins;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.Conditional;

import org.grails.plugins.OnGrailsPluginCondition;

/**
 * Registers the annotated configuration class or bean only when the Grails plugin of the given name
 * is loaded and enabled, the same plugins whose {@code doWithSpring} and
 * {@link Plugin#beanRegistrar() beanRegistrar()} the plugin lifecycle applies.
 *
 * <p>It matches when the context holds the plugin manager of a Grails application, the plugin manager
 * has loaded a plugin of that name, and that plugin supports the current Grails environment and the
 * active profiles. It does not match for a plugin that is not on the class path, that is disabled,
 * that {@code grails.plugin.excludes} or {@code grails.plugin.includes} leaves out, that failed to
 * load, or whose {@code environments} leave out the current environment, and it does not match in a
 * context that has no plugin manager, such as a Spring Boot application that uses a Grails module
 * without being a Grails application.</p>
 *
 * <p>The auto-configuration a plugin's {@code beans} block compiles to is read whenever the plugin's
 * JAR file is on the class path. Annotating the plugin descriptor with this annotation, which moves
 * onto that auto-configuration with the descriptor's other conditions, registers the beans of the
 * block only when the plugin itself is loaded:</p>
 *
 * <pre>
 * &#64;AutoConfiguration
 * &#64;ConditionalOnGrailsPlugin('example')
 * class ExampleGrailsPlugin extends Plugin {
 *     def beans = {
 *         bean(ExampleService).conditionalOnMissingBeanName()
 *     }
 * }
 * </pre>
 *
 * <p>The plugin manager exists once the plugin lifecycle has registered the beans of the plugins,
 * before Spring Boot reads its auto-configurations, so the condition can be evaluated on an
 * auto-configuration, on a configuration class it imports and on their {@code @Bean} methods.</p>
 *
 * @since 10.0
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Documented
@Conditional(OnGrailsPluginCondition.class)
public @interface ConditionalOnGrailsPlugin {

    /**
     * The name of the plugin, as the plugin manager knows it: the plugin descriptor's class name
     * without its {@code GrailsPlugin} suffix and with its first letter in lower case, such as
     * {@code springSecurityUi} for {@code SpringSecurityUiGrailsPlugin}, or the same name with hyphens,
     * such as {@code spring-security-ui}.
     *
     * @return the name of the plugin
     */
    String value();

}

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
package grails.plugins.condition;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.Conditional;

import org.apache.grails.core.plugins.OnPluginCondition;

/**
 * {@link Conditional} that matches only when none of the specified Grails plugins or capabilities are active.
 *
 * <p>May be placed on a {@code grails.plugins.Plugin} class, a Spring Boot
 * {@code @AutoConfiguration}/{@code @Configuration} class, or an individual {@code @Bean} method.</p>
 *
 * @since 10.0
 * @see ConditionalOnPlugin
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Documented
@Conditional(OnPluginCondition.class)
public @interface ConditionalOnMissingPlugin {

    /**
     * Logical names of Grails plugins that must all be absent or inactive.
     *
     * @return plugin names that must not be active
     */
    String[] value() default {};

    /**
     * Logical capabilities that must not be provided by any active plugin.
     *
     * @return capability names that must not be provided
     */
    String[] capabilities() default {};
}

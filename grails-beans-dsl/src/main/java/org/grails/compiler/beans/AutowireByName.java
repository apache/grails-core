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
package org.grails.compiler.beans;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code @Bean} method whose bean has its properties autowired by name once it is
 * constructed - what the {@code beans} DSL's {@code .autowireByName()} qualifier compiles to.
 *
 * <p>The mark itself does nothing. {@link AutowireByNameRegistrar}, which the transformation
 * imports on every class carrying a marked method, gives the beans those methods declare
 * {@code AUTOWIRE_BY_NAME}, the mode Spring's {@code @Bean} no longer has an attribute for.</p>
 *
 * @since 9.0
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Documented
public @interface AutowireByName {

    /**
     * Concrete target types constructed by the bean method when the declared return type is an
     * interface or supertype, so ahead-of-time processing can register reflective setter hints on
     * the implementation type as well.
     *
     * @return concrete target types, or an empty array when the method's return type suffices
     */
    Class<?>[] targetTypes() default {};

    /**
     * Binary names of concrete target types constructed by the bean method, resolved individually
     * during ahead-of-time processing so an optional subtype absent from the runtime classpath does
     * not trigger {@link TypeNotPresentException} when reading {@link AutowireByName}.
     *
     * @return binary class names of concrete target types, or an empty array when none are recorded
     */
    String[] targetTypeNames() default {};
}

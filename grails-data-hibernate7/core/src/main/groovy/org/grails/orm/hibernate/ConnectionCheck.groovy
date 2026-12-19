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
package org.grails.orm.hibernate

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.grails.datastore.gorm.AbstractGormApi

/**
 * Runs the check of a {@code unique} constraint on the connection an API names. The method is package-private in
 * {@link AbstractGormApi}, so that a patch line adds no public or protected method; it is read once, and this class does
 * not load when it is missing, so a validation can never skip it.
 */
@CompileStatic
@PackageScope
final class ConnectionCheck {

    private static final Method IN_CONNECTION = AbstractGormApi.getDeclaredMethod('inConnection', Closure)

    static {
        IN_CONNECTION.accessible = true
    }

    private ConnectionCheck() {
    }

    static <T> T inConnection(AbstractGormApi<?> api, Closure<T> callable) {
        try {
            return (T) IN_CONNECTION.invoke(api, callable)
        } catch (InvocationTargetException e) {
            throw e.cause ?: e
        }
    }
}

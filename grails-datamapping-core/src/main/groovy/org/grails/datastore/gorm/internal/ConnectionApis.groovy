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
package org.grails.datastore.gorm.internal

import groovy.transform.CompileStatic

import org.grails.datastore.gorm.GormEnhancer
import org.grails.datastore.gorm.GormValidationApi

/**
 * The GORM API of a class on the connection a validation runs on, where the class has one there.
 *
 * <p>A session can hold a class that has no API under the name of its connection: the session of a tenant schema maps a
 * class of every connection that is not multi tenant, and GORM registers that class under the default connection only.
 * Such a class is validated as it is when no connection is stated.</p>
 *
 * @since 7.0.19
 */
@CompileStatic
final class ConnectionApis {

    private ConnectionApis() {
    }

    /**
     * @param instance the instance to validate
     * @return the validation API of the connection its validation runs on, or the one GORM resolves for its class
     */
    static GormValidationApi validationApiOf(Object instance) {
        Class type = instance.getClass()
        String connection = ValidationConnection.ofInstance(instance)
        if (connection != null) {
            try {
                return GormEnhancer.findValidationApi(type, connection)
            } catch (IllegalStateException ignored) {
                // the class has no API under that connection
            }
        }
        return GormEnhancer.findValidationApi(type)
    }

    /**
     * @param type the class a query is made for
     * @param connection the name of a connection
     * @return whether the class can be queried through the connection of that name
     */
    static boolean queries(Class type, String connection) {
        try {
            return GormEnhancer.findStaticApi(type, connection) != null
        } catch (IllegalStateException ignored) {
            return false
        }
    }
}

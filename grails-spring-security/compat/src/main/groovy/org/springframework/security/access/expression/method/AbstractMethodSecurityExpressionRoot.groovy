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
package org.springframework.security.access.expression.method

import groovy.transform.CompileStatic

import org.springframework.security.access.PermissionEvaluator
import org.springframework.security.core.Authentication

/**
 * The members every method security expression can use, before and after the invocation.
 *
 * SpEL looks these up reflectively, so this class and its subclasses are public: SpEL searches the whole type
 * hierarchy for an accessible declaration of each member of a type that is not.
 */
@CompileStatic
abstract class AbstractMethodSecurityExpressionRoot {

    final Authentication authentication
    final PermissionEvaluator permissionEvaluator

    protected AbstractMethodSecurityExpressionRoot(Authentication authentication, PermissionEvaluator permissionEvaluator) {
        this.authentication = authentication
        this.permissionEvaluator = permissionEvaluator
    }

    Object getRead() {
        MethodSecurityExpression.READ
    }

    Object getWrite() {
        MethodSecurityExpression.WRITE
    }

    Object getCreate() {
        MethodSecurityExpression.CREATE
    }

    Object getDelete() {
        MethodSecurityExpression.DELETE
    }

    Object getAdmin() {
        MethodSecurityExpression.ADMIN
    }

    boolean hasPermission(Object target, Object permission) {
        permissionEvaluator != null && authentication != null &&
                permissionEvaluator.hasPermission(authentication, target, permission)
    }

    boolean hasPermission(Object targetId, String targetType, Object permission) {
        permissionEvaluator != null && authentication != null &&
                permissionEvaluator.hasPermission(authentication, (Serializable) targetId, targetType, permission)
    }
}

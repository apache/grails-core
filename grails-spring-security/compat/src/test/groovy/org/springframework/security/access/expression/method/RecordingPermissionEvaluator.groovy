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

import org.springframework.security.access.PermissionEvaluator
import org.springframework.security.core.Authentication

/**
 * Grants the given permissions on every object and records what it is asked for.
 */
class RecordingPermissionEvaluator implements PermissionEvaluator {

    List<Object> granted = []
    Throwable failure

    /** Whether SpEL made the last call. */
    boolean calledBySpel

    private List<List<Object>> calls = []

    @Override
    boolean hasPermission(Authentication authentication, Object target, Object permission) {
        check([target, permission])
    }

    @Override
    boolean hasPermission(Authentication authentication, Serializable targetId, String targetType, Object permission) {
        check([targetId, targetType, permission])
    }

    List<List<Object>> takeCalls() {
        def taken = calls
        calls = []
        taken
    }

    private boolean check(List<Object> call) {
        calls << call
        calledBySpel = new Throwable().stackTrace.any { it.className.startsWith('org.springframework.expression.') }
        if (failure != null) {
            throw failure
        }
        call.last() in granted
    }
}

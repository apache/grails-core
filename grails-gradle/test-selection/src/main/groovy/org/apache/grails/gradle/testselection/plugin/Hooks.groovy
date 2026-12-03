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
package org.apache.grails.gradle.testselection.plugin

import java.util.function.Supplier

import groovy.transform.CompileStatic
import org.gradle.api.Action
import org.gradle.api.logging.Logger

/**
 * Runs the reporting hooks a build registered on {@link TestSelectionExtension}. Each hook gets its own copy of the
 * result, so it can neither change what was written nor what the next hook sees, and a hook that fails is logged as a
 * warning: reporting never fails the build.
 */
@CompileStatic
final class Hooks {

    private Hooks() {
    }

    static <T> void run(List<Action<? super T>> hooks, Supplier<T> copies, Logger logger, String name) {
        for (Action<? super T> hook : hooks) {
            try {
                hook.execute(copies.get())
            } catch (Exception e) {
                logger.warn("Test selection: a ${name} hook failed: ${e}", e)
            }
        }
    }
}

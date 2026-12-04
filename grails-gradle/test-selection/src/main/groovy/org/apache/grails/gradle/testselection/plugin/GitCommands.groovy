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

import groovy.transform.CompileStatic

/**
 * Runs git in the build's root directory, for {@link SelectionPlanner}.
 */
@CompileStatic
interface GitCommands {

    /**
     * Runs {@code git} with the arguments and returns its standard output.
     *
     * @throws IllegalStateException when git exits with a non-zero status
     */
    String run(List<String> args)

    /** Runs {@code git} with the arguments and tells whether it exited with status zero. */
    boolean succeeds(List<String> args)
}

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
package org.grails.plugins.databasemigration

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import groovy.transform.CompileStatic

/**
 * Called by the Groovy change logs of the tests as they are read, so a test can tell on which threads a change log
 * was read, and hold a reading until the test lets it go on.
 */
@CompileStatic
class ChangeLogReads {

    /** The threads a change log was read on, in the order it was read. */
    static final List<String> threads = Collections.synchronizedList([])

    /** Holds every reading until it is counted down, when it is set. */
    static volatile CountDownLatch hold

    static void read() {
        threads << Thread.currentThread().name
        hold?.await(30, TimeUnit.SECONDS)
    }

    static void reset() {
        threads.clear()
        hold = null
    }
}

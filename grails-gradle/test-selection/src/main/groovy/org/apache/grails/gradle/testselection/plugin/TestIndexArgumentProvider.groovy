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
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.process.CommandLineArgumentProvider

/**
 * Tells the test-index recorder in a test JVM where to write: one execution-data file per test class in
 * {@link #getIndexDirectory()}, an output of the test task, and every chunk it drains from the JaCoCo agent also to
 * {@link #getPassthroughFile()}, the task's own JaCoCo file, so that a coverage report built from it still sees
 * everything the tests ran.
 */
@CompileStatic
abstract class TestIndexArgumentProvider implements CommandLineArgumentProvider {

    /** The recorder's system property for the directory. */
    static final String DIRECTORY_PROPERTY = 'grails.test.index.dir'
    /** The recorder's system property for the passthrough file. */
    static final String PASSTHROUGH_PROPERTY = 'grails.test.index.passthrough'

    @OutputDirectory
    abstract DirectoryProperty getIndexDirectory()

    /** Already an output of the test task, through its JaCoCo extension. */
    @Internal
    abstract RegularFileProperty getPassthroughFile()

    @Override
    Iterable<String> asArguments() {
        List<String> args = ["-D${DIRECTORY_PROPERTY}=${indexDirectory.get().asFile.absolutePath}".toString()]
        if (passthroughFile.present) {
            args.add("-D${PASSTHROUGH_PROPERTY}=${passthroughFile.get().asFile.absolutePath}".toString())
        }
        args
    }
}

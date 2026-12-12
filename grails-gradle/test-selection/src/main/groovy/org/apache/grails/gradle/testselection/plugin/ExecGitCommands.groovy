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

import java.nio.charset.StandardCharsets

import groovy.transform.CompileStatic
import org.gradle.process.ExecOperations
import org.gradle.process.ExecResult
import org.gradle.process.ExecSpec

/**
 * {@link GitCommands} through Gradle's {@link ExecOperations}, for use inside a task action.
 */
@CompileStatic
class ExecGitCommands implements GitCommands {

    private final ExecOperations execOperations
    private final File workingDir

    ExecGitCommands(ExecOperations execOperations, File workingDir) {
        this.execOperations = execOperations
        this.workingDir = workingDir
    }

    @Override
    String run(List<String> args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream()
        ByteArrayOutputStream err = new ByteArrayOutputStream()
        int exit = exec(args, out, err)
        if (exit != 0) {
            throw new IllegalStateException("git ${args.join(' ')} failed with exit value ${exit}: ${err.toString(StandardCharsets.UTF_8.name()).trim()}")
        }
        out.toString(StandardCharsets.UTF_8.name())
    }

    @Override
    boolean succeeds(List<String> args) {
        exec(args, new ByteArrayOutputStream(), new ByteArrayOutputStream()) == 0
    }

    private int exec(List<String> args, OutputStream out, OutputStream err) {
        ExecResult result = execOperations.exec { ExecSpec spec ->
            spec.commandLine(['git'] + args)
            spec.workingDir = workingDir
            spec.standardOutput = out
            spec.errorOutput = err
            spec.ignoreExitValue = true
        }
        result.exitValue
    }
}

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
package org.apache.grails.core.cli

import groovy.transform.CompileStatic

import org.springframework.context.ConfigurableApplicationContext

import org.apache.grails.gradle.model.cli.ToolDescriptor

/**
 * The name Grails 8 and 9 had for {@link ApplicationTool}: a class that implements it is an
 * {@link ApplicationTool} and runs as before.
 *
 * <p>The members are those the trait had in Grails 8 and 9, and they stay here although
 * {@link ApplicationTool} and {@link GrailsTool} have the same: a class that was compiled with
 * Grails 8 or 9, as the commands in the jar of a plugin are, calls them in this trait. They also do
 * what they did then: the name a class has by {@link #getName()} is the one Grails 8 and 9 gave it.</p>
 *
 * @since 3.0
 * @deprecated implement {@link ApplicationTool}; nothing else changes, except the name of a class
 * that ends with {@code Tool} and does not name itself: {@code ExportTool} is {@code export-tool} as a
 * command and {@code export} as a tool, so return {@code 'export-tool'} from {@code getName()} to keep it
 */
@Deprecated
@CompileStatic
trait ApplicationCommand implements ApplicationTool {

    /** The context of the running application. */
    ConfigurableApplicationContext applicationContext

    /**
     * The name of the command as it is typed, which its class name gives as it did in Grails 8 and 9:
     * the class name without {@code Command} at its end, in words joined by hyphens.
     * {@code UrlMappingsReportCommand} is {@code url-mappings-report}, and {@code ExportTool} is
     * {@code export-tool}: unlike the name of a {@link GrailsTool}, the ending {@code Tool} stays.
     *
     * @return the name of the command
     */
    @Override
    String getName() {
        ToolDescriptor.commandConventionName(getClass().name)
    }

    /**
     * The description of the command. By default this is the name of the command.
     *
     * @return the description of the command
     */
    @Override
    String getDescription() {
        name
    }

    /**
     * Runs the command.
     *
     * @param executionContext the command line the command was started with, and the directories of the project
     * @return {@code true} if the command was successful; {@code false} otherwise
     */
    abstract boolean handle(ExecutionContext executionContext)

}

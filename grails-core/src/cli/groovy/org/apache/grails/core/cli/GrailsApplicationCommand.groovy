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

import org.apache.grails.core.cli.io.FileSystemInteraction
import org.apache.grails.core.cli.io.FileSystemInteractionImpl
import org.apache.grails.core.cli.template.TemplateRenderer
import org.apache.grails.core.cli.template.TemplateRendererImpl
import org.apache.grails.gradle.model.cli.ToolDescriptor

/**
 * The name Grails 8 and 9 had for an {@link ApplicationTool} with {@link ToolSupport}: a class that
 * implements it is both and runs as before.
 *
 * <p>The members are those the trait had in Grails 8 and 9, and they stay here although
 * {@link ToolSupport} has the same: a class that was compiled with Grails 8 or 9, as the commands
 * in the jar of a plugin are, calls them in this trait. Its name is the one
 * {@link ApplicationCommand#getName()} gives, as in Grails 8 and 9.</p>
 *
 * @since 3.0
 * @deprecated implement {@link ApplicationTool} and {@link ToolSupport}; nothing else changes, except
 * the name of a class that ends with {@code Tool} and does not name itself (see {@link ApplicationCommand})
 */
@Deprecated
trait GrailsApplicationCommand implements ApplicationCommand, ToolSupport {

    @Delegate TemplateRenderer templateRenderer
    @Delegate FileSystemInteraction fileSystemInteraction
    ExecutionContext executionContext

    /**
     * The name of the command, as {@link ApplicationCommand#getName()} gives it, as Grails 8 and 9 did:
     * {@link ToolSupport} comes after {@link ApplicationCommand} in what this trait implements, and would
     * otherwise give the name of a {@link GrailsTool}, which loses {@code Tool} too.
     *
     * @return the name of the command
     */
    @Override
    String getName() {
        ToolDescriptor.commandConventionName(getClass().name)
    }

    boolean handle(ExecutionContext executionContext) {
        this.executionContext = executionContext
        this.templateRenderer = new TemplateRendererImpl(executionContext.baseDir)
        this.fileSystemInteraction = new FileSystemInteractionImpl(executionContext.baseDir)
        handle()
    }

    List<String> getArgs() {
        executionContext.commandLine.remainingArgs
    }

    abstract boolean handle()
}

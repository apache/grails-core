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
package org.grails.gradle.plugin.commands

import groovy.transform.CompileStatic

import org.gradle.api.tasks.JavaExec
import org.gradle.work.DisableCachingByDefault

import javax.inject.Inject

/**
 *
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@CompileStatic
@DisableCachingByDefault(because = 'Application command tasks produce no cacheable output')
abstract class ApplicationContextCommandTask extends JavaExec {

    @Inject
    ApplicationContextCommandTask() {
        mainClass.set('grails.ui.command.GrailsApplicationContextCommandRunner')
        dependsOn('classes', 'findMainClass')
        // Read through a provider too, only so that the configuration cache is not reused when a grails. property is
        // added. The values come from System.properties, because the provider keeps only text values.
        project.providers.systemPropertiesPrefixedBy('grails.').get()
        systemProperties(System.properties.findAll { it.key.toString().startsWith('grails.') } as Map<String, Object>)
    }

    void setCommand(String commandName) {
        args(commandName)
    }
}

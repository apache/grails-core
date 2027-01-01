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
package grails.doc.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.workers.WorkParameters

/**
 * Parameters handed to {@link PublishGuideWorkAction} in the forked guide process.
 */
interface PublishGuideWorkParameters extends WorkParameters {

    Property<String> getLanguage()

    Property<String> getSourceRepo()

    Property<Boolean> getAsciidoc()

    MapProperty<String, Object> getProperties()

    MapProperty<String, File> getPropertiesWithFilePaths()

    ConfigurableFileCollection getPropertiesFiles()

    DirectoryProperty getSourceDir()

    DirectoryProperty getResourcesDir()

    DirectoryProperty getTemplateDir()

    DirectoryProperty getTargetDir()

    /**
     * Fully qualified names of extra Radeox macros to register, instantiated in the worker.
     * Macro instances themselves cannot be handed to another process.
     */
    ListProperty<String> getMacroClassNames()

    /** Whether Ant's own INFO messages are printed. */
    Property<Boolean> getVerboseAnt()
}

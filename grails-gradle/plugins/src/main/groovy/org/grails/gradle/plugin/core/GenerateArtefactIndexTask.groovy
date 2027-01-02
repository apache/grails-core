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
package org.grails.gradle.plugin.core

import groovy.transform.CompileStatic
import groovyjarjarasm.asm.AnnotationVisitor
import groovyjarjarasm.asm.ClassReader
import groovyjarjarasm.asm.ClassVisitor
import groovyjarjarasm.asm.Opcodes

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Records the application classes a default Grails scan can find, before filtering by the
 * application's runtime package names. Reads bytecode without loading application classes.
 */
@CompileStatic
@CacheableTask
abstract class GenerateArtefactIndexTask extends DefaultTask {

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract ConfigurableFileCollection getClassesDirs()

    @OutputFile
    abstract RegularFileProperty getIndexFile()

    @TaskAction
    void generate() {
        Set<String> names = new TreeSet<>()
        for (File file in classesDirs.asFileTree.files) {
            String name = file.name
            if (!name.endsWith('.class') || name.contains('$') || name.startsWith('gsp_') || name.endsWith('_gson.class')) {
                continue
            }
            ClassReader reader = new ClassReader(file.bytes)
            ArtefactVisitor visitor = new ArtefactVisitor()
            reader.accept(visitor, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
            if (visitor.artefact) {
                names.add(reader.className.replace('/', '.'))
            }
        }
        indexFile.get().asFile.withWriter('UTF-8') { Writer writer ->
            writer.write("grails-artefacts-v1 ${names.size()}\n")
            for (String name in names) {
                writer.write(name)
                writer.write('\n')
            }
        }
    }

    private static final class ArtefactVisitor extends ClassVisitor {
        boolean artefact

        ArtefactVisitor() {
            super(Opcodes.ASM9)
        }

        @Override
        AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (visible && descriptor.startsWith('Lgrails/')) {
                artefact = true
            }
            return null
        }
    }
}

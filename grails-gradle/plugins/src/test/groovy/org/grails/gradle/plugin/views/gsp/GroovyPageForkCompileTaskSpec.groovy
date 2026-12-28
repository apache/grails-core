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
package org.grails.gradle.plugin.views.gsp

import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import groovyjarjarasm.asm.ClassWriter
import groovyjarjarasm.asm.Opcodes
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

/**
 * Covers the inputs a page compilation the build registers itself is fingerprinted by.
 *
 * @since 9.0
 */
class GroovyPageForkCompileTaskSpec extends Specification {

    @TempDir
    File tempDir

    void 'a task without a classpath has no libraries, and no order of them, to compare'() {
        given:
            Project project = ProjectBuilder.builder().build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            task.projectClasses.from(project.file('classes'))

        when: 'the classpath is cleared, as AbstractCompile allows'
            task.classpath = null

        then:
            task.classpathLayout == []
            task.libraryGaps == []
            task.projectLibraryFiles == []
    }

    void 'large resources in project libraries and archives are streamed into digests accurately'() {
        given:
            Project project = ProjectBuilder.builder().withProjectDir(tempDir).build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            File dirLib = new File(tempDir, 'dir-lib')
            File resource = new File(dirLib, 'data/large.dat')
            resource.parentFile.mkdirs()
            byte[] payload = new byte[32768]
            Arrays.fill(payload, (byte) 'a')
            resource.bytes = payload

            File jarLib = new File(tempDir, 'jar-lib.jar')
            writeZip(jarLib, ['data/large.dat': payload, 'example/Model.class': 'v1'.getBytes(StandardCharsets.UTF_8)])

            task.projectLibraries.from(dirLib, jarLib)
            task.classpath = project.files(dirLib, jarLib)
            List<String> before = task.projectLibraryFiles

        when: 'a byte past the first buffer chunk changes in both the directory resource and the archive entry'
            byte[] updated = payload.clone()
            updated[20000] = (byte) 'b'
            resource.bytes = updated
            writeZip(jarLib, ['data/large.dat': updated, 'example/Model.class': 'v1'.getBytes(StandardCharsets.UTF_8)])
            List<String> after = task.projectLibraryFiles

        then: 'both entry digests change'
            before.size() == 2
            after.size() == 2
            after[0] != before[0]
            after[1] != before[1]
    }

    void 'a CharsetProvider registration triggers content digests for class files in project libraries'() {
        given:
            Project project = ProjectBuilder.builder().withProjectDir(tempDir).build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            File providerJar = new File(tempDir, 'provider.jar')
            File siblingJar = new File(tempDir, 'sibling.jar')
            writeZip(providerJar, [
                    'META-INF/services/java.nio.charset.spi.CharsetProvider': 'demo.CustomCharsetProvider'.getBytes(StandardCharsets.UTF_8),
                    'demo/CustomCharsetProvider.class': 'body-v1'.getBytes(StandardCharsets.UTF_8)
            ])
            writeZip(siblingJar, [
                    'example/Helper.class': 'helper-v1'.getBytes(StandardCharsets.UTF_8)
            ])
            task.projectLibraries.from(providerJar, siblingJar)
            task.classpath = project.files(providerJar, siblingJar)
            List<String> before = task.projectLibraryFiles

        when: 'only class bytes change in the sibling library'
            writeZip(siblingJar, [
                    'example/Helper.class': 'helper-v2'.getBytes(StandardCharsets.UTF_8)
            ])
            List<String> after = task.projectLibraryFiles

        then: 'the sibling library digest changes'
            after[0] == before[0]
            after[1] != before[1]
    }

    void 'an encoding that cannot be decoded in the Gradle process falls back to content digests'() {
        given:
            Project project = ProjectBuilder.builder().withProjectDir(tempDir).build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            File viewsDir = new File(tempDir, 'grails-app/views')
            File page = new File(viewsDir, 'index.gsp')
            page.parentFile.mkdirs()
            page.text = 'hello'
            task.source = viewsDir
            task.compileOptions.encoding.set('X-UNSUPPORTED-CUSTOM-CHARSET')

            File libJar = new File(tempDir, 'lib.jar')
            writeZip(libJar, ['example/Helper.class': 'helper-v1'.getBytes(StandardCharsets.UTF_8)])
            task.projectLibraries.from(libJar)
            task.classpath = project.files(libJar)
            List<String> before = task.projectLibraryFiles

        when: 'only class bytes change in the project library'
            writeZip(libJar, ['example/Helper.class': 'helper-v2'.getBytes(StandardCharsets.UTF_8)])
            List<String> after = task.projectLibraryFiles

        then: 'the library digest changes conservatively'
            after[0] != before[0]
    }

    void 'a multi-release JAR service registration triggers content digests for sibling libraries'() {
        given:
            Project project = ProjectBuilder.builder().withProjectDir(tempDir).build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            File mrJar = new File(tempDir, 'mr-transform.jar')
            File siblingJar = new File(tempDir, 'sibling.jar')
            writeZip(mrJar, [
                    'META-INF/versions/21/META-INF/services/org.codehaus.groovy.transform.ASTTransformation': 'demo.Transform'.getBytes(StandardCharsets.UTF_8),
                    'demo/Transform.class': 'v1'.getBytes(StandardCharsets.UTF_8)
            ])
            writeZip(siblingJar, [
                    'example/Helper.class': 'helper-v1'.getBytes(StandardCharsets.UTF_8)
            ])
            task.projectLibraries.from(mrJar, siblingJar)
            task.classpath = project.files(mrJar, siblingJar)
            List<String> before = task.projectLibraryFiles

        when: 'only class bytes change in the sibling library'
            writeZip(siblingJar, [
                    'example/Helper.class': 'helper-v2'.getBytes(StandardCharsets.UTF_8)
            ])
            List<String> after = task.projectLibraryFiles

        then: 'the sibling library digest changes'
            after[0] == before[0]
            after[1] != before[1]
    }

    void 'a private field constant value of 0 is distinguished from no constant value'() {
        given:
            Project project = ProjectBuilder.builder().withProjectDir(tempDir).build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            File libJar = new File(tempDir, 'constants.jar')
            writeZip(libJar, ['demo/Holder.class': classWithPrivateIntField(0)])
            task.projectLibraries.from(libJar)
            task.classpath = project.files(libJar)
            List<String> withZero = task.projectLibraryFiles

        when: 'the constant value is removed while keeping the field descriptor identical'
            writeZip(libJar, ['demo/Holder.class': classWithPrivateIntField(null)])
            List<String> withNull = task.projectLibraryFiles

        then: 'the library digest changes'
            withNull[0] != withZero[0]
    }

    void 'pages referencing ASTTest trigger content digests while substring identifiers do not'() {
        given:
            Project project = ProjectBuilder.builder().withProjectDir(tempDir).build()
            project.pluginManager.apply('groovy')
            GroovyPageForkCompileTask task = project.tasks.register('compilePages', GroovyPageForkCompileTask).get()
            File viewsDir = new File(tempDir, 'grails-app/views')
            File page = new File(viewsDir, 'index.gsp')
            page.parentFile.mkdirs()
            page.text = '<p>Allowed file extensions</p><% def myASTTestHelper = "ok" %>${myASTTestHelper} ${params.ASTTest}'
            task.source = viewsDir

            File libJar = new File(tempDir, 'lib.jar')
            writeZip(libJar, ['example/Helper.class': classWithMethodBody('v1')])
            task.projectLibraries.from(libJar)
            task.classpath = project.files(libJar)
            List<String> substringBefore = task.projectLibraryFiles

        when: 'only class bytes change while the marker words are ordinary text or runtime identifiers'
            writeZip(libJar, ['example/Helper.class': classWithMethodBody('v2')])
            List<String> substringAfter = task.projectLibraryFiles

        then: 'ABI-only comparison is preserved'
            substringAfter[0] == substringBefore[0]

        when: 'the page imports ASTTest with an alias and class bytes change again'
            page.text = '<%@ page import="groovy.transform.ASTTest as Check" %>'
            List<String> astTestBefore = task.projectLibraryFiles
            writeZip(libJar, ['example/Helper.class': classWithMethodBody('v3')])
            List<String> astTestAfter = task.projectLibraryFiles

        then: 'the library digest changes'
            astTestAfter[0] != astTestBefore[0]
    }

    private static byte[] classWithMethodBody(String constant) {
        ClassWriter writer = new ClassWriter(0)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, 'example/Helper', null, 'java/lang/Object', null)
        def mv = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, 'value', '()Ljava/lang/String;', null, null)
        mv.visitCode()
        mv.visitLdcInsn(constant)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(1, 0)
        mv.visitEnd()
        writer.visitEnd()
        writer.toByteArray()
    }

    private static byte[] classWithPrivateIntField(Integer constantValue) {
        ClassWriter writer = new ClassWriter(0)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, 'demo/Holder', null, 'java/lang/Object', null)
        writer.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, 'COUNT', 'I', null, constantValue).visitEnd()
        writer.visitEnd()
        writer.toByteArray()
    }

    private static void writeZip(File target, Map<String, byte[]> entries) {
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(target))) {
            entries.each { String name, byte[] bytes ->
                out.putNextEntry(new ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }
}

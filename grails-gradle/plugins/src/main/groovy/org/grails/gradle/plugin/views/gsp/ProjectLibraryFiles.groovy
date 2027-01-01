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
import java.security.MessageDigest
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import groovyjarjarasm.asm.AnnotationVisitor
import groovyjarjarasm.asm.ClassReader
import groovyjarjarasm.asm.ClassVisitor
import groovyjarjarasm.asm.FieldVisitor
import groovyjarjarasm.asm.MethodVisitor
import groovyjarjarasm.asm.Opcodes
import groovyjarjarasm.asm.Type
import groovyjarjarasm.asm.TypePath

/**
 * Reads the libraries other projects of the build supply for what their ABI leaves out of a page
 * compilation: the files other than classes, and, where code of a library can run while the pages are
 * compiled, the classes by content.
 *
 * @since 9.0
 */
@CompileStatic
@PackageScope
class ProjectLibraryFiles {

    /** Registers the global AST transformations of a library, which run on every page. */
    private static final String TRANSFORMATION_REGISTRATION = 'META-INF/services/org.codehaus.groovy.transform.ASTTransformation'

    /** Registers custom charsets, which run while the page compiler decodes pages. */
    private static final String CHARSET_PROVIDER_REGISTRATION = 'META-INF/services/java.nio.charset.spi.CharsetProvider'

    /** Buffer size used when streaming files and archive entries into digests. */
    private static final int STREAM_BUFFER_SIZE = 8192

    /** Registers Groovy extension modules, which can declare a {@code moduleFactory} that runs while pages compile. */
    private static final Set<String> EXTENSION_MODULE_DESCRIPTORS = [
            'META-INF/groovy/org.codehaus.groovy.runtime.ExtensionModule',
            'META-INF/services/org.codehaus.groovy.runtime.ExtensionModule'
    ] as Set<String>

    /** Prefix for multi-release JAR entries. */
    private static final String MULTI_RELEASE_PREFIX = 'META-INF/versions/'

    /** Standard Groovy script extensions that can be loaded as type-checking extensions. */
    private static final List<String> GROOVY_SCRIPT_EXTENSIONS = ['.groovy', '.gvy', '.gy', '.gsh']

    /** Archive extensions that Gradle's {@code @CompileClasspath} normalizer fingerprints by ABI. */
    private static final Set<String> ABI_ARCHIVE_EXTENSIONS = [
            'zip', 'jar', 'war', 'rar', 'ear', 'apk', 'aar', 'klib'
    ] as Set<String>

    /**
     * What a class that can run while a page is compiled names among its constants: the syntax tree it
     * works on, the annotation that marks a transformation or the one that applies it, the Grails
     * injectors, a Groovy annotation collector, or a type checking extension. Trait injectors and
     * artefact handlers are not among them: a page is compiled from a source that is no file of a
     * Grails project, which neither is applied to.
     */
    private static final List<String> COMPILE_TIME_TYPES = [
            'org/codehaus/groovy/ast/',
            'org/codehaus/groovy/transform/GroovyASTTransformation',
            'grails/compiler/ast/',
            'groovy/transform/AnnotationCollector',
            'TypeCheckingExtension'
    ]

    /** Directories of an artifact that are only read when a page is rendered. */
    private static final List<String> RENDERED_DIRECTORIES = ['META-INF/assets/', 'META-INF/static/']

    /** The ends of the names of the files a compiled page is made of, its class apart. */
    private static final List<String> COMPILED_PAGE_FILES = ['_html.data', '_linenumbers.data']

    /** The index of an artifact's compiled pages: an application's, or one of a plugin beside its descriptor. */
    private static final Pattern COMPILED_PAGE_INDEX = Pattern.compile('gsp/views\\.properties|META-INF/grails/plugins/[^/]+/views\\.properties')

    private ProjectLibraryFiles() {
    }

    /**
     * A digest for each library, in order, of the files of it a page compilation can read. Every file
     * of every library where {@code codeRuns}, or where any of them or {@code projectClasses} has code
     * that can run while a page is compiled, since that code can call the others; otherwise those that
     * are neither classes, which the pages are compiled against by their ABI, nor only read when a page
     * is rendered, together with the paths of its classes so moving a class across an external library
     * changes its entry's digest.
     */
    static List<String> digests(Collection<File> libraries, Collection<File> projectClasses,
                                String compilerName, boolean codeRuns) {
        if (libraries.isEmpty()) {
            return []
        }
        String compilerClassPath = compilerName ? "${compilerName.replace('.', '/')}.class".toString() : null
        boolean all = codeRuns ||
                libraries.any { File library -> hasCompileTimeCode(library, compilerClassPath) } ||
                projectClasses.any { File classesDir -> hasCompileTimeCode(classesDir, compilerClassPath) }
        libraries.collect { File library -> digestOf(library, all) }
    }

    private static boolean hasCompileTimeCode(File library, String compilerClassPath) {
        boolean found = false
        eachFile(library) { String path, Closure<InputStream> content ->
            if (found) {
                return
            }
            String logicalPath = stripMultiReleasePrefix(path)
            if (logicalPath == TRANSFORMATION_REGISTRATION ||
                    logicalPath == CHARSET_PROVIDER_REGISTRATION ||
                    (compilerClassPath != null && logicalPath == compilerClassPath) ||
                    isGroovyScript(logicalPath)) {
                found = true
            }
            else if (EXTENSION_MODULE_DESCRIPTORS.contains(logicalPath)) {
                found = declaresModuleFactory(content)
            }
            else if (path.endsWith('.class')) {
                // a class file keeps the names it refers to in a form that reads as ASCII
                String constants
                try (InputStream input = content.call()) {
                    constants = new String(input.readAllBytes(), StandardCharsets.ISO_8859_1)
                }
                found = COMPILE_TIME_TYPES.any { String type -> constants.contains(type) }
            }
        }
        found
    }

    private static String stripMultiReleasePrefix(String path) {
        if (path.startsWith(MULTI_RELEASE_PREFIX)) {
            int slash = path.indexOf('/', MULTI_RELEASE_PREFIX.length())
            if (slash > MULTI_RELEASE_PREFIX.length()) {
                return path.substring(slash + 1)
            }
        }
        path
    }

    private static boolean isGroovyScript(String path) {
        GROOVY_SCRIPT_EXTENSIONS.any { String ext -> path.endsWith(ext) }
    }

    private static boolean declaresModuleFactory(Closure<InputStream> content) {
        Properties properties = new Properties()
        try (InputStream input = content.call()) {
            properties.load(input)
        }
        catch (IOException | IllegalArgumentException ignored) {
            return true
        }
        String factory = properties.getProperty('moduleFactory')
        factory != null && !factory.trim().isEmpty()
    }

    private static boolean isAbiArchive(File library) {
        String name = library.name
        int dot = name.lastIndexOf('.')
        dot >= 0 && ABI_ARCHIVE_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT))
    }

    private static String digestOf(File library, boolean all) {
        boolean includeAll = all || (library.isFile() && !isAbiArchive(library))
        MessageDigest digest = MessageDigest.getInstance('SHA-256')
        byte[] buffer = new byte[STREAM_BUFFER_SIZE]
        eachFile(library) { String path, Closure<InputStream> content ->
            if (includeAll || isReadByCompilation(path)) {
                updateStreamDigest(digest, path, content, buffer)
            }
            else if (path.endsWith('.class')) {
                // keep class membership per entry so moving a class across an external library invalidates the task,
                // and include Groovy-visible declarations omitted by Gradle's Java ABI extractor (private fields and
                // member signatures of private nested classes)
                digest.update("class\n${path}\n".toString().getBytes(StandardCharsets.UTF_8))
                updateClassMetadata(digest, path, content, buffer)
            }
        }
        digest.digest().encodeHex().toString()
    }

    private static void updateStreamDigest(MessageDigest digest, String path,
                                           Closure<InputStream> content, byte[] buffer) {
        MessageDigest entryDigest = MessageDigest.getInstance('SHA-256')
        long length = 0L
        try (InputStream input = content.call()) {
            int read
            while ((read = input.read(buffer)) != -1) {
                entryDigest.update(buffer, 0, read)
                length += read
            }
        }
        // the length and per-entry digest keep one entry's content from reading as the next one's name
        digest.update("file\n${path}\n${length}\n".toString().getBytes(StandardCharsets.UTF_8))
        digest.update(entryDigest.digest())
    }

    private static void updateClassMetadata(MessageDigest digest, String path,
                                            Closure<InputStream> content, byte[] buffer) {
        String className = null
        String classHeader = null
        boolean privateClass = false
        List<String> classAnnotations = []
        List<String> privateFields = []
        List<String> nonPrivateFields = []
        List<String> methods = []
        try (InputStream input = content.call()) {
            new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                    className = name
                    if ((access & Opcodes.ACC_PRIVATE) != 0) {
                        privateClass = true
                    }
                    String ifaces = interfaces != null ? interfaces.join(',') : ''
                    classHeader = "${access}:${name}:${signature ?: ''}:${superName ?: ''}:${ifaces}".toString()
                }

                @Override
                AnnotationVisitor visitAnnotation(String annDescriptor, boolean visible) {
                    StringBuilder sb = new StringBuilder("ann:${visible}:${annDescriptor}(")
                    annotationRecorder(sb, ')', { classAnnotations.add(sb.toString()) })
                }

                @Override
                AnnotationVisitor visitTypeAnnotation(int typeRef, TypePath typePath, String annDescriptor, boolean visible) {
                    StringBuilder sb = new StringBuilder("tann:${typeRef}:${typePath ?: ''}:${visible}:${annDescriptor}(")
                    annotationRecorder(sb, ')', { classAnnotations.add(sb.toString()) })
                }

                @Override
                void visitInnerClass(String name, String outerName, String innerName, int access) {
                    if (name == className && (access & Opcodes.ACC_PRIVATE) != 0) {
                        privateClass = true
                    }
                }

                @Override
                FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                    if ((access & Opcodes.ACC_SYNTHETIC) != 0) {
                        return null
                    }
                    String constantValue = value != null ? "${value.getClass().name}:${value}" : ''
                    String header = "${access}:${name}:${descriptor}:${signature ?: ''}:${constantValue}".toString()
                    List<String> annotations = []
                    List<String> targetList = (access & Opcodes.ACC_PRIVATE) != 0 ? privateFields : nonPrivateFields
                    new FieldVisitor(Opcodes.ASM9) {
                        @Override
                        AnnotationVisitor visitAnnotation(String annDescriptor, boolean visible) {
                            StringBuilder sb = new StringBuilder("ann:${visible}:${annDescriptor}(")
                            annotationRecorder(sb, ')', { annotations.add(sb.toString()) })
                        }

                        @Override
                        AnnotationVisitor visitTypeAnnotation(int typeRef, TypePath typePath, String annDescriptor, boolean visible) {
                            StringBuilder sb = new StringBuilder("tann:${typeRef}:${typePath ?: ''}:${visible}:${annDescriptor}(")
                            annotationRecorder(sb, ')', { annotations.add(sb.toString()) })
                        }

                        @Override
                        void visitEnd() {
                            annotations.sort()
                            targetList.add(annotations.isEmpty() ? header : "${header}|${annotations.join('|')}".toString())
                        }
                    }
                }

                @Override
                MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    if ((access & Opcodes.ACC_SYNTHETIC) != 0) {
                        return null
                    }
                    String ex = exceptions != null ? exceptions.join(',') : ''
                    String header = "${access}:${name}:${descriptor}:${signature ?: ''}:${ex}".toString()
                    List<String> annotations = []
                    List<String> parameters = []
                    new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        void visitParameter(String paramName, int paramAccess) {
                            parameters.add("${paramAccess}:${paramName ?: ''}".toString())
                        }

                        @Override
                        AnnotationVisitor visitAnnotationDefault() {
                            StringBuilder sb = new StringBuilder('default(')
                            annotationRecorder(sb, ')', { annotations.add(sb.toString()) })
                        }

                        @Override
                        AnnotationVisitor visitAnnotation(String annDescriptor, boolean visible) {
                            StringBuilder sb = new StringBuilder("ann:${visible}:${annDescriptor}(")
                            annotationRecorder(sb, ')', { annotations.add(sb.toString()) })
                        }

                        @Override
                        AnnotationVisitor visitTypeAnnotation(int typeRef, TypePath typePath, String annDescriptor, boolean visible) {
                            StringBuilder sb = new StringBuilder("tann:${typeRef}:${typePath ?: ''}:${visible}:${annDescriptor}(")
                            annotationRecorder(sb, ')', { annotations.add(sb.toString()) })
                        }

                        @Override
                        void visitAnnotableParameterCount(int parameterCount, boolean visible) {
                            annotations.add("param-count:${visible}:${parameterCount}".toString())
                        }

                        @Override
                        AnnotationVisitor visitParameterAnnotation(int parameter, String annDescriptor, boolean visible) {
                            StringBuilder sb = new StringBuilder("pann:${parameter}:${visible}:${annDescriptor}(")
                            annotationRecorder(sb, ')', { annotations.add(sb.toString()) })
                        }

                        @Override
                        void visitEnd() {
                            annotations.sort()
                            StringBuilder entry = new StringBuilder(header)
                            if (!parameters.isEmpty()) {
                                entry.append('|params=').append(parameters.join(','))
                            }
                            if (!annotations.isEmpty()) {
                                entry.append('|').append(annotations.join('|'))
                            }
                            methods.add(entry.toString())
                        }
                    }
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        }
        catch (IOException | RuntimeException ignored) {
            updateStreamDigest(digest, path, content, buffer)
            return
        }
        privateFields.sort()
        for (String field : privateFields) {
            digest.update("field\n${field}\n".toString().getBytes(StandardCharsets.UTF_8))
        }
        if (privateClass) {
            if (classHeader != null) {
                digest.update("private-class\n${classHeader}\n".toString().getBytes(StandardCharsets.UTF_8))
            }
            classAnnotations.sort()
            for (String annotation : classAnnotations) {
                digest.update("private-class-annotation\n${annotation}\n".toString().getBytes(StandardCharsets.UTF_8))
            }
            nonPrivateFields.sort()
            for (String field : nonPrivateFields) {
                digest.update("private-class-field\n${field}\n".toString().getBytes(StandardCharsets.UTF_8))
            }
            methods.sort()
            for (String method : methods) {
                digest.update("private-class-method\n${method}\n".toString().getBytes(StandardCharsets.UTF_8))
            }
        }
    }

    private static AnnotationVisitor annotationRecorder(StringBuilder sb, String closing, Runnable onEnd) {
        new AnnotationVisitor(Opcodes.ASM9) {
            @Override
            void visit(String name, Object value) {
                sb.append('v:')
                appendToken(sb, name)
                appendValue(sb, value)
            }

            @Override
            void visitEnum(String name, String descriptor, String value) {
                sb.append('e:')
                appendToken(sb, name)
                appendToken(sb, descriptor)
                appendToken(sb, value)
            }

            @Override
            AnnotationVisitor visitAnnotation(String name, String descriptor) {
                sb.append('a:')
                appendToken(sb, name)
                appendToken(sb, descriptor)
                sb.append('{')
                annotationRecorder(sb, '}', null)
            }

            @Override
            AnnotationVisitor visitArray(String name) {
                sb.append('r:')
                appendToken(sb, name)
                sb.append('[')
                annotationRecorder(sb, ']', null)
            }

            @Override
            void visitEnd() {
                sb.append(closing)
                onEnd?.run()
            }
        }
    }

    private static void appendToken(StringBuilder sb, String token) {
        if (token == null) {
            sb.append('-;')
        }
        else {
            sb.append(token.length()).append(':').append(token).append(';')
        }
    }

    private static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append('null;')
            return
        }
        appendToken(sb, value.getClass().name)
        String rendered
        if (value instanceof Type) {
            rendered = ((Type) value).descriptor
        }
        else if (value instanceof byte[]) {
            rendered = Arrays.toString((byte[]) value)
        }
        else if (value instanceof boolean[]) {
            rendered = Arrays.toString((boolean[]) value)
        }
        else if (value instanceof short[]) {
            rendered = Arrays.toString((short[]) value)
        }
        else if (value instanceof char[]) {
            rendered = Arrays.toString((char[]) value)
        }
        else if (value instanceof int[]) {
            rendered = Arrays.toString((int[]) value)
        }
        else if (value instanceof long[]) {
            rendered = Arrays.toString((long[]) value)
        }
        else if (value instanceof float[]) {
            rendered = Arrays.toString((float[]) value)
        }
        else if (value instanceof double[]) {
            rendered = Arrays.toString((double[]) value)
        }
        else {
            rendered = value.toString()
        }
        appendToken(sb, rendered)
    }

    private static boolean isReadByCompilation(String path) {
        !(path.endsWith('.class') ||
                COMPILED_PAGE_INDEX.matcher(path).matches() ||
                COMPILED_PAGE_FILES.any { String end -> path.endsWith(end) } ||
                RENDERED_DIRECTORIES.any { String directory -> path.startsWith(directory) })
    }

    /** Each file of a library by its path within it, in the order of the paths, whether an archive or a directory. */
    private static void eachFile(File library, Closure<?> visitor) {
        if (library.isDirectory()) {
            Map<String, File> files = new TreeMap<>()
            library.eachFileRecurse { File file ->
                if (file.isFile()) {
                    files.put(library.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/' as char), file)
                }
            }
            files.each { String path, File file -> visitor.call(path, { -> new FileInputStream(file) }) }
        }
        else if (library.isFile()) {
            try (ZipFile archive = new ZipFile(library)) {
                archive.entries().toList()
                        .findAll { ZipEntry entry -> !entry.directory }
                        .sort { ZipEntry entry -> entry.name }
                        .each { ZipEntry entry -> visitor.call(entry.name, { -> archive.getInputStream(entry) }) }
            }
            catch (ZipException ignored) {
                // not an archive: the file itself is all there is to compare
                visitor.call(library.name, { -> new FileInputStream(library) })
            }
        }
    }
}

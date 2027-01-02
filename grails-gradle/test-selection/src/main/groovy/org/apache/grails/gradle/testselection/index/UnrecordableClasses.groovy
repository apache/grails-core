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
package org.apache.grails.gradle.testselection.index

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * Finds the classes whose use JaCoCo cannot record, from their class files: JaCoCo records a class only when code of
 * it runs, and these can be used without running any.
 *
 * <ul>
 *   <li>A class with no code: no method with a body and no initializer, as an annotation, or an interface with no
 *   default or static method and no initializer, unless a class nested in it has code. JaCoCo puts no probe in it, so
 *   it is never recorded, while a class that reads an annotation's defaults, or implements the interface, depends on
 *   it. A Groovy trait is an interface without code and a nested helper class with it, which JaCoCo records under the
 *   trait's name.</li>
 *   <li>A class that declares a constant: a static field that is not private and has a constant value (the class
 *   file's {@code ConstantValue} attribute). javac copies the value into every class that uses it, so the declaring class is
 *   never loaded for it; and reading such a field runs no code of a class whose fields are all constants. javac gives
 *   the attribute to a {@code static final} primitive or {@code String} field set to a constant expression, groovyc to
 *   a {@code static final} primitive field only; a Groovy property is a private field read through a getter, which is
 *   recorded.</li>
 * </ul>
 */
@CompileStatic
@PackageScope
class UnrecordableClasses {

    /** VM class name ({@code com/example/Job$Retries}) to what its class file says; sorted, so nested classes follow. */
    private final NavigableMap<String, Shape> shapes = new TreeMap<>()

    /** Adds what the class file of the class says. */
    void add(String vmName, byte[] classFile) {
        Shape read = read(classFile)
        int slash = vmName.lastIndexOf('/')
        read.source = read.source ? (slash < 0 ? read.source : vmName.substring(0, slash + 1) + read.source) : null
        shapes.putIfAbsent(vmName, read)
    }

    /**
     * Source file to the classes of it whose use JaCoCo cannot record ({@code com.example.Job$Retries}), leaving out
     * the classes whose outer class is one of the given ones, which a test executed.
     */
    Map<String, Set<String>> bySource(Set<String> recorded) {
        Map<String, Set<String>> bySource = new TreeMap<>()
        shapes.each { String vmName, Shape shape ->
            if (shape.source && (shape.constants || !hasCode(vmName)) && !recorded.contains(TestIndexBuilder.outerClassName(vmName))) {
                bySource.computeIfAbsent(shape.source) { String file -> new TreeSet<String>() }.add(vmName.replace('/', '.'))
            }
        }
        bySource
    }

    /** Whether the class, or a class nested in it, has code. */
    private boolean hasCode(String vmName) {
        if (shapes.get(vmName).code) {
            return true
        }
        String nested = "${vmName}\$".toString()
        for (Map.Entry<String, Shape> entry : shapes.tailMap(nested, true).entrySet()) {
            if (!entry.key.startsWith(nested)) {
                break
            }
            if (entry.value.code) {
                return true
            }
        }
        false
    }

    private static Shape read(byte[] classFile) {
        Shape shape = new Shape()
        new ClassReader(classFile).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            void visitSource(String file, String debug) {
                shape.source = file
            }

            @Override
            FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if (value != null && (access & Opcodes.ACC_STATIC) != 0 && (access & Opcodes.ACC_PRIVATE) == 0) {
                    shape.constants = true
                }
                null
            }

            @Override
            MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
                    shape.code = true
                }
                null
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES)
        shape
    }

    private static class Shape {
        String source
        boolean code
        boolean constants
    }
}

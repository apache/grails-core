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
package org.apache.grails.core.aot;

import java.net.URL;
import java.util.regex.Pattern;

import org.springframework.util.StringUtils;

/** Finds what a class on the classpath is packaged in. */
final class ClasspathRoots {

    /** Where a multi-release JAR has the variants of its classes for a version of Java. */
    private static final Pattern VERSION = Pattern.compile("META-INF/versions/[0-9]+/$");

    private ClasspathRoots() {
    }

    /**
     * The JAR or classes directory a class file was found in, as a URL its entries are relative to.
     *
     * <p>As many names are taken off the URL as the class file has, rather than its length, because the URL has
     * them encoded. A class file found as the variant for a version of Java is in the same JAR as the others.</p>
     *
     * @param location where the class file was found
     * @param classFile its name, such as {@code com/example/Book.class}
     */
    static String of(URL location, String classFile) {
        String root = location.toExternalForm();
        for (int names = StringUtils.countOccurrencesOf(classFile, "/") + 1; names > 0; names--) {
            root = root.substring(0, root.lastIndexOf('/'));
        }
        return VERSION.matcher(root + "/").replaceFirst("");
    }
}

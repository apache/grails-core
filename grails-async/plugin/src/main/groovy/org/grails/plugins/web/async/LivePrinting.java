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
package org.grails.plugins.web.async;

import java.io.PrintWriter;

/**
 * Prints an object through a live writer's own {@code print(Object)} and {@code println(Object)}. Written in Java,
 * as Groovy, even statically compiled, binds these calls to its own {@code PrintWriter} extension methods, which
 * print the object's text instead.
 */
final class LivePrinting {

    private LivePrinting() {
    }

    static void print(PrintWriter writer, Object value) {
        writer.print(value);
    }

    static void println(PrintWriter writer, Object value) {
        writer.println(value);
    }
}

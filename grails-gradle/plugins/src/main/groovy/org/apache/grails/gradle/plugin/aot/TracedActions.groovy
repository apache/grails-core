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
package org.apache.grails.gradle.plugin.aot

import java.nio.charset.StandardCharsets
import java.util.regex.Matcher
import java.util.regex.Pattern

import groovy.transform.CompileStatic

/**
 * Which of the application's controller actions a traced run did not run.
 *
 * <p>Read from what the framework itself logs at debug level: the actions of each controller as it is registered, and
 * each action as it is invoked. The URL mappings cannot say it, since {@code "/$controller/$action?/$id?"} names no
 * action, and neither can the paths that were asked for, since a request can be forwarded, or be stopped by an
 * interceptor before the action it was for. The messages are asked for on the traced run's command
 * line, so the application is not changed.</p>
 *
 * <p>The controllers of plugins are left out, because they are not the application's to cover.</p>
 *
 * @since 9.0
 */
@CompileStatic
final class TracedActions {

    /** What makes a Grails application say it, whatever its own configuration sets these loggers to. */
    static final List<String> ARGUMENTS = [
            '--logging.level.org.grails.web.mapping.mvc.AbstractGrailsControllerUrlMappings=debug',
            '--logging.level.org.grails.web.mapping.mvc.UrlMappingsInfoHandlerAdapter=debug'
    ].asImmutable()

    private static final Pattern REGISTERED = Pattern.compile(
            /Registering controller: namespace=([^,]*), name=([^,]*), plugin=null, actions=\[([^\]]*)]/)

    private static final Pattern INVOKED = Pattern.compile(
            /Invoking controller: namespace=([^,]*), name=([^,]*), plugin=null, action=(\p{javaJavaIdentifierPart}+)/)

    /** What is printed for every action that is run, those of plugins included. */
    private static final String INVOKING = 'Invoking controller: namespace='

    /** The actions of each controller, by the controller's name with its namespace before it. */
    private final Map<String, Set<String>> registered = new TreeMap<>()

    private final Map<String, Set<String>> invoked = [:]

    /** Whether the application printed that it ran any action, without which nothing says what it did not run. */
    final boolean invocationsPrinted

    /** What the run printed, read once the run has ended. */
    TracedActions(File log) {
        boolean printed = false
        log.eachLine(StandardCharsets.UTF_8.name()) { String line ->
            printed |= line.contains(INVOKING)
            Matcher registration = REGISTERED.matcher(line)
            if (registration.find()) {
                add(registered, registration, registration.group(3).tokenize(', '))
            }
            Matcher invocation = INVOKED.matcher(line)
            if (invocation.find()) {
                add(invoked, invocation, [invocation.group(3)])
            }
        }
        invocationsPrinted = printed
    }

    /** How many actions the application has, or 0 where it has none or did not print them. */
    int getTotal() {
        (int) registered.values().sum(0) { Set<String> actions -> actions.size() }
    }

    /** The actions that were not run, by controller, each in alphabetical order. */
    Map<String, Set<String>> getMissed() {
        Map<String, Set<String>> missed = new TreeMap<>()
        registered.each { String controller, Set<String> actions ->
            Set<String> left = new TreeSet<>(actions - (invoked[controller] ?: [] as Set<String>))
            if (left) {
                missed[controller] = left
            }
        }
        missed
    }

    private static void add(Map<String, Set<String>> actions, Matcher controller, List<String> names) {
        String namespace = controller.group(1)
        String name = namespace == 'null' ? controller.group(2) : "${namespace}/${controller.group(2)}"
        actions.computeIfAbsent(name) { String key -> new TreeSet<String>() }.addAll(names)
    }
}

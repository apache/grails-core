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
package org.grails.plugins.databasemigration.liquibase

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import org.codehaus.groovy.runtime.InvokerHelper

/**
 * The base class of a Groovy change log script.
 *
 * <p>The closures of a change log resolve a call owner first: the script is asked before the
 * {@link DatabaseChangeLogBuilder} the closure is delegated to. Groovy's own script answers a call it has no
 * method for by throwing a {@link MissingMethodException}, after looking the name up in the binding, which throws
 * {@link MissingPropertyException}s of its own, so every element of the change log cost four exceptions before the
 * builder was asked. While the builder builds the change log, the script hands a method it has neither declared nor
 * been given through its binding to the builder itself, which builds the element as it did before, without the
 * exceptions.</p>
 */
@CompileStatic
abstract class DatabaseChangeLogScript extends Script {

    private DatabaseChangeLogBuilder changeLogBuilder

    protected DatabaseChangeLogScript() {
    }

    /**
     * Gives the change log script its binding, as {@link GroovyShell} does when it creates the script.
     */
    protected DatabaseChangeLogScript(Binding binding) {
        super(binding)
    }

    /**
     * Called by Groovy for a method the script has neither declared nor been given a closure for in its binding,
     * after the methods of the script and the closures of its binding were looked up.
     *
     * @param name the name of the method
     * @param args the arguments of the call
     * @return what the builder answers
     * @throws MissingMethodException when the builder is not building the change log, as the script throws
     *         without this method
     */
    Object methodMissing(String name, Object args) {
        DatabaseChangeLogBuilder builder = changeLogBuilder
        if (builder == null) {
            throw new MissingMethodException(name, getClass(), InvokerHelper.asArray(args))
        }
        builder.invokeChangeLogMethod(name, args)
    }

    /**
     * Sets the builder that builds the change log for the time it does, or {@code null} once it has, since the
     * closures of a Groovy change or precondition run later delegate to the change.
     */
    @PackageScope
    void buildWith(DatabaseChangeLogBuilder builder) {
        changeLogBuilder = builder
    }
}

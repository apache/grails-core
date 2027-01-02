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
package org.apache.grails.gradle.testselection.selection

import groovy.transform.CompileStatic

/**
 * One step of {@link TestSelector}: decides what a changed file selects, or passes it to the next rule. The first rule
 * that takes a file decides for it.
 *
 * <p>A framework adds rules of its own through {@link SelectionConventions#getRules()}; they are tried after the
 * built-in ignorable, full-run and test-source rules and before the production-class rule (see {@link TestSelector}).
 * A rule records what it decides through the {@link SelectionContext}: it selects tests, marks the file unmapped, or
 * makes everything run.</p>
 *
 * <p>A rule is part of the selection settings, which are a task input and are stored in the configuration cache, so
 * it must be serializable, and should hold no state of its own.</p>
 */
@CompileStatic
interface SelectionRule extends Serializable {

    /**
     * @return true when this rule decided for the file, false to pass it to the next rule
     */
    boolean apply(ChangedFile change, SelectionContext context)
}

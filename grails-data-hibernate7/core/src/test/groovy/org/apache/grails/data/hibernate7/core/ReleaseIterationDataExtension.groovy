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
package org.apache.grails.data.hibernate7.core

import groovy.transform.CompileStatic

import org.spockframework.runtime.AbstractRunListener
import org.spockframework.runtime.extension.IGlobalExtension
import org.spockframework.runtime.model.IterationInfo
import org.spockframework.runtime.model.SpecInfo

/**
 * Releases the data values of an iteration once it has run.
 *
 * <p>The JUnit Platform keeps the node of every iteration until the whole test run ends, and with it the data values
 * of its row. A closure in a {@code where:} block keeps its metaclass, the spec instance that owns it, and the
 * delegate that a criteria query set on it, with the datastore of its iteration. The suite runs in one JVM at the
 * default heap, so those values would add up over thousands of rows.</p>
 */
@CompileStatic
class ReleaseIterationDataExtension implements IGlobalExtension {

    @Override
    void visitSpec(SpecInfo spec) {
        spec.addListener(new AbstractRunListener() {
            @Override
            void afterIteration(IterationInfo iteration) {
                Arrays.fill(iteration.dataValues, null)
            }
        })
    }
}

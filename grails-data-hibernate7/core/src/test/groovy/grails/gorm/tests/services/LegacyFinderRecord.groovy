/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests.services

import groovy.transform.ASTTest

import org.codehaus.groovy.control.CompilePhase

import grails.gorm.annotation.Entity

// Earlier GORM compilers emitted this exact field and accessors, without a marker.
@Entity
@ASTTest(phase = CompilePhase.INSTRUCTION_SELECTION, value = {
    node.getDeclaredField('id').annotations.removeIf { it.classNode.name.endsWith('.InjectedIdentity') }
})
class LegacyFinderRecord {
    String code
    String payload
    static mapping = { id name: 'code', generator: 'assigned' }
}

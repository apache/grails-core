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
package org.apache.grails.core.parallelscan.app.artefacts

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

import grails.artefact.Enhanced
import grails.boot.config.ParallelScanRecorder
import grails.persistence.Entity

/*
 * The classes the scan of the application classes in org.apache.grails.core.parallelscan.app finds: those with a
 * grails annotation, which the Grails compiler gives the artefacts of an application. @Enhanced does nothing else.
 */

/** An enum named in the value of an annotation of a class, whose static initializer records the thread it runs on. */
enum ParallelScanLevel {
    LOW, HIGH

    static {
        ParallelScanRecorder.initialized('ParallelScanLevel')
    }
}

@Retention(RetentionPolicy.RUNTIME)
@interface ParallelScanMarked {
    ParallelScanLevel value()
}

@Enhanced(version = 'parallel-scan')
@ParallelScanMarked(ParallelScanLevel.HIGH)
class ParallelScanBookService {

    static {
        ParallelScanRecorder.initialized('ParallelScanBookService')
    }

    static transactional = false
}

@Enhanced(version = 'parallel-scan')
class ParallelScanAuthorService {
    static transactional = false
}

@Enhanced(version = 'parallel-scan')
class ParallelScanLoanService {
    static transactional = true
}

@Enhanced(version = 'parallel-scan')
class ParallelScanMemberService {
}

@Enhanced(version = 'parallel-scan')
class ParallelScanShelfService {
}

@Enhanced(version = 'parallel-scan')
class ParallelScanFineService {
}

@Enhanced(version = 'parallel-scan')
class ParallelScanBookController {

    def index() {
    }
}

@Enhanced(version = 'parallel-scan')
class ParallelScanAuthorController {

    static defaultAction = 'list'

    def list() {
    }
}

@Enhanced(version = 'parallel-scan')
class ParallelScanLoanController {
}

@Entity
class ParallelScanBook {
    String title
}

@Entity
class ParallelScanAuthor {
    String name
}

@Entity
class ParallelScanLoan {
    Date due
}

@Entity
class ParallelScanMember {
    String name
}

/** A class with a grails annotation that no artefact handler claims. */
@Enhanced(version = 'parallel-scan')
class ParallelScanHelper {
}

/** A class without a grails annotation, which the scan reads but does not load. */
class ParallelScanPlain {
}

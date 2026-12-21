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

package org.grails.databinding.grouping

import groovy.transform.CompileStatic

/**
 * Not public API. Two rules in a row: it accepts a destination when both accept it, and does not ask the second when the
 * first refuses.
 */
@CompileStatic
final class ChainedGroupingRule implements GroupingRule {

    private final GroupingRule first

    private final GroupingRule second

    ChainedGroupingRule(GroupingRule first, GroupingRule second) {
        this.first = first
        this.second = second
    }

    @Override
    boolean accepts(GroupingDestination destination) {
        first.accepts(destination) && second.accepts(destination)
    }
}

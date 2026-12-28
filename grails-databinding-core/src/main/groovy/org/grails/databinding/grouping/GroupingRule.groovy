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
 * Not public API. One step of the decision whether the names with two indexers of a property are grouped into the map of
 * their element. Steps are chained with {@link #and}, and a name stays as it was, which the binder ignored before names
 * with two indexers were grouped, as soon as one step refuses it.
 */
@CompileStatic
interface GroupingRule {

    boolean accepts(GroupingDestination destination)

    /** @return a rule that accepts what this rule and the next one both accept */
    default GroupingRule and(GroupingRule next) {
        new ChainedGroupingRule(this, next)
    }
}

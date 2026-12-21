/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.grails.version;

/**
 * The answer to whether a version meets a requirement, such as {@link GrailsVersion#meetsMinimum(GrailsVersion)}.
 */
public enum GrailsVersionCheck {

    /** The version meets the requirement. */
    YES,

    /** The version does not meet the requirement. */
    NO,

    /**
     * The versions cannot tell: a snapshot and a published version with the same numbers, since a snapshot can hold
     * the code of any build of its version, before or after the published one.
     */
    UNKNOWN
}

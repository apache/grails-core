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

package grails.plugin.json.view.api

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import grails.plugin.json.view.api.internal.DefaultHalViewHelper
import grails.plugin.json.view.api.internal.DefaultJsonApiViewHelper
import grails.plugin.json.view.api.internal.TemplateRenderer

/**
 * Marks the helpers of a {@link JsonView} that were neither used nor set yet, since null can be set. Never exposed.
 *
 * Not part of the trait, since each field of a trait, even a static one, adds methods that classes compiled against an
 * earlier version of the trait do not implement.
 */
@CompileStatic
@PackageScope
final class JsonViewDefaults {

    static final HalViewHelper UNSET_HAL = new DefaultHalViewHelper(null, null)
    static final JsonApiViewHelper UNSET_JSONAPI = new DefaultJsonApiViewHelper(null, null)
    static final TemplateRenderer UNSET_TMPL = new TemplateRenderer(null)

    private JsonViewDefaults() {
    }
}

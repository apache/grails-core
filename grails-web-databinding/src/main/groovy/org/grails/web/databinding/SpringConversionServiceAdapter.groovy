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
package org.grails.web.databinding

import groovy.transform.CompileStatic

import org.springframework.core.convert.ConversionService as SpringConversionService
import org.springframework.core.convert.support.DefaultConversionService

import org.grails.databinding.converters.ConversionService

/**
 * This class implements org.grails.databinding.converters.ConversionService
 * and delegates to Spring's DefaultConversionService.
 *
 * @see org.grails.databinding.converters.ConversionService
 * @see org.springframework.core.convert.support.DefaultConversionService
 */
@CompileStatic
class SpringConversionServiceAdapter implements ConversionService {

    // Standalone binds create a binder on demand. Register the standard converters
    // once, keeping them separate from each binder's custom converters.
    private static final SpringConversionService DEFAULT_CONVERSION_SERVICE = new DefaultConversionService()

    boolean canConvert(Class<?> source, Class<?> target) {
        DEFAULT_CONVERSION_SERVICE.canConvert(source, target)
    }

    def convert(Object object, Class<?> targetType) {
        DEFAULT_CONVERSION_SERVICE.convert(object, targetType)
    }
}

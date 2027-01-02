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
package org.grails.web.mapping

class IndexedUrlMappings {

    static mappings = {
        '/books'(controller: 'book', action: 'list')
        '/tools'(controller: 'book', action: 'show')
        '/bücher'(controller: 'book', action: 'list')
        '/api/books'(controller: 'book', action: 'list', namespace: 'api', plugin: 'books')
        '/posts'(controller: 'book', action: 'show', method: 'POST')
        query '/books/search'(controller: 'book', action: 'show')
        '/books/'(controller: 'book', action: 'show')
        '/books'(controller: 'book', action: 'other', method: 'GET', version: '2.0')
        '/books'(controller: 'book', action: 'show', method: 'POST')
        '/choice[12]'(controller: 'book', action: 'other')
        '/dynamic'(controller: 'book', action: { 'show' })
        "/items/$id"(controller: 'book', action: 'show')
        '/**'(controller: 'book', action: 'other')
    }
}

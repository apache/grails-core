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
package grails.web.mapping

import org.grails.web.servlet.mvc.exceptions.ControllerExecutionException

class UrlMappingsWithOptionalExtensionSpec extends AbstractUrlMappingsSpec {

    void "Test that URL mappings can be specified with an optional extension"() {
        given:"A URL mapping with an optional extension"
            def urlMappingsHolder = getUrlMappingsHolder {
                "/book/list(.$format)"(controller:"book")
            }

        expect:"URLs with and without the format specified match"
            urlMappingsHolder.match('/book/list.xml')
            urlMappingsHolder.match('/book/list')
            urlMappingsHolder.match('/book/list').parameters.format == null
            urlMappingsHolder.match('/book/list.xml').parameters.format == 'xml'

    }

    void "Test that dynamic URL mappings can be specified with an optional parameter and an optional extension"() {
        given:"A URL mapping with an optional extension"
            def urlMappingsHolder = getUrlMappingsHolder {
                "/$controller/$action?(.$format)?"()
            }

        expect:"URLs with and without the format specified match"
            urlMappingsHolder.match('/book/list.xml')
            urlMappingsHolder.match('/book/list.xml').parameters.format == 'xml'
            urlMappingsHolder.match('/book')
            urlMappingsHolder.match('/book/list')
            urlMappingsHolder.match('/book/list').parameters.format == null
    }

    void "Test that dynamic URL mappings can be specified with a required parameter and an optional extension"() {
        given:"A URL mapping with an optional extension"
            def urlMappingsHolder = getUrlMappingsHolder {
                "/$controller/$action(.$format)?"()
            }
            
        expect:"URLs with and without the format specified match"
            urlMappingsHolder.match('/book/list.xml')
            urlMappingsHolder.match('/book/list.xml').parameters.format == 'xml'
            urlMappingsHolder.match('/book/list')
            urlMappingsHolder.match('/book/list').parameters.format == null
    }

    void "Test deep dynamic URL mappings can be specified with an optional extension"() {
        given:"A URL mapping with an optional extension"
            def urlMappingsHolder = getUrlMappingsHolder {
                "/$controller/$action?/$id?(.$format)?"()
            }

        expect:"URLs with and without the format specified match"
            urlMappingsHolder.match('/book/list.xml')
            urlMappingsHolder.match('/book/list.xml').parameters.format == 'xml'
            urlMappingsHolder.match('/book/list/1')
            urlMappingsHolder.match('/book/list/1.xml')
            urlMappingsHolder.match('/book/list/1.xml').parameters.format == 'xml'
            urlMappingsHolder.match('/book')
            urlMappingsHolder.match('/book/list')
            urlMappingsHolder.match('/book/list').parameters.format == null

    }

    void "Test that dynamic URL mappings generated correct links when specified with an optional extension"() {
        given:"A URL mapping with an optional extension"
            def linkGenerator = getLinkGenerator {
                "/$controller/$action?(.$format)?"()
            }

        expect:"URLs with and without the format specified generated the correct links"
            linkGenerator.link(controller:"book") == "http://localhost/book"
            linkGenerator.link(controller:"book", action:"list", params:[format:'xml']) == "http://localhost/book/list.xml"
            linkGenerator.link(controller:"book", action:"list") == "http://localhost/book/list"



    }

    void 'optional extensions encode raw values once with the requested charset'() {
        given:
        def linkGenerator = getLinkGenerator {
            "/$controller/$action?(.$format)?"()
        }

        expect:
        linkGenerator.link([controller: 'book', action: 'list', params: [format: formatValue]], charset) ==
                "http://localhost/book/list.${encodedFormat}"

        where:
        formatValue              | charset      | encodedFormat
        'xml'                    | 'UTF-8'      | 'xml'
        'xml?next=/admin#probe'  | 'UTF-8'      | 'xml%3Fnext%3D%2Fadmin%23probe'
        'xml a+b%3F'             | 'UTF-8'      | 'xml%20a%2Bb%253F'
        'résumé'                 | 'UTF-8'      | 'r%C3%A9sum%C3%A9'
        'résumé'                 | 'ISO-8859-1' | 'r%E9sum%E9'
    }

    void 'a captured value is one encoded path segment with or without an extension'() {
        given:
        def linkGenerator = getLinkGenerator {
            "/book/$id(.$format)?"(controller: 'book', action: 'show')
        }

        expect:
        linkGenerator.link(controller: 'book', action: 'show', id: idValue, params: [format: formatValue]) ==
                "http://localhost/book/${encodedPath}"

        where:
        idValue                  | formatValue | encodedPath
        'list?next=/admin#probe' | null        | 'list%3Fnext%3D%2Fadmin%23probe'
        'list?next=/admin#probe' | 'xml'       | 'list%3Fnext%3D%2Fadmin%23probe.xml'
        'a b+c%2F'               | 'x+y'       | 'a%20b%2Bc%252F.x%2By'
    }

    void 'dollar signs in optional path captures are encoded'() {
        given:
        def linkGenerator = getLinkGenerator {
            "/$controller/$action?/$id?(.$format)?"()
        }

        expect:
        linkGenerator.link(controller: 'someController', action: 'save', id: 'AST$RING') ==
                'http://localhost/someController/save/AST%24RING'
    }

    void 'query parameters and fragments remain separate from encoded optional extensions'() {
        given:
        def linkGenerator = getLinkGenerator {
            "/$controller/$action?(.$format)?"()
        }

        when:
        def link = linkGenerator.link(controller: 'book', action: 'list', fragment: 'results',
                params: [format: 'xml?next=/admin#probe', next: '/search?term=book#result'])
        def uri = new URI(link)

        then:
        uri.rawPath == '/book/list.xml%3Fnext%3D%2Fadmin%23probe'
        uri.rawQuery == 'next=%2Fsearch%3Fterm%3Dbook%23result'
        uri.rawFragment == 'results'
    }

    void 'an unsupported charset fails consistently when encoding an extension'() {
        given:
        def linkGenerator = getLinkGenerator {
            "/book/list(.$format)?"(controller: 'book')
        }

        when:
        linkGenerator.link([controller: 'book', params: [format: 'xml']], 'unknown-charset')

        then:
        ControllerExecutionException error = thrown()
        error.cause instanceof UnsupportedEncodingException
        error.message.contains('URL part [xml]')
    }

    void "Test that URL mappings with optional extensions generate the correct links"() {
        given:"A URL mapping with an optional extension"
            def linkGenerator = getLinkGenerator {
                "/book/list(.$format)?"(controller:"book")
            }

        expect:"URLs with and without the format specified match"
            linkGenerator.link(controller:"book", params:[format:'xml']) == "http://localhost/book/list.xml"
            linkGenerator.link(controller:"book") == "http://localhost/book/list"
    }
}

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
package org.grails.web.json

import spock.lang.Specification

class GroovyJsonFacadeSpec extends Specification {

    void 'parse returns existing JSONObject facade backed by groovy-json parsing'() {
        when:
        JSONElement element = GroovyJsonFacade.parse('{"name":"Grails","versions":[8,9]}')

        then:
        element instanceof JSONObject
        element.get('name') == 'Grails'
        element.getJSONArray('versions').getInt(0) == 8
    }

    void 'toJson renders existing JSONObject facade through groovy-json'() {
        given:
        JSONObject object = new JSONObject()
        object.put('name', 'Grails')
        object.put('active', true)

        when:
        JSONElement rendered = GroovyJsonFacade.parse(GroovyJsonFacade.toJson(object))

        then:
        rendered instanceof JSONObject
        rendered.get('name') == 'Grails'
        rendered.get('active') == true
    }

    void 'explicit nulls survive parsing and a round trip through groovy-json'() {
        given:
        def parsed = GroovyJsonFacade.parse('{"empty":null,"nested":{"empty":null},"items":[null,{"empty":null}]}')

        expect:
        [parsed, new JSONObject(GroovyJsonFacade.toJson(parsed))].each { JSONObject json ->
            assert json.containsKey('empty')
            assert json.get('empty') == null
            assert json.getJSONObject('nested').has('empty')
            assert json.getJSONObject('nested').get('empty') == null
            assert json.getJSONArray('items').size() == 2
            assert json.getJSONArray('items').opt(0) == null
            assert json.getJSONArray('items').getJSONObject(1).has('empty')
            assert json.getJSONArray('items').getJSONObject(1).get('empty') == null
            assert !json.has('missing')
        }
    }

    void 'array roots keep nulls and nested Grails containers'() {
        when:
        def items = GroovyJsonFacade.parse('[null,{"values":[1]}]')

        then:
        items instanceof JSONArray
        items.size() == 2
        items.opt(0) == null
        items.getJSONObject(1).getJSONArray('values').getInt(0) == 1
    }

    void 'parse rejects invalid JSON with JSONException'() {
        when:
        GroovyJsonFacade.parse('{"name":')

        then:
        JSONException exception = thrown(JSONException)
        exception.cause != null
    }

    void 'parse rejects a scalar root with JSONException'() {
        when:
        GroovyJsonFacade.parse(json)

        then:
        JSONException exception = thrown(JSONException)
        exception.message == 'JSON text must describe an object or array'

        where:
        json << ['"Grails"', '1', 'true', 'null']
    }
}

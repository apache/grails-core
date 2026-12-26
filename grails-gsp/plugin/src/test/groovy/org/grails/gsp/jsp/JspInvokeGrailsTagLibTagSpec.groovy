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
package org.grails.gsp.jsp

import spock.lang.Specification

import grails.artefact.Artefact
import grails.testing.web.taglib.TagLibUnitTest
import org.grails.plugins.web.taglib.FormTagLib
import org.grails.web.taglib.jsp.JspActionSubmitTag
import org.grails.web.taglib.jsp.JspFormTag
import org.grails.web.taglib.jsp.JspInvokeGrailsTagLibTag

class JspInvokeGrailsTagLibTagSpec extends Specification implements TagLibUnitTest<FormTagLib> {

    void setup() {
        mockTagLibs(FormTagLib, JspFacadeTestTagLib)
        webRequest.controllerName = 'book'
    }

    void 'the actionSubmit facade renders a submit button for the action'() {
        expect:
        renderJspTag(JspActionSubmitTag, [value: 'Delete', action: 'delete']) ==
                '<input type="submit" formaction="/book/delete" value="Delete" />'
    }

    void 'the form facade renders its body inside the form'() {
        expect:
        renderJspTag(JspFormTag, [controller: 'book', action: 'save'], 'the body') ==
                '<form action="/book/save" method="post" >the body</form>'
    }

    void 'a tag declared as a #kind renders its output and body'() {
        expect:
        renderJspTag(JspInvokeGrailsTagLibTag, [tagName: tagName, name: 'x'], 'the body') == '<b name="x">the body</b>'

        where:
        kind      | tagName
        'closure' | 'closureTag'
        'method'  | 'methodTag'
    }

    void 'a tag declared as a #kind that does not call its body leaves the body out'() {
        expect:
        renderJspTag(JspInvokeGrailsTagLibTag, [tagName: tagName], 'the body') == '<i/>'

        where:
        kind      | tagName
        'closure' | 'closureTagWithoutBodyCall'
        'method'  | 'methodTagWithoutBodyCall'
    }

    void 'a tag restores the output writer when it #outcome'() {
        given:
        def writer = PageContextFactory.getCurrent().getOut()

        when:
        try {
            def tag = new JspInvokeGrailsTagLibTag(tagName: tagName)
            tag.pageContext = PageContextFactory.getCurrent()
            tag.doStartTag()
        }
        catch (IllegalStateException ignored) {
        }

        then:
        webRequest.out.is(writer)

        where:
        outcome    | tagName
        'succeeds' | 'methodTagWithoutBodyCall'
        'fails'    | 'failingMethodTag'
    }

    private String renderJspTag(Class<?> tagClass, Map<String, Object> attributes, String body = null) {
        def target = new StringWriter()
        new JspTagImpl(tagClass).doTag(target, attributes, body == null ? null : { body })
        target.toString()
    }
}

@Artefact('TagLib')
class JspFacadeTestTagLib {

    Closure closureTag = { attrs, body ->
        out << "<b name=\"${attrs.name}\">"
        out << body()
        out << '</b>'
    }

    Closure closureTagWithoutBodyCall = { attrs, body ->
        out << '<i/>'
    }

    def methodTag(Map attrs, Closure body) {
        out << "<b name=\"${attrs.name}\">"
        out << body()
        out << '</b>'
    }

    def methodTagWithoutBodyCall(Map attrs, Closure body) {
        out << '<i/>'
    }

    def failingMethodTag(Map attrs) {
        throw new IllegalStateException('failed')
    }
}

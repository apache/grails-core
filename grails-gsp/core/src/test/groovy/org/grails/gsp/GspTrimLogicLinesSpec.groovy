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

package org.grails.gsp

import org.grails.taglib.GrailsTagException
import spock.lang.Specification
import spock.lang.Unroll

class GspTrimLogicLinesSpec extends Specification {

    static final String TRIM = '<%@ page trimLogicLines="true" %>\n'

    GroovyPagesTemplateEngine engine

    void setup() {
        engine = new GroovyPagesTemplateEngine()
        engine.afterPropertiesSet()
    }

    void "a line holding only a scriptlet writes nothing"() {
        expect:
        render('''<%@ page trimLogicLines="true" %>
plugins {
<% for (String id : ids) { %>
    id '${id}'
<% } %>
}
''', [ids: ['a', 'b']]) == '''plugins {
    id 'a'
    id 'b'
}
'''
    }

    void "the indentation of a line holding only logic is removed with it"() {
        expect:
        render('''<%@ page trimLogicLines="true" %>
repositories {
    <% if (central) { %>
    mavenCentral()
    <% } else { %>
    mavenLocal()
    <% } %>
}
''', [central: central]) == """repositories {
    ${expected}
}
"""

        where:
        central | expected
        true    | 'mavenCentral()'
        false   | 'mavenLocal()'
    }

    void "a line holding text, an expression or an output scriptlet beside the logic is written as it is"() {
        expect:
        render('''<%@ page trimLogicLines="true" %>
<% if (true) { %>text <% } %>
<% if (true) { %>${'expression'}<% } %>
<% if (true) { %><%= 'output' %><% } %>
''', [:]) == '''text 
expression
output
'''
    }

    void "directives, comments and several constructs on one line write nothing"() {
        expect:
        render('''%{--
  A comment over several lines
--}%
<%@ page trimLogicLines="true" %>
<%@ page import="java.time.DayOfWeek" %>
<%-- a JSP comment --%>
  <% String day = DayOfWeek.MONDAY.name() %> %{ day = day.toLowerCase() }%  <%-- trailing --%>  
${day}
''', [:]) == 'monday\n'
    }

    @Unroll
    void "a page ending with a logic line #description"() {
        expect:
        render('<%@ page trimLogicLines="true" %>\nline\n<% if (true) { %>' + ending, [:]) == 'line\n'

        where:
        description               | ending
        'without a line break'    | '<% } %>'
        'with a line break'       | '<% } %>\n'
        'with Windows line breaks' | '<% } %>\r\n'
    }

    @Unroll
    void "a page ending with a line of #description and no line break writes that line as it is"() {
        expect:
        render('<%@ page trimLogicLines="true" %>\n<% if (true) { %>\nline\n<% } %>\n' + ending, [:]) == 'line\n' + ending

        where:
        description           | ending
        'spaces'              | '   '
        'tabs'                | '\t\t'
        'spaces and tabs'     | ' \t '
    }

    void "Windows line breaks are removed with the logic line"() {
        expect:
        render('<%@ page trimLogicLines="true" %>\r\n<% if (true) { %>\r\none\r\n<% } %>\r\ntwo\r\n', [:]) == 'one\r\ntwo\r\n'
    }

    void "the directive may be declared by a later page directive"() {
        expect:
        render('''<%@ page import="java.time.DayOfWeek" %>
<%@ page trimLogicLines="true" %>
<% if (true) { %>
${DayOfWeek.FRIDAY}
<% } %>
''', [:]) == 'FRIDAY\n'
    }

    void "the last page directive supplying trimLogicLines takes precedence"() {
        expect:
        render('<%@ page import="java.time.DayOfWeek" %>\n' +
                "<%@ page trimLogicLines=\"${first}\" %>\n" +
                "<%@ page trimLogicLines=\"${!first}\" %>\n" +
                '<% if (true) { %>\nline\n<% } %>\n', [:]) == expected

        where:
        first | expected
        true  | '\n\n\n\nline\n\n'
        false | 'line\n'
    }

    void 'preprocessing ignores directives inside either GSP comment syntax'() {
        expect:
        render("${opening} <%@ page trimLogicLines=\"true\" %> ${closing}\n" +
                '<% if (true) { %>\nx\n<% } %>\n', [:]) == '\n\nx\n\n'

        where:
        opening | closing
        '%{--'  | '--}%'
        '<%--'  | '--%>'
    }

    void 'preprocessing settings ignore case and surrounding value whitespace'() {
        expect:
        render('<%@ page trimLogicLines="false" %>\n' +
                '<%@ page TRIMLOGICLINES=" true " GRAILSLAYOUTPREPROCESS=" false " %>\n' +
                '<head><title>Example</title></head>\n', [:]) == '<head><title>Example</title></head>\n'
    }

    void 'short-form directives do not enable logic-line trimming'() {
        expect:
        render('@{ page trimLogicLines="true" }\n<% if (true) { %>\nx\n<% } %>\n', [:]) == '\n\nx\n\n'
    }

    void 'short-form directives and GSP tags keep their surrounding line breaks'() {
        expect:
        render('<%@ page trimLogicLines="true" %>\n' +
                '@{ page import="java.time.DayOfWeek" }\n' +
                '<g:if test="${true}">\nx\n</g:if>\n', [:]) == '\n\nx\n\n'
    }

    void "a lone carriage return does not end a logic line"() {
        expect:
        render('<%@ page trimLogicLines="true" %>\r<% if (true) { %>\rone\r<% } %>\rtwo\r', [:]) == '\r\rone\r\rtwo\r'
    }

    void "a later page directive disables layout preprocessing without trimming logic lines"() {
        expect:
        render('<%@ page import="java.time.DayOfWeek" %>\n' +
                '<%@ page grailsLayoutPreprocess="true" %>\n' +
                '<%@ page grailsLayoutPreprocess="false" %>\n' +
                '<html><head><title>Example</title></head><body>content</body></html>', [:]) ==
                '\n\n\n<html><head><title>Example</title></head><body>content</body></html>'
    }

    void "later page directives still replace content type codec and compilation settings"() {
        when:
        GroovyPageTemplate template = (GroovyPageTemplate) engine.createTemplate(
                '<%@ page contentType="text/html" defaultCodec="html" compileStatic="true" %>' +
                        '<%@ page contentType="text/plain" defaultCodec="none" compileStatic="false" %>${value}',
                'later_directives')
        StringWriter output = new StringWriter()
        template.make([value: '<example>']).writeTo(output)

        then:
        template.metaInfo.contentType == 'text/plain'
        !template.metaInfo.compileStaticMode
        output.toString() == '<example>'
    }

    void "text that looks like logic inside an expression is written as it is"() {
        expect:
        render('''<%@ page trimLogicLines="true" expressionCodec="none" %>
${"""first
    <% not logic %>
    %{ not logic }%
last"""}
''', [:]) == '''first
    <% not logic %>
    %{ not logic }%
last
'''
    }

    void "text that looks like logic inside a scriptlet is kept as it is"() {
        expect:
        render('''<%@ page trimLogicLines="true" expressionCodec="none" %>
<% String text = """
    %{ not logic }%
""" %>${text}
''', [:]) == '\n    %{ not logic }%\n\n'
    }

    void "text that looks like logic inside a tag attribute is written as it is"() {
        expect:
        render('''<%@ page trimLogicLines="true" expressionCodec="none" %>
<g:each in="${["""
    <% not logic %>
"""]}">${it}</g:each>
''', [:]) == '\n    <% not logic %>\n\n'
    }

    @Unroll
    void "a declaration on its own line is #description"() {
        when:
        render(directive + '\n<%! int count = 0 %>\n', [:])

        then:
        GrailsTagException e = thrown()
        e.message.contains(':2] JSP-style declaration blocks (<%! ... %>) are not supported')

        where:
        description                          | directive
        'rejected as it is without trimming' | ''
        'rejected as it is with trimming'    | '<%@ page trimLogicLines="true" %>'
    }

    void "without the directive every line is written as it always was"() {
        expect:
        render('''<% if (true) { %>
one
<% } %>
''', [:]) == '\none\n\n'
    }

    void "the lines of a page keep their numbers in the errors reported against them"() {
        given:
        String source = '''<%@ page trimLogicLines="true" %>
<% if (true) { %>
    <% if (true) { %>
${'fine'}
<% } %>
<% } %>
<% throw new IllegalStateException('line 7') %>
'''

        GroovyPageTemplate template = (GroovyPageTemplate) engine.createTemplate(source, 'lines_page')

        when:
        template.make([:]).writeTo(new StringWriter())

        then:
        IllegalStateException e = thrown()
        StackTraceElement frame = e.stackTrace.find { StackTraceElement element -> element.className == 'lines_page' }
        template.metaInfo.lineNumbers[frame.lineNumber - 1] == 7
    }

    @Unroll
    void "an error #where of a page that trims its logic lines names its line"() {
        when: 'it names a class there is not'
        render(source.replace('FAIL', 'new no.such.Thing()'), [:])

        then:
        GroovyPagesException e = thrown()
        e.lineNumber == line

        when: 'it calls a method there is not'
        GroovyPageTemplate template = (GroovyPageTemplate) engine.createTemplate(source.replace('FAIL', '[].nope()'), "runtime${source.hashCode().abs()}")
        template.make([:]).writeTo(new StringWriter())

        then: 'the line of the page class in the stack trace is the one of the page in the table of lines, as a view maps it'
        MissingMethodException m = thrown()
        StackTraceElement frame = m.stackTrace.find { StackTraceElement element -> element.className == template.metaInfo.pageClass.name }
        template.metaInfo.lineNumbers[frame.lineNumber - 1] == line

        where:
        where                                                  | source                                                                        || line
        'in a scriptlet on a line of its own'                  | TRIM + '<% FAIL %>\nthree\n'                                                  || 2
        'in a scriptlet with Windows line breaks'              | TRIM + '<% int a = 1 %>\r\n<% FAIL %>\r\nfour\r\n'                            || 3
        'in a scriptlet in braces on a line of its own'        | TRIM + '%{ FAIL }%\nthree\n'                                                  || 2
        'in the first scriptlet of a line of two'              | TRIM + '<% FAIL %> <% int a = 1 %>\nthree\n'                                  || 2
        'in the last scriptlet of a line of two'               | TRIM + '<% int a = 1 %> <% FAIL %>\nthree\n'                                  || 2
        'in a scriptlet with a comment after it'               | TRIM + '<% FAIL %> <%-- comment --%>\nthree\n'                                || 2
        'in a scriptlet that ends in a comment'                | TRIM + '<% FAIL // comment %>\nthree\n'                                       || 2
        'on a later line of a scriptlet of several lines'      | TRIM + '<%\n int a = 1\n FAIL\n%>\nsix\n'                                     || 4
        'on the last line of a scriptlet of several lines'     | TRIM + '<% int a = 1\n FAIL %>\nfour\n'                                       || 3
        'in a scriptlet after a comment of several lines'      | TRIM + '<%-- a\n b --%>\n<% FAIL %>\nfive\n'                                  || 4
        'in a scriptlet on the last line, with a line break'   | TRIM + 'two\n<% FAIL %>\n'                                                    || 3
        'in a scriptlet on the last line, with no line break'  | TRIM + 'two\n<% FAIL %>'                                                      || 3
    }

    @Unroll
    void "an expression after logic lines and comments that #what names its line"() {
        when:
        render(TRIM + '<% int a = 1 %>\n<%-- comment --%>\n%{-- comment --}%\n${' + expression + '}\nsix\n', [:])

        then:
        GroovyPagesException e = thrown()
        e.lineNumber == 5

        where:
        what                    | expression
        'does not compile'      | 'new no.such.Thing()'
        'fails when it runs'    | '[].nope()'
    }

    @Unroll
    void "a tag that is never closed, in a page that ends with a logic line #ending, names the last line"() {
        when:
        engine.createTemplate(TRIM + '<g:if test="${true}">\n<% int a = 1 %>' + lineBreak, "unclosed${lineBreak.length()}")

        then:
        GrailsTagException e = thrown()
        e.lineNumber == 3

        where:
        ending                      | lineBreak
        'without a line break'      | ''
        'with a line break'         | '\n'
        'with a Windows line break' | '\r\n'
    }

    void "a statically compiled page declaring its model trims its logic lines too"() {
        expect:
        render('''<%@ page trimLogicLines="true" %>
<%@ model="List<String> names" %>
<% for (String name : names) { %>
- ${name.toUpperCase()}
<% } %>
''', [names: ['x', 'y']]) == '- X\n- Y\n'
    }

    private String render(String source, Map model) {
        StringWriter out = new StringWriter()
        engine.createTemplate(source, "trim${source.hashCode().abs()}").make(model).writeTo(out)
        out.toString()
    }
}

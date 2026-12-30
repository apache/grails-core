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

import groovy.json.JsonGenerator
import groovy.json.StreamingJsonBuilder
import groovy.transform.CompileStatic

import grails.plugin.json.view.api.internal.DefaultGrailsJsonViewHelper
import grails.plugin.json.view.api.internal.DefaultHalViewHelper
import grails.plugin.json.view.api.internal.DefaultJsonApiViewHelper
import grails.plugin.json.view.api.internal.ParentInfo
import grails.plugin.json.view.api.internal.TemplateRenderer
import grails.plugin.json.view.api.jsonapi.JsonApiIdRenderStrategy
import grails.views.GrailsViewTemplate
import grails.views.ResolvableGroovyTemplateEngine
import grails.views.ViewException
import grails.views.api.GrailsView

/**
 * Extends default view API with additional methods
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@CompileStatic
trait JsonView extends GrailsView {

    /**
     * The default generator
     */
    JsonGenerator generator

    /**
     * The strategy to use to render identifiers in the JSON API specification
     */
    JsonApiIdRenderStrategy jsonApiIdRenderStrategy

    /**
     * The {@link groovy.json.StreamingJsonBuilder} instance
     */
    StreamingJsonBuilder json

    Collection<ParentInfo> parentData = new ArrayList<>(0)

    /**
     * Overrides the default helper with new methods specific to JSON building
     */
    private GrailsJsonViewHelper viewHelper

    /**
     * @return The default view helper
     */
    @Override
    GrailsJsonViewHelper getG() {
        return defaultViewHelper()
    }

    /**
     * The helper that the other helpers of the view build on, even if the view overrides {@link #getG()}, which may
     * itself use one of them
     */
    private GrailsJsonViewHelper defaultViewHelper() {
        if (this.viewHelper == null) {
            this.viewHelper = new DefaultGrailsJsonViewHelper(this)
        }
        return this.viewHelper
    }

    /**
     * The HAL view helper
     */
    HalViewHelper hal

    private boolean halInitialized

    HalViewHelper getHal() {
        if (!this.halInitialized) {
            this.hal = new DefaultHalViewHelper(this, defaultViewHelper())
            this.halInitialized = true
        }
        return this.hal
    }

    void setHal(HalViewHelper hal) {
        this.hal = hal
        this.halInitialized = true
    }

    /**
     * The JSON API view helper
     */
    JsonApiViewHelper jsonapi

    private boolean jsonapiInitialized

    JsonApiViewHelper getJsonapi() {
        if (!this.jsonapiInitialized) {
            this.jsonapi = new DefaultJsonApiViewHelper(this, defaultViewHelper())
            this.jsonapiInitialized = true
        }
        return this.jsonapi
    }

    void setJsonapi(JsonApiViewHelper jsonapi) {
        this.jsonapi = jsonapi
        this.jsonapiInitialized = true
    }

    /**
     * The template namespace
     */
    TemplateRenderer tmpl

    private boolean tmplInitialized

    TemplateRenderer getTmpl() {
        if (!this.tmplInitialized) {
            this.tmpl = new TemplateRenderer(defaultViewHelper())
            this.tmplInitialized = true
        }
        return this.tmpl
    }

    void setTmpl(TemplateRenderer tmpl) {
        this.tmpl = tmpl
        this.tmplInitialized = true
    }

    void setGenerator(JsonGenerator jsonGenerator) {
        this.generator = jsonGenerator
    }

    /**
     * Specify a template that this template inherits from
     *
     * @param arguments The arguments
     */
    void inherits(Map arguments) {
        ResolvableGroovyTemplateEngine templateEngine = (ResolvableGroovyTemplateEngine) viewTemplate.templateEngine

        def template = arguments.template

        if (template) {
            Map model = (Map) arguments.model ?: [:]
            def templateUri = templateEngine
                    .viewUriResolver
                    .resolveTemplateUri(getControllerNamespace(), getControllerName(), template.toString())
            GrailsViewTemplate parentTemplate = (GrailsViewTemplate) templateEngine.resolveTemplate(templateUri, locale)
            if (parentTemplate != null) {
                ParentInfo parentInfo = new ParentInfo(
                    parentTemplate: parentTemplate,
                    parentModel: model
                )
                parentData.add(parentInfo)
            }
            else {
                throw new ViewException("Template not found for name $template")
            }
        }
    }

    /**
     * Output JSON for the given map
     *
     * @param m The JSON map
     * @return
     * @throws IOException
     */
    Object json(Map m) throws IOException {
        json.call(m)
    }

    /**
     * The empty args call will create a key whose value will be an empty JSON object:
     * <pre class="groovyTestCase">
     * new StringWriter().with { w -&gt;
     *     def json = new groovy.json.StreamingJsonBuilder(w)
     *     json.person()
     *
     *     assert w.toString() == '{"person":{}}'
     * }
     * </pre>
     *
     * @param name The name of the empty object to create
     * @throws IOException
     */
    void json(String name) throws IOException {
        json.call(name)
    }

    /**
     * A list of elements as arguments to the JSON builder creates a root JSON array
     * <p>
     * Example:
     * <pre class="groovyTestCase">
     * new StringWriter().with { w -&gt;
     *   def json = new groovy.json.StreamingJsonBuilder(w)
     *   def result = json([1, 2, 3])
     *
     *   assert result == [ 1, 2, 3 ]
     *   assert w.toString() == "[1,2,3]"
     * }
     * </pre>
     *
     * @param l a list of values
     * @return a list of values
     */
    Object json(List l) throws IOException {
        json.call(l)
    }

    /**
     * Varargs elements as arguments to the JSON builder create a root JSON array
     * <p>
     * Example:
     * <pre class="groovyTestCase">
     * new StringWriter().with { w -&gt;
     *   def json = new groovy.json.StreamingJsonBuilder(w)
     *   def result = json 1, 2, 3
     *
     *   assert result instanceof List
     *   assert w.toString() == "[1,2,3]"
     * }
     * </pre>

     * @param args an array of values
     * @return a list of values
     */
    Object json(Object... args) throws IOException {
        json.call(args)
    }

    /**
     * A collection and closure passed to a JSON builder will create a root JSON array applying
     * the closure to each object in the collection
     * <p>
     * Example:
     * <pre class="groovyTestCase">
     * class Author {
     *      String name
     * }
     * def authors = [new Author (name: "Guillaume"), new Author (name: "Jochen"), new Author (name: "Paul")]
     *
     * new StringWriter().with { w -&gt;
     *     def json = new groovy.json.StreamingJsonBuilder(w)
     *     json authors, { Author author -&gt;
     *         name author.name
     *     }
     *
     *     assert w.toString() == '[{"name":"Guillaume"},{"name":"Jochen"},{"name":"Paul"}]'
     * }
     * </pre>
     * @param coll a collection
     * @param c a closure used to convert the objects of coll
     */
    Object json(Iterable coll, @DelegatesTo(value = StreamingJsonBuilder.StreamingJsonDelegate, strategy = Closure.DELEGATE_FIRST) Closure c) throws IOException {
        json.call(coll, c)
    }

    /**
     * A closure passed to a JSON builder will create a root JSON object
     * <p>
     * Example:
     * <pre class="groovyTestCase">
     * new StringWriter().with { w -&gt;
     *   def json = new groovy.json.StreamingJsonBuilder(w)
     *   json {
     *      name "Tim"
     *      age 39
     *   }
     *
     *   assert w.toString() == '{"name":"Tim","age":39}'
     * }
     * </pre>
     *
     * @param c a closure whose method call statements represent key / values of a JSON object
     */
    Object json(@DelegatesTo(value = StreamingJsonBuilder.StreamingJsonDelegate, strategy = Closure.DELEGATE_FIRST) Closure c) throws IOException {
        json.call(c)
    }

    /**
     * A name and a closure passed to a JSON builder will create a key with a JSON object
     * <p>
     * Example:
     * <pre class="groovyTestCase">
     * new StringWriter().with { w -&gt;
     *   def json = new groovy.json.StreamingJsonBuilder(w)
     *   json.person {
     *      name "Tim"
     *      age 39
     *   }
     *
     *   assert w.toString() == '{"person":{"name":"Tim","age":39}}'
     * }
     * </pre>
     *
     * @param name The key for the JSON object
     * @param c a closure whose method call statements represent key / values of a JSON object
     */
    void json(String name, @DelegatesTo(value = StreamingJsonBuilder.StreamingJsonDelegate, strategy = Closure.DELEGATE_FIRST) Closure c) throws IOException {
        json.call(name, c)
    }

    /**
     * A name, a collection and closure passed to a JSON builder will create a root JSON array applying
     * the closure to each object in the collection
     * <p>
     * Example:
     * <pre class="groovyTestCase">
     * class Author {
     *      String name
     * }
     * def authors = [new Author (name: "Guillaume"), new Author (name: "Jochen"), new Author (name: "Paul")]
     *
     * new StringWriter().with { w -&gt;
     *     def json = new groovy.json.StreamingJsonBuilder(w)
     *     json.people authors, { Author author -&gt;
     *         name author.name
     *     }
     *
     *     assert w.toString() == '{"people":[{"name":"Guillaume"},{"name":"Jochen"},{"name":"Paul"}]}'
     * }
     * </pre>
     * @param coll a collection
     * @param c a closure used to convert the objects of coll
     */
    void json(String name, Iterable coll, @DelegatesTo(value = StreamingJsonBuilder.StreamingJsonDelegate, strategy = Closure.DELEGATE_FIRST) Closure c) throws IOException {
        json.call(name, coll, c)
    }

    /**
     * If you use named arguments and a closure as last argument,
     * the key/value pairs of the map (as named arguments)
     * and the key/value pairs represented in the closure
     * will be merged together &mdash;
     * the closure properties overriding the map key/values
     * in case the same key is used.
     *
     * <pre class="groovyTestCase">
     * new StringWriter().with { w -&gt;
     *     def json = new groovy.json.StreamingJsonBuilder(w)
     *     json.person(name: "Tim", age: 35) { town "Manchester" }
     *
     *     assert w.toString() == '{"person":{"name":"Tim","age":35,"town":"Manchester"}}'
     * }
     * </pre>
     *
     * @param name The name of the JSON object
     * @param map The attributes of the JSON object
     * @param callable Additional attributes of the JSON object represented by the closure
     * @throws IOException
     */
    void json(String name, Map map, @DelegatesTo(value = StreamingJsonBuilder.StreamingJsonDelegate, strategy = Closure.DELEGATE_FIRST) Closure callable) throws IOException {
        json.call(name, map, callable)
    }
}

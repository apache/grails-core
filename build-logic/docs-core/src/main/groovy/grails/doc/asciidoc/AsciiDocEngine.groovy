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

package grails.doc.asciidoc

import groovy.transform.InheritConstructors

import org.asciidoctor.Asciidoctor
import org.asciidoctor.Attributes
import org.asciidoctor.Options
import org.asciidoctor.SafeMode
import org.radeox.api.engine.context.RenderContext

import grails.doc.DocEngine

import static org.asciidoctor.Asciidoctor.Factory.create

/**
 * A DocEngine implementation that uses Asciidoctor to render pages
 *
 * @author Graeme Rocher
 * @since 3.2.0
 */
@InheritConstructors
class AsciiDocEngine extends DocEngine {

    /**
     * The conversion option that holds the number of the guide section being rendered. A section that numbers
     * its headings with {@code :sectnums:} has them numbered within its own number: 3.1.1, 3.1.2 and so on.
     * It is an option rather than a document attribute because a page can set any attribute it does not get
     * from the publisher, and a page that is not a guide section, such as a reference page, gets none.
     */
    static final String SECTION_NUMBER_OPTION = 'guide_section_number'

    Asciidoctor asciidoctor = createAsciidoctor()
    Map attributes = [
        'imagesdir': '../img',
        'source-highlighter': 'coderay',
        'icons': 'font',
        // Each guide section is rendered on its own, so its first heading sits at the depth the section
        // occupies in the table of contents rather than at level 1. Rendering it as a fragment stops
        // Asciidoctor warning about that, while headings nested inside the section are still checked.
        'fragment': ''
    ]
    @Override
    String render(String content, RenderContext context) {
        Attributes attrs = Attributes.builder().build()
        attrs.setAttributes(attributes)

        def optionsBuilder = Options.builder()
            .standalone(false)
            .attributes(attrs)

        Object sectionNumber = context?.get(SECTION_NUMBER)
        if (sectionNumber) {
            optionsBuilder.option(SECTION_NUMBER_OPTION, sectionNumber.toString())
        }

        if (attributes.containsKey('safe')) {
            optionsBuilder.safe(SafeMode.valueOf(attributes.get('safe').toString()))
        }
        asciidoctor.convert(content, optionsBuilder.build())
    }

    private static Asciidoctor createAsciidoctor() {
        Asciidoctor asciidoctor = create()
        AsciiDocEngine.getResourceAsStream('guide_section_numbers.rb').withCloseable { InputStream script ->
            asciidoctor.rubyExtensionRegistry().loadClass(script).treeprocessor('GuideSectionNumbers')
        }
        asciidoctor
    }
}

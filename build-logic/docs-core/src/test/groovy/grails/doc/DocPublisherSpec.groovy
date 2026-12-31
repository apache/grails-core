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
package grails.doc

import org.apache.commons.logging.Log

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir

class DocPublisherSpec extends Specification {

    @Shared
    @TempDir
    File workspace

    @Shared
    File guideDir

    @Shared
    File referenceDir

    @TempDir
    File loggingWorkspace

    void setupSpec() {
        File sourceDir = new File(workspace, 'src')
        File guideSourceDir = new File(sourceDir, 'guide')
        new File(guideSourceDir, 'second').mkdirs()
        new File(guideSourceDir, 'fourth').mkdirs()
        new File(guideSourceDir, 'toc.yml').text = '''\
            first: First
            second:
              title: Second
              secondChild: Second Child
              numberedChild: Numbered Child
            third: Third
            fourth:
              title: Fourth
              fourthChild: Fourth Child
              numberedAppendix: Numbered Appendix
              plainAppendix: Plain Appendix
              titledAppendix: Titled Appendix
              shortReference: Short Reference
              fullReference: Full Reference
              titledReference: Titled Reference
              attributeNumber: Attribute Number
            '''.stripIndent()
        new File(guideSourceDir, 'first.adoc').text = '''\
            [[localAnchor]]
            Links: <<second>>, <<secondChild>>, <<customAnchor,an anchor>>, <<sharedAnchor,a shared anchor>>,
            <<localAnchor,a local anchor>> and <<missingAnchor,a missing anchor>>.
            '''.stripIndent()
        new File(guideSourceDir, 'second.adoc').text = '''\
            [[customAnchor]]
            An anchored paragraph.

            [[sharedAnchor]]
            The first chapter defining this anchor.
            '''.stripIndent()
        new File(guideSourceDir, 'second/secondChild.adoc').text = '''\
            [[childAnchor]]
            Links: <<customAnchor,an anchor in its chapter>>, <<third>>, <<childAnchor,an anchor on this page>>
            and <<missingAnchor,a missing anchor>>.

            Paths: link:../ref/Tags/example.html[a reference page], https://grails.apache.org[an external site]
            and image:diagram.png[a diagram].
            '''.stripIndent()
        new File(guideSourceDir, 'second/numberedChild.adoc').text = '''\
            === Unnumbered Introduction

            Written before the numbering is turned on.

            :sectnums:

            === First Release

            ==== First Entry

            ===== Required Actions

            ==== Second Entry

            === Second Release

            ==== Only Entry
            '''.stripIndent()
        new File(guideSourceDir, 'third.adoc').text = '''\
            [[sharedAnchor]]
            A later chapter defining the same anchor.
            '''.stripIndent()
        new File(guideSourceDir, 'fourth.adoc').text = '''\
            :sectnums:

            == Local Topic
            '''.stripIndent()
        new File(guideSourceDir, 'fourth/fourthChild.adoc').text = 'A sub-section of a chapter that numbers its headings.\n'
        new File(guideSourceDir, 'fourth/numberedAppendix.adoc').text = '''\
            :sectnums:
            :xrefstyle: short

            See <<numberedDetails>>.

            [appendix]
            [[numberedDetails]]
            == Numbered Details

            === Numbered Details Child
            '''.stripIndent()
        new File(guideSourceDir, 'fourth/plainAppendix.adoc').text = '''\
            :xrefstyle: short

            See <<plainDetails>>.

            [appendix]
            [[plainDetails]]
            == Plain Details

            === Plain Details Child
            '''.stripIndent()
        new File(guideSourceDir, 'fourth/titledAppendix.adoc').text = '''\
            :sectnums:

            See <<titledDetails>>.

            [appendix]
            [[titledDetails]]
            == Titled Details

            === Titled Details Child
            '''.stripIndent()
        new File(guideSourceDir, 'fourth/shortReference.adoc').text = '''\
            :sectnums:
            :xrefstyle: short

            [[shortTarget]]
            == Short Target

            == Based on <<shortTarget>>

            See <<shortTarget>>.
            '''.stripIndent()
        new File(guideSourceDir, 'fourth/fullReference.adoc').text = '''\
            :sectnums:
            :xrefstyle: full

            [[fullTarget]]
            == Full Target

            == Based on <<fullTarget>>

            See <<fullTarget>>.
            '''.stripIndent()
        new File(guideSourceDir, 'fourth/titledReference.adoc').text = '''\
            :sectnums:

            [[titledTarget]]
            == Titled Target

            == Based on <<titledTarget>>

            See <<titledTarget>>.
            '''.stripIndent()
        new File(guideSourceDir, 'fourth/attributeNumber.adoc').text = '''\
            :sectnums:
            :guide-section-number: 7.4

            == Attribute Heading
            '''.stripIndent()

        File referenceSourceDir = new File(sourceDir, 'ref/Tags')
        referenceSourceDir.mkdirs()
        new File(sourceDir, 'ref/Tags.adoc').text = 'See <<third>>.\n'
        new File(referenceSourceDir, 'numbered.adoc').text = '''\
            :sectnums:

            === Reference Heading
            '''.stripIndent()
        new File(referenceSourceDir, 'numberedWithAttribute.adoc').text = '''\
            :sectnums:
            :guide-section-number: 7.4

            === Reference Heading
            '''.stripIndent()
        new File(referenceSourceDir, 'example.adoc').text = '''\
            [[referenceAnchor]]
            Links: <<customAnchor,an anchor>>, <<secondChild>>, <<referenceAnchor,an anchor on this page>>
            and <<missingAnchor,a missing anchor>>.
            '''.stripIndent()

        File targetDir = new File(workspace, 'guide-output')
        File workDir = new File(workspace, 'work')
        workDir.mkdirs()
        Properties engineProperties = new Properties()
        engineProperties.setProperty('title', 'Publisher Guide')
        DocPublisher publisher = new DocPublisher(sourceDir, targetDir)
        publisher.asciidoc = true
        publisher.workDir = workDir
        publisher.version = '1.2.3'
        publisher.engineProperties = engineProperties
        publisher.publish()
        guideDir = new File(targetDir, 'guide')
        referenceDir = new File(targetDir, 'ref')
    }

    void 'points a cross reference on a chapter page at the chapter page that defines its target'() {
        when:
        String first = new File(guideDir, 'first.html').text

        then: 'references to another chapter lead to that chapter page'
        first.contains('href="second.html#second"')
        first.contains('href="second.html#secondChild"')
        first.contains('href="second.html#customAnchor"')

        and: 'an anchor defined in several chapters leads to the first, as in the single-page guide'
        first.contains('href="second.html#sharedAnchor"')
        !first.contains('href="third.html#sharedAnchor"')

        and: 'references within the page, and to anchors no page defines, are left alone'
        first.contains('href="#localAnchor"')
        first.contains('href="#missingAnchor"')
    }

    void 'resolves the relative paths on a sub-section page from its own directory'() {
        when:
        String second = new File(guideDir, 'second.html').text
        String secondChild = new File(guideDir, 'pages/secondChild.html').text

        then: 'the chapter page holds the content with paths relative to the guide directory'
        second.contains('href="../ref/Tags/example.html"')
        second.contains('src="../img/diagram.png"')

        and: 'the sub-section page, one directory deeper, holds the same content one more level up'
        secondChild.contains('href="../../ref/Tags/example.html"')
        secondChild.contains('src="../../img/diagram.png"')
        !secondChild.contains('href="../ref/Tags/example.html"')

        and: 'its stylesheets and scripts come from the same place as on the chapter page'
        second.contains('href="../css/main.css"')
        secondChild.contains('href="../../css/main.css"')
        secondChild.contains('src="../../js/docs.js"')

        and: 'URLs with a scheme are left alone'
        secondChild.contains('href="https://grails.apache.org"')
    }

    void 'points a cross reference on a sub-section page at the chapter page that defines its target'() {
        when:
        String secondChild = new File(guideDir, 'pages/secondChild.html').text

        then: 'references outside the sub-section lead to the chapter page, one directory up'
        secondChild.contains('href="../second.html#customAnchor"')
        secondChild.contains('href="../third.html#third"')

        and: 'references within the page, and to anchors no page defines, are left alone'
        secondChild.contains('href="#childAnchor"')
        secondChild.contains('href="#missingAnchor"')
    }

    void 'points a cross reference on a reference page at the guide chapter page that defines its target'() {
        when:
        String example = new File(referenceDir, 'Tags/example.html').text
        String usage = new File(referenceDir, 'Tags/Usage.html').text

        then: 'references to the guide lead to its chapter pages'
        example.contains('href="../../guide/second.html#customAnchor"')
        example.contains('href="../../guide/second.html#secondChild"')
        usage.contains('href="../../guide/third.html#third"')

        and: 'references within the page, and to anchors no page defines, are left alone'
        example.contains('href="#referenceAnchor"')
        example.contains('href="#missingAnchor"')
    }

    void 'keeps cross references in the single-page guide on that page'() {
        when:
        String single = new File(guideDir, 'single.html').text

        then: 'the single-page guide holds every target, so its links stay fragments'
        single.contains('href="#second"')
        single.contains('href="#customAnchor"')
        !single.contains('href="second.html#')
    }

    void 'numbers the headings of a section that sets sectnums within the section number on #page'() {
        when:
        String html = new File(guideDir, page).text

        then: 'a heading before the numbering is turned on stays unnumbered'
        html.contains('<h3 id="_unnumbered_introduction">Unnumbered Introduction</h3>')

        and: 'the numbered headings are numbered within section 2.2, and the ones below them within theirs'
        html.contains('<h3 id="_first_release">2.2.1. First Release</h3>')
        html.contains('<h4 id="_first_entry">2.2.1.1. First Entry</h4>')
        html.contains('<h4 id="_second_entry">2.2.1.2. Second Entry</h4>')
        html.contains('<h3 id="_second_release">2.2.2. Second Release</h3>')
        html.contains('<h4 id="_only_entry">2.2.2.1. Only Entry</h4>')

        and: 'a heading deeper than Asciidoctor numbers stays unnumbered'
        html.contains('<h5 id="_required_actions">Required Actions</h5>')

        where: 'a section is rendered once, and its chapter page and the single-page guide hold the same HTML, so the other sections are checked on their own page'
        page << ['pages/numberedChild.html', 'second.html', 'single.html']
    }

    void 'numbers the headings of a section that sets guide-section-number itself within the number the publisher gives it'() {
        when:
        String html = new File(guideDir, 'pages/attributeNumber.html').text

        then: 'the page cannot change the number of its section'
        html.contains('<h2 id="_attribute_heading">4.8.1. Attribute Heading</h2>')
    }

    void 'numbers the headings of the reference page #page that sets sectnums without a section number'() {
        when:
        String html = new File(referenceDir, page).text

        then: 'a reference page is not a guide section, so neither the number of the last section rendered nor a number the page sets itself is used'
        html.contains('<h3 id="_reference_heading">1. Reference Heading</h3>')

        where: 'the page does not set guide-section-number, and sets it'
        page << ['Tags/numbered.html', 'Tags/numberedWithAttribute.html']
    }

    void 'keeps the letter Asciidoctor gives the appendix of #section'() {
        when:
        String html = new File(guideDir, "pages/${section}.html").text

        then: 'the appendix, the reference to it and the heading below it read as they do without a section number'
        html.contains(appendix)
        html.contains(reference)
        html.contains(child)

        where: 'the sections number their headings with references showing numbers, do not number them, and number them with references showing titles'
        [section, appendix, reference, child] << [
            ['numberedAppendix',
             '<h2 id="numberedDetails">Appendix A: Numbered Details</h2>',
             '<p>See <a href="#numberedDetails">Appendix A</a>.</p>',
             '<h3 id="_numbered_details_child">A.1. Numbered Details Child</h3>'],
            ['plainAppendix',
             '<h2 id="plainDetails">Appendix A: Plain Details</h2>',
             '<p>See <a href="#plainDetails">Appendix A</a>.</p>',
             '<h3 id="_plain_details_child">Plain Details Child</h3>'],
            ['titledAppendix',
             '<h2 id="titledDetails">Appendix A: Titled Details</h2>',
             '<p>See <a href="#titledDetails">Titled Details</a>.</p>',
             '<h3 id="_titled_details_child">A.1. Titled Details Child</h3>'],
        ]
    }

    void 'keeps in a heading of #section the number its reference had before the section number was added'() {
        when:
        String html = new File(guideDir, "pages/${section}.html").text

        then: 'the referenced heading and a reference to it in a paragraph are numbered within section 4'
        html.contains(target)
        html.contains(reference)

        and: 'a known limitation: Asciidoctor converts a heading without an id of its own while it parses the page, to make the id, before the section number is added'
        html.contains(heading)

        where: 'the sections show the number, the number and the title, and the title in references'
        [section, target, heading, reference] << [
            ['shortReference',
             '<h2 id="shortTarget">4.5.1. Short Target</h2>',
             '<h2 id="_based_on_section_1">4.5.2. Based on <a href="#shortTarget">Section 1</a></h2>',
             '<p>See <a href="#shortTarget">Section 4.5.1</a>.</p>'],
            ['fullReference',
             '<h2 id="fullTarget">4.6.1. Full Target</h2>',
             '<h2 id="_based_on_section_1_full_target">4.6.2. Based on <a href="#fullTarget">Section 1, &#8220;Full Target&#8221;</a></h2>',
             '<p>See <a href="#fullTarget">Section 4.6.1, &#8220;Full Target&#8221;</a>.</p>'],
            ['titledReference',
             '<h2 id="titledTarget">4.7.1. Titled Target</h2>',
             '<h2 id="_based_on_titled_target">4.7.2. Based on <a href="#titledTarget">Titled Target</a></h2>',
             '<p>See <a href="#titledTarget">Titled Target</a>.</p>'],
        ]
    }

    void 'numbers the first numbered heading of a section that has sub-sections like its first sub-section on #page'() {
        when:
        String html = new File(guideDir, page).text

        then: 'a known limitation: the headings of a section and its sub-sections are numbered separately'
        html.contains('<h2 id="_local_topic">4.1. Local Topic</h2>')
        html.contains('<h2 id="fourthChild">4.1 Fourth Child</h2>')

        where:
        page << ['fourth.html', 'single.html']
    }

    void 'logs the pages it renders as progress, and warns only about the guide files no section uses'() {
        given: 'a guide whose sections include files through an attribute, as the guide does, and through another included file'
        final sourceDir = new File(loggingWorkspace, 'src')
        write(sourceDir, 'guide/toc.yml', '''\
            first: First
            second: Second
            third: Third
            '''.stripIndent())
        write(sourceDir, 'guide/first.adoc', 'include::{partsDir}/first.adoc[]')
        write(sourceDir, 'guide/parts/first.adoc', 'include::nested.adoc[]')
        write(sourceDir, 'guide/parts/nested.adoc', 'Nested content')
        write(sourceDir, 'guide/second.adoc', 'include::{partsDir}/shared.adoc[leveloffset=+1]')

        and: 'an included file that includes a URI, which read as a path would name a file that no section includes'
        write(sourceDir, 'guide/parts/shared.adoc', '''\
            Shared content

            include::https://../../unused.adoc[]
            '''.stripIndent())

        and: 'a section that includes a file by a relative path, which Asciidoctor resolves against the working directory'
        write(sourceDir, 'guide/third.adoc', 'include::third/part.adoc[]')
        write(sourceDir, 'guide/third/part.adoc', 'Content a section includes by a relative path')

        and: 'a file that no section includes, and a file that only that file includes'
        write(sourceDir, 'guide/unused.adoc', 'include::unused/part.adoc[]')
        write(sourceDir, 'guide/unused/part.adoc', 'Content only an unused file includes')

        and: 'a reference section'
        write(sourceDir, 'ref/Tags.adoc', 'The tags')
        write(sourceDir, 'ref/Tags/example.adoc', 'An example tag')

        and: 'a log that records the messages'
        final warnings = []
        final infos = []
        final log = [warn: { Object message -> warnings << message.toString() }, info: { Object message -> infos << message.toString() }] as Log

        when:
        final publisher = new DocPublisher(sourceDir, new File(loggingWorkspace, 'output'), log)
        publisher.asciidoc = true
        publisher.workDir = new File(loggingWorkspace, 'work').tap { mkdirs() }
        publisher.version = '1.2.3'
        publisher.engineProperties = new Properties().tap {
            setProperty('title', 'Logging Guide')
            // As the publishGuide task sets it, so that Asciidoctor reads the files a page includes
            setProperty('safe', 'UNSAFE')
            // A file, as the publishGuide task passes the paths it is given
            put('partsDir', new File(sourceDir, 'guide/parts'))
        }
        publisher.publish()

        then: 'each page it renders is logged as progress'
        infos.containsAll(['first.adoc', 'second.adoc', 'Tags.adoc', 'example.adoc'].collect { "Rendering document file $it".toString() })

        and: 'the pages show what their sections include through an attribute, also through another included file'
        final pagesDir = new File(loggingWorkspace, 'output/guide')
        new File(pagesDir, 'first.html').text.contains('Nested content')
        new File(pagesDir, 'second.html').text.contains('Shared content')

        and: 'a page does not show the file its section includes by a relative path'
        !new File(pagesDir, 'third.html').text.contains('Content a section includes by a relative path')

        and: 'the single page shows the same'
        final single = new File(pagesDir, 'single.html').text
        single.contains('Nested content')
        single.contains('Shared content')
        !single.contains('Content a section includes by a relative path')

        and: 'only the files that no page of the guide includes are reported as missing from the table of contents'
        warnings as Set == [
            "No TOC entry found for 'third/part.adoc'",
            "No TOC entry found for 'unused.adoc'",
            "No TOC entry found for 'unused/part.adoc'"
        ] as Set
    }

    private static void write(File dir, String path, String text) {
        final file = new File(dir, path)
        file.parentFile.mkdirs()
        file.text = text + '\n'
    }
}

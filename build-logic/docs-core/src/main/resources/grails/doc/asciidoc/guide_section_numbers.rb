#  Licensed to the Apache Software Foundation (ASF) under one
#  or more contributor license agreements.  See the NOTICE file
#  distributed with this work for additional information
#  regarding copyright ownership.  The ASF licenses this file
#  to you under the Apache License, Version 2.0 (the
#  "License"); you may not use this file except in compliance
#  with the License.  You may obtain a copy of the License at
#
#    https://www.apache.org/licenses/LICENSE-2.0
#
#  Unless required by applicable law or agreed to in writing,
#  software distributed under the License is distributed on an
#  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
#  KIND, either express or implied.  See the License for the
#  specific language governing permissions and limitations
#  under the License.

# Numbers the headings of a guide section within the section's own number. Each guide section is rendered as a
# document of its own, so when it sets :sectnums:, Asciidoctor numbers its first numbered heading 1, whatever the
# section's place in the guide. The guide publisher passes that place in the guide_section_number option of the
# conversion, such as 3.1, and this puts it in front of the number of each numbered top-level heading. Asciidoctor
# builds the number of a nested heading on its parent's, so the thirteenth heading under the first heading of
# section 3.1 is 3.1.1.13. A page cannot set an option, so a page the publisher gives no number, such as a
# reference page, keeps the numbers Asciidoctor gives it.
#
# An appendix keeps the letter Asciidoctor gives it. Asciidoctor writes that letter into the appendix's caption,
# Appendix A, while it parses the document, before this runs, and an appendix is the only section it gives a caption,
# so a number put in front of the letter here would show in the references to the appendix and in the headings below
# it, but not in the appendix's own heading.
#
# Asciidoctor's Java API cannot set a section's number, so this is written against its Ruby API.
class GuideSectionNumbers < Asciidoctor::Extensions::Treeprocessor
  def process document
    if (section_number = document.options[:guide_section_number])
      document.sections.each do |section|
        section.numeral = %(#{section_number}.#{section.numeral}) if section.numbered && !section.caption
      end
    end
    nil
  end
end

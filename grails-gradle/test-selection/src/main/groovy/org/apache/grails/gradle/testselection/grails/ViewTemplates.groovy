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
package org.apache.grails.gradle.testselection.grails

import java.util.regex.Matcher
import java.util.regex.Pattern

import groovy.io.FileType
import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.layout.DirKind
import org.apache.grails.gradle.testselection.layout.DirMatch
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import org.apache.grails.gradle.testselection.selection.ChangedFile

/**
 * Follows a changed GSP template to the views and classes that render it, so a template under one controller's views
 * directory that other screens share ({@code views/account/_search.gsp} on an activity report) selects those screens'
 * tests too, not only its own directory's.
 *
 * <p>Only absolute references count ({@code template="/account/search"} in a GSP,
 * {@code render(template: '/account/search')} in a controller or tag library): a relative reference resolves in the
 * referencing view's own directory, and that directory's controller rule already covers it. A reference built at
 * runtime cannot be followed.</p>
 */
@CompileStatic
class ViewTemplates {

    private static final List<String> SOURCE_EXTENSIONS = ['.gsp', '.groovy', '.java'].asImmutable()

    private static final Pattern TEMPLATE = Pattern.compile('((?:[^/]+/)*)_([^/]+)\\.gsp')

    /**
     * Adds a synthetic modification, carrying the template in {@link ChangedFile#via}, for every view under a views
     * directory and every main source of the layout that renders a changed template, transitively: a template rendered
     * by another template reaches that one's consumers. A consumer the change set already lists is not added again.
     *
     * @param rootDir the build's root directory, which the layout's directories and the changed paths are relative to
     */
    static List<ChangedFile> expand(File rootDir, BuildLayout layout, List<ChangedFile> changes) {
        Deque<ChangedFile> templates = new ArrayDeque<>(changes.findAll { ChangedFile c -> templatePath(layout, c.path) })
        if (templates.isEmpty()) {
            return changes
        }
        Map<String, String> sources = sources(rootDir, layout)
        List<ChangedFile> out = new ArrayList<>(changes)
        Set<String> seen = new HashSet<>(changes*.path)
        while (!templates.isEmpty()) {
            ChangedFile template = templates.poll()
            consumers(sources, templatePath(layout, template.path)).each { String consumer ->
                if (seen.add(consumer)) {
                    ChangedFile change = new ChangedFile(status: ChangedFile.MODIFIED, path: consumer, via: template.path)
                    out.add(change)
                    if (templatePath(layout, consumer)) {
                        templates.add(change)
                    }
                }
            }
        }
        out
    }

    /** The path a GSP template under a views directory of the layout is rendered by, or null for anything else. */
    static String templatePath(BuildLayout layout, String path) {
        DirMatch match = layout.find(path, DirKind.VIEWS)
        match == null ? null : templatePath(match)
    }

    /**
     * The path a GSP template is rendered by: {@code account/_search.gsp} below a views directory is
     * {@code /account/search}. Null for anything but a GSP template under a views directory.
     */
    static String templatePath(DirMatch match) {
        if (match.kind != DirKind.VIEWS) {
            return null
        }
        Matcher m = TEMPLATE.matcher(match.relativePath)
        m.matches() ? '/' + m.group(1) + m.group(2) : null
    }

    /** The paths (relative to the root) of the sources that reference the template by its absolute path. */
    static List<String> consumers(Map<String, String> sources, String templatePath) {
        Pattern ref = Pattern.compile(/template\s*[:=]\s*["']/ + Pattern.quote(templatePath) + /["']/)
        sources.findAll { String path, String text -> ref.matcher(text).find() }.keySet().sort()
    }

    /** Every GSP, Groovy and Java file under a views or main source directory of the layout, path relative to the root to its text. */
    static Map<String, String> sources(File rootDir, BuildLayout layout) {
        Map<String, String> sources = new TreeMap<>()
        for (ProjectLayout project : layout.projects) {
            for (String dir : project.viewsDirs + project.sourceDirs) {
                File root = new File(rootDir, BuildLayout.normalize(dir))
                if (!root.directory) {
                    continue
                }
                root.eachFileRecurse(FileType.FILES) { File f ->
                    if (SOURCE_EXTENSIONS.any { String extension -> f.name.endsWith(extension) }) {
                        sources.put(rootDir.toPath().relativize(f.toPath()).toString().replace(File.separatorChar, '/' as char), f.getText('UTF-8'))
                    }
                }
            }
        }
        sources
    }
}

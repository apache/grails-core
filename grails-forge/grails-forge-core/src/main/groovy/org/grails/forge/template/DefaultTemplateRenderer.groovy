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
package org.grails.forge.template

import groovy.transform.CompileStatic
import org.grails.forge.io.OutputHandler
import java.util.regex.Matcher
import java.util.regex.Pattern

@CompileStatic
class DefaultTemplateRenderer implements TemplateRenderer {

    private final Map<String, String> replacements
    private final OutputHandler outputHandler

    DefaultTemplateRenderer(Map<String, String> pathReplacements,
                                   OutputHandler outputHandler) {
        this.replacements = pathReplacements
        this.outputHandler = outputHandler
    }

    RenderResult render(Template template, boolean force) {
        String path = replaceVariables(template.getPath(), replacements)
        if (outputHandler.exists(path) && !force) {
            return RenderResult.skipped(path)
        }
        try {
            outputHandler.write(path, template)
            return RenderResult.success(path)
        } catch (IOException e) {
            return RenderResult.error(path, e)
        }
    }

    protected String replaceVariables(String path, Map<String, String> replacements) {
        return resolvePath(path, replacements)
    }

    /**
     * The path a template is written to: its path with each placeholder, such as {@code {packagePath}},
     * replaced by its value. A placeholder without a value is kept as it is.
     *
     * @param path the path of a template
     * @param replacements the values of the placeholders, see {@link org.grails.forge.application.Project#getProperties()}
     * @since 10.0
     */
    static String resolvePath(String path, Map<String, String> replacements) {
        Pattern pattern = Pattern.compile('\\{(.+?)\\}')
        Matcher matcher = pattern.matcher(path)
        StringBuilder builder = new StringBuilder()
        int i = 0
        while (matcher.find()) {
            String replacement = replacements.get(matcher.group(1))
            builder.append(path, i, matcher.start())
            if (replacement == null) {
                builder.append(matcher.group(0))
            } else {
                builder.append(replacement)
            }
            i = matcher.end()
        }
        builder.append(path.substring(i))
        return builder.toString()
    }

    @Override
    void close() throws IOException {
        outputHandler.close()
    }
}

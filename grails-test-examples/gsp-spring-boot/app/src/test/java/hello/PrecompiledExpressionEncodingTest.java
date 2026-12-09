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
package hello;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A view compiled at build time encodes its expressions as HTML once the application asks for it:
 * the build compiles it with GSP's default, the HTML codec, and the setting makes that codec
 * available. The templates are out of reach, as in the packaged application.
 */
@SpringBootTest(classes = Application.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "spring.gsp.templateRoots=classpath:/templates", "grails.views.gsp.codecs.expression=html" })
class PrecompiledExpressionEncodingTest {

    @Value("${local.server.port}")
    int port;

    @Test
    void aPrecompiledViewWritesAnExpressionHtmlEncoded() throws Exception {
        String body = FormSubmission.submit(port, "<i>Ada</i>");

        assertThat(body).contains("Congratulations &lt;i&gt;Ada&lt;/i&gt;!");
        assertThat(body).doesNotContain("<i>Ada</i>");
    }
}

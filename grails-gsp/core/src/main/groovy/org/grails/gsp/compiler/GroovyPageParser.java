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
package org.grails.gsp.compiler;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.codehaus.groovy.runtime.DefaultGroovyMethods;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import grails.config.ConfigMap;
import grails.io.IOUtils;
import grails.util.Environment;
import grails.util.GrailsStringUtils;
import org.grails.buffer.FastStringWriter;
import org.grails.buffer.StreamByteBuffer;
import org.grails.buffer.StreamCharBuffer;
import org.grails.gsp.CompileStaticGroovyPage;
import org.grails.gsp.GroovyPage;
import org.grails.gsp.ModelRecordingGroovyPage;
import org.grails.gsp.compiler.tags.GrailsTagRegistry;
import org.grails.gsp.compiler.tags.GroovyEachTag;
import org.grails.gsp.compiler.tags.GroovySyntaxTag;
import org.grails.io.support.SpringIOUtils;
import org.grails.taglib.GrailsTagException;
import org.grails.taglib.encoder.OutputEncodingSettings;

/**
 * NOTE: Based on work done by the GSP standalone project (https://gsp.dev.java.net/).
 * <p>
 * Parsing implementation for GSP files. This class is responsible for parsing .gsp extension files
 * and converting them to Groovy source code that extends the {@link GroovyPage} base class. It also gathers
 * taglib references and html parts (contants with no modification) and writes them to a separate file.
 * For improved debugging, line number references are also stored for easier exception tracing.
 *
 * @author Troy Heninger
 * @author Graeme Rocher
 * @author Lari Hotari
 */
public class GroovyPageParser implements Tokens {

    private static final Logger LOG = LoggerFactory.getLogger(GroovyPageParser.class);

    private static final Pattern PARA_BREAK = Pattern.compile(
            "/p>\\s*<p[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROW_BREAK = Pattern.compile(
            "((/td>\\s*</tr>\\s*<)?tr[^>]*>\\s*<)?td[^>]*>",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern PAGE_DIRECTIVE_PATTERN = Pattern.compile(
            "(\\w+)\\s*=\\s*(\"\"\"|\"(?!\"\")|'''|'(?!''))(.*?)\\2", Pattern.DOTALL);

    private static final String TAGLIB_DIRECTIVE = "taglib";

    private static final Pattern PRESCAN_PAGE_DIRECTIVE_PATTERN = Pattern.compile("<%@\\s*(?!" + TAGLIB_DIRECTIVE + " )(.*?)\\s*%>", Pattern.DOTALL);
    private static final Pattern PRESCAN_COMMENT_PATTERN = Pattern.compile("<%--.*?--%>|%\\{--.*?--}%", Pattern.DOTALL);
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s");
    private static final Pattern NON_WHITESPACE_PATTERN = Pattern.compile("\\S");
    private static final Pattern IMPORT_SEMICOLON_PATTERN = Pattern.compile(";");

    public static final String CONSTANT_NAME_JSP_TAGS = "JSP_TAGS";
    public static final String CONSTANT_NAME_CONTENT_TYPE = "CONTENT_TYPE";
    public static final String CONSTANT_NAME_SOURCE_CHECKSUM = "SOURCE_CHECKSUM";
    public static final String CONSTANT_NAME_EXPRESSION_CODEC = "EXPRESSION_CODEC";
    public static final String CONSTANT_NAME_STATIC_CODEC = "STATIC_CODEC";
    public static final String CONSTANT_NAME_OUT_CODEC = "OUT_CODEC";
    public static final String CONSTANT_NAME_TAGLIB_CODEC = "TAGLIB_CODEC";
    public static final String CONSTANT_NAME_COMPILE_STATIC_MODE = "COMPILE_STATIC_MODE";
    public static final String CONSTANT_NAME_MODEL_FIELDS_MODE = "MODEL_FIELDS_MODE";
    public static final String DEFAULT_ENCODING = "UTF-8";

    private static final String CHECKSUM_ALGORITHM = "SHA-256";

    private static final String MULTILINE_GROOVY_STRING_DOUBLEQUOTES = "\"\"\"";
    private static final String MULTILINE_GROOVY_STRING_SINGLEQUOTES = "'''";
    private static final String SET_TAG_NAME = "set";
    private static final String TYPE_ATTRIBUTE = "type";
    private static final String VAR_ATTRIBUTE = "var";

    public static final String MODEL_DIRECTIVE = "model";
    public static final String COMPILE_STATIC_DIRECTIVE = "compileStatic";
    public static final String TAGLIBS_DIRECTIVE = "taglibs";
    /**
     * The names the framework binds into every page, and the type each holds.
     *
     * <p>Written into the page rather than declared on the class it extends, because the page is
     * compiled with the application's classpath and that class is not: the flash scope and the web
     * request are declared in a module that depends on the one holding the page's base class, so
     * they can be named here and not there. A page declaring one of these in its model gets its own
     * declaration and none of this, which is what lets it choose a different type.</p>
     */
    private static final Map<String, String> FRAMEWORK_SUPPLIED_TYPES;

    static {
        Map<String, String> types = new LinkedHashMap<>();
        types.put("params", "grails.util.TypeConvertingMap");
        types.put("flash", "grails.web.mvc.FlashScope");
        types.put("request", "jakarta.servlet.http.HttpServletRequest");
        types.put("response", "jakarta.servlet.http.HttpServletResponse");
        types.put("session", "jakarta.servlet.http.HttpSession");
        types.put("application", "jakarta.servlet.ServletContext");
        types.put("servletContext", "jakarta.servlet.ServletContext");
        types.put("webRequest", "org.grails.web.servlet.mvc.GrailsWebRequest");
        types.put("controllerName", "java.lang.String");
        types.put("actionName", "java.lang.String");
        types.put("namespace", "java.lang.String");
        FRAMEWORK_SUPPLIED_TYPES = Collections.unmodifiableMap(types);
    }

    public static final List<String> DEFAULT_TAGLIB_NAMESPACES = Collections.unmodifiableList(Arrays.asList(new String[]{"g", "tmpl", "f", "asset", "plugin"}));

    private GroovyPageScanner scan;
    private GSPWriter out;
    private String className;
    private String packageName;
    private String sourceName; // last segment of the file name (eg- index.gsp)
    private boolean finalPass = false;
    private int tagIndex;
    private Map<Object, Object> tagContext;
    private Stack<TagMeta> tagMetaStack = new Stack<>();
    private GrailsTagRegistry tagRegistry = GrailsTagRegistry.getInstance();
    private Environment environment;
    private List<String> htmlParts = new ArrayList<>();
    private static GrailsLayoutPreprocessor grailsLayoutPreprocessor = new GrailsLayoutPreprocessor();

    Set<Integer> bodyVarsDefined = new HashSet<>();
    Map<Integer, String> attrsVarsMapDefinition = new HashMap<>();

    int closureLevel = 0;

    /*
     * Set to true when whitespace is currently being saved for later output if
     * the next tag isn't set to swallow it
     */
    private boolean currentlyBufferingWhitespace;

    /*
     * Set to true if the last output was not whitespace, so that we can detect
     * when a tag has illegal content before it
     */
    private boolean previousContentWasNonWhitespace;

    private StringBuffer whitespaceBuffer = new StringBuffer();

    private String contentType = DEFAULT_CONTENT_TYPE;
    private boolean doNextScan = true;
    private int state;
    private static final String DEFAULT_CONTENT_TYPE = "text/html;charset=UTF-8";
    private int constantCount = 0;
    private Map<String, Integer> constantsToNumbers = new HashMap<>();

    private final String pageName;
    public static final String[] DEFAULT_IMPORTS = {
        "grails.plugins.metadata.GrailsPlugin",
        "org.grails.gsp.compiler.transform.LineNumber",
        "org.grails.gsp.GroovyPage",
        "org.grails.web.taglib.*",
        "org.grails.taglib.GrailsTagException",
        "org.springframework.web.util.*",
        "grails.util.GrailsUtil"
    };
    public static final String CONFIG_PROPERTY_DEFAULT_CODEC = "grails.views.default.codec";
    public static final String CONFIG_PROPERTY_GSP_ENCODING = "grails.views.gsp.encoding";
    public static final String CONFIG_PROPERTY_GSP_KEEPGENERATED_DIR = "grails.views.gsp.keepgenerateddir";
    public static final String CONFIG_PROPERTY_GSP_GRAILS_LAYOUT_PREPROCESS = "grails.views.gsp.layout.preprocess";
    public static final String CONFIG_PROPERTY_GSP_COMPILESTATIC = "grails.views.gsp.compileStatic";
    public static final String CONFIG_PROPERTY_GSP_ALLOWED_TAGLIB_NAMESPACES = "grails.views.gsp.compileStaticConfig.taglibs";
    public static final String CONFIG_PROPERTY_GSP_COMPILESTATIC_STRICT = "grails.views.gsp.compileStaticConfig.strict";
    public static final String CONFIG_PROPERTY_GSP_CODECS = "grails.views.gsp.codecs";

    private static final String IMPORT_DIRECTIVE = "import";
    private static final String CONTENT_TYPE_DIRECTIVE = "contentType";
    public static final String CODEC_DIRECTIVE_POSTFIX = "Codec";
    private static final String EXPRESSION_CODEC_DIRECTIVE = OutputEncodingSettings.EXPRESSION_CODEC_NAME + CODEC_DIRECTIVE_POSTFIX;
    private static final String EXPRESSION_CODEC_DIRECTIVE_ALIAS = "default" + CODEC_DIRECTIVE_POSTFIX;
    private static final String STATIC_CODEC_DIRECTIVE = OutputEncodingSettings.STATIC_CODEC_NAME + CODEC_DIRECTIVE_POSTFIX;
    private static final String OUT_CODEC_DIRECTIVE = OutputEncodingSettings.OUT_CODEC_NAME + CODEC_DIRECTIVE_POSTFIX;
    private static final String TAGLIB_CODEC_DIRECTIVE = OutputEncodingSettings.TAGLIB_CODEC_NAME + CODEC_DIRECTIVE_POSTFIX;
    private static final String GRAILS_LAYOUT_PREPROCESS_DIRECTIVE = "grailsLayoutPreprocess";
    /**
     * The page directive by which a page asks that the lines holding only directives, scriptlets and
     * comments write nothing, for a page rendering text in which every line break counts.
     */
    private static final String TRIM_LOGIC_LINES_DIRECTIVE = "trimLogicLines";

    private String pluginAnnotation;
    public static final String GROOVY_SOURCE_CHAR_ENCODING = "UTF-8";
    private Map<String, String> jspTags = new HashMap<>();
    private String sourceChecksum;
    private boolean precompileMode;
    private Boolean compileStaticMode;
    private boolean modelFieldsMode;
    private boolean grailsLayoutPreprocessMode = false;
    private String expressionCodecDirectiveValue = OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.EXPRESSION_CODEC_NAME);
    private String outCodecDirectiveValue = OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.OUT_CODEC_NAME);
    private String staticCodecDirectiveValue = OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.STATIC_CODEC_NAME);
    private String taglibCodecDirectiveValue = OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.TAGLIB_CODEC_NAME);
    private String modelDirectiveValue;

    private boolean enableGrailsLayoutProcessing = true;
    private File keepGeneratedDirectory;
    private Set<String> allowedTaglibNamespaces = new LinkedHashSet<>(DEFAULT_TAGLIB_NAMESPACES);

    /**
     * The {@code var} and {@code status} attributes of the tags this page calls, which are the names
     * the page introduces for itself.
     */
    private final Set<String> pageScopeVariables = new LinkedHashSet<>();

    /**
     * The names a typed {@code g:set} has declared, one frame per block the page emits.
     *
     * <p>A later set assigns to a name an enclosing frame declared and declares one nothing did.
     * Frames rather than a flat set because two sibling blocks are two scopes: a name declared in one
     * is not in scope in the other, so assigning there would write to a variable that does not exist.
     */
    private final Deque<Set<String>> typedSetScopes = new ArrayDeque<>(
            Collections.singletonList(new LinkedHashSet<>()));

    /** Whether what a page never declared fails the compilation rather than resolving at render time. */
    private boolean compileStaticStrict;

    public String getContentType() {
        return contentType;
    }

    public int getCurrentOutputLineNumber() {
        return scan.getLineNumberForToken();
    }

    public Map<String, String> getJspTags() {
        return jspTags;
    }

    public void setKeepGeneratedDirectory(File keepGeneratedDirectory) {
        this.keepGeneratedDirectory = keepGeneratedDirectory;
    }

    public void setEnableGrailsLayoutProcessing(boolean enableGrailsLayoutProcessing) {
        this.enableGrailsLayoutProcessing = enableGrailsLayoutProcessing;
    }

    class TagMeta {
        String name;
        String namespace;
        Object instance;
        boolean isDynamic;
        boolean hasAttributes;
        String loopVariable;
        int lineNumber;
        boolean emptyTag;
        int tagIndex;
        boolean bufferMode = false;
        int bufferPartNumber = -1;

        @Override
        public String toString() {
            return "<" + namespace + ":" + name + ">";
        }
    }

    public GroovyPageParser(String name, String uri, String filename, InputStream in, String encoding, String expressionCodecName, ConfigMap configMap) throws IOException {
        this(name, uri, filename, readStream(in, encoding), expressionCodecName, configMap);
    }

    public GroovyPageParser(String name, String uri, String filename, String gspSource, ConfigMap configMap) throws IOException {
        this(name, uri, filename, gspSource, null, configMap);
    }

    public GroovyPageParser(String name, String uri, String filename, InputStream in, ConfigMap configMap) throws IOException {
        this(name, uri, filename, in, null, null, configMap);
    }

    public GroovyPageParser(String name, String uri, String filename, String gspSource, String expressionCodecName, ConfigMap configMap) throws IOException {
        this.expressionCodecDirectiveValue = expressionCodecName;
        if (expressionCodecDirectiveValue == null) {
            expressionCodecDirectiveValue = OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.EXPRESSION_CODEC_NAME);
        }

        if (configMap != null) {
            configure(configMap);
        }
        applyCompileStaticSystemProperty();

        Map<String, String> directives = parseDirectives(gspSource);
        if (GrailsStringUtils.toBoolean(directives.get(TRIM_LOGIC_LINES_DIRECTIVE))) {
            gspSource = LogicLineTrimmer.trim(gspSource);
        }
        if (isGrailsLayoutPreprocessingEnabled(directives.get(GRAILS_LAYOUT_PREPROCESS_DIRECTIVE))) {
            // GSP preprocessing for direct grails layout integration: replace head -> g:captureHead, title -> g:captureTitle, meta -> g:captureMeta, body -> g:captureBody
            gspSource = grailsLayoutPreprocessor.addGspGrailsLayoutCapturing(gspSource);
            grailsLayoutPreprocessMode = true;
        }
        collectPageScopeVariables(gspSource);
        scan = new GroovyPageScanner(gspSource, uri);
        pageName = uri;
        environment = Environment.getCurrent();
        makeName(name);
        makeSourceName(filename);
    }

    /**
     * Records the names this page introduces through the {@code var} and {@code status} attributes of
     * the tags it calls, so that a statically compiled page can read one without declaring it again.
     *
     * @param gspSource the page source
     */
    private void collectPageScopeVariables(String gspSource) {
        PageScopeVariableScanner.collect(gspSource, pageScopeVariables);
    }

    /**
     * Applies {@value #CONFIG_PROPERTY_GSP_COMPILESTATIC} where the build states it as a system
     * property rather than in configuration.
     *
     * <p>Pages are compiled in two places -- ahead of time by the build, and again while the
     * application runs and a page is changed -- and a build that asks for static compilation has to
     * reach both, or a page would compile one way while being developed and another way when
     * packaged. Stating it as a system property reaches both, under the same name it carries in
     * configuration.</p>
     *
     * <p>It is read after configuration and replaces it, for the same reason a system property
     * outranks {@code application.yml} in the running application: leaving the two paths disagreeing
     * about precedence would be worse than either order. A {@code compileStatic} page directive is
     * read afterwards and still decides for the page that carries it.</p>
     */
    private void applyCompileStaticSystemProperty() {
        String value = System.getProperty(CONFIG_PROPERTY_GSP_COMPILESTATIC);
        if (!GrailsStringUtils.isBlank(value)) {
            compileStaticMode = GrailsStringUtils.toBoolean(value.trim());
        }
        String strict = System.getProperty(CONFIG_PROPERTY_GSP_COMPILESTATIC_STRICT);
        if (!GrailsStringUtils.isBlank(strict)) {
            compileStaticStrict = GrailsStringUtils.toBoolean(strict.trim());
        }
    }

    /**
     * Configures the parser for the given Config map
     *
     * @param config The config map
     */
    private void configure(ConfigMap config) {
        compileStaticMode = config.getProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_COMPILESTATIC, Boolean.class);
        compileStaticStrict = config.getProperty(CONFIG_PROPERTY_GSP_COMPILESTATIC_STRICT, Boolean.class, Boolean.FALSE);

        Object allowedTagLibsConfigValue = config.getProperty(CONFIG_PROPERTY_GSP_ALLOWED_TAGLIB_NAMESPACES, Object.class);
        if (allowedTagLibsConfigValue instanceof Iterable) {
            for (Object val : ((Iterable) allowedTagLibsConfigValue)) {
                allowedTaglibNamespaces.add(String.valueOf(val).trim());
            }
        } else if (allowedTagLibsConfigValue instanceof CharSequence) {
            allowedTaglibNamespaces.addAll(Arrays.asList(allowedTagLibsConfigValue.toString().split("\\s*,\\s*")));
        }

        setEnableGrailsLayoutProcessing(
                config.getProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_GRAILS_LAYOUT_PREPROCESS, Boolean.class, true)
        );

        setExpressionCodecDirectiveValue(
                config.getProperty(OutputEncodingSettings.CONFIG_PROPERTY_GSP_CODECS + '.' + OutputEncodingSettings.EXPRESSION_CODEC_NAME, String.class,
                        config.getProperty(OutputEncodingSettings.CONFIG_PROPERTY_DEFAULT_CODEC, String.class, OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.EXPRESSION_CODEC_NAME)))
        );

        setStaticCodecDirectiveValue(
                config.getProperty(OutputEncodingSettings.CONFIG_PROPERTY_GSP_CODECS + '.' + OutputEncodingSettings.STATIC_CODEC_NAME, String.class, OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.STATIC_CODEC_NAME))
        );

        setTaglibCodecDirectiveValue(
                config.getProperty(OutputEncodingSettings.CONFIG_PROPERTY_GSP_CODECS + '.' + OutputEncodingSettings.TAGLIB_CODEC_NAME, String.class, OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.TAGLIB_CODEC_NAME))
        );

        setOutCodecDirectiveValue(
                config.getProperty(OutputEncodingSettings.CONFIG_PROPERTY_GSP_CODECS + '.' + OutputEncodingSettings.OUT_CODEC_NAME, String.class, OutputEncodingSettings.getDefaultValue(OutputEncodingSettings.OUT_CODEC_NAME))
        );

        Object keepDirObj = config.getProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_KEEPGENERATED_DIR, Object.class);
        if (keepDirObj instanceof File) {
            setKeepGeneratedDirectory((File) keepDirObj);
        } else if (keepDirObj != null) {
            setKeepGeneratedDirectory(new File(String.valueOf(keepDirObj)));
        }

    }

    private Map<String, String> parseDirectives(String gspSource) {
        Map<String, String> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        // strip gsp comments
        String input = PRESCAN_COMMENT_PATTERN.matcher(gspSource).replaceAll("");
        // find page directives
        Matcher m = PRESCAN_PAGE_DIRECTIVE_PATTERN.matcher(input);
        while (m.find()) {
            Matcher mat = PAGE_DIRECTIVE_PATTERN.matcher(m.group(1));
            while (mat.find()) {
                String name = mat.group(1);
                String value = mat.group(3).trim();
                // Match directPage: later settings replace earlier ones.
                result.put(name, value);
            }
        }
        return result;
    }

    private boolean isGrailsLayoutPreprocessingEnabled(String gspFilePreprocessDirective) {
        if (gspFilePreprocessDirective != null) {
            return GrailsStringUtils.toBoolean(gspFilePreprocessDirective.trim());
        }
        return enableGrailsLayoutProcessing;
    }

    public int[] getLineNumberMatrix() {
        return out.getLineNumbers();
    }

    public String getClassName() {
        return className;
    }

    public void setClassName(String className) {
        this.className = className;
    }

    public String getPackageName() {
        return packageName;
    }

    public void setPackageName(String packageName) {
        this.packageName = packageName;
    }

    public InputStream parse() {
        resolveKeepGeneratedDirectory();

        StreamCharBuffer streamBuffer = new StreamCharBuffer(1024);
        StreamByteBuffer byteOutputBuffer = new StreamByteBuffer(1024,
                StreamByteBuffer.ReadMode.RETAIN_AFTER_READING);

        try {
            streamBuffer.connectTo(new OutputStreamWriter(byteOutputBuffer.getOutputStream(),
                    GROOVY_SOURCE_CHAR_ENCODING), true);
        } catch (UnsupportedEncodingException e) {
            throw new RuntimeException("Grails cannot run unless your environment supports UTF-8!");
        }

        File keepGeneratedFile = null;
        Writer keepGeneratedWriter = null;
        if (keepGeneratedDirectory != null) {
            keepGeneratedFile = new File(keepGeneratedDirectory, className);
            try {
                keepGeneratedWriter = new OutputStreamWriter(
                        new FileOutputStream(keepGeneratedFile),
                        GROOVY_SOURCE_CHAR_ENCODING);
            } catch (IOException e) {
                LOG.warn("Cannot open keepgenerated file for writing. File's absolute path is '{}'", keepGeneratedFile.getAbsolutePath());
                keepGeneratedFile = null;
            }
            streamBuffer.connectTo(keepGeneratedWriter, true);
        }

        Writer target = streamBuffer.getWriter();
        try {
            generateGsp(target, false);
            return byteOutputBuffer.getInputStream();
        } finally {
            SpringIOUtils.closeQuietly(keepGeneratedWriter);
        }
    }

    private void resolveKeepGeneratedDirectory() {
        if (keepGeneratedDirectory != null && !keepGeneratedDirectory.isDirectory()) {
            LOG.warn("The directory specified with {} config parameter doesn't exist or isn't a readable directory. Absolute path: '{}' Keepgenerated will be disabled.", CONFIG_PROPERTY_GSP_KEEPGENERATED_DIR, keepGeneratedDirectory.getAbsolutePath());
            keepGeneratedDirectory = null;
        }
    }

    public void generateGsp(Writer target) {
        generateGsp(target, true);
    }

    public void generateGsp(Writer target, boolean precompileMode) {
        this.precompileMode = precompileMode;

        out = new GSPWriter(target, this);
        if (packageName != null && packageName.length() > 0) {
            out.println("package " + packageName);
            out.println();
        }
        page();
        finalPass = true;
        scan.reset();
        previousContentWasNonWhitespace = false;
        currentlyBufferingWhitespace = false;
        page();

        out.close();
        scan = null;
    }

    public void writeHtmlParts(File filename) throws IOException {
        DataOutputStream dataOut = null;
        try {
            dataOut = new DataOutputStream(new BufferedOutputStream(
                    new FileOutputStream(filename)));
            dataOut.writeInt(htmlParts.size());
            for (String part : htmlParts) {
                dataOut.writeUTF(part);
            }
        } finally {
            SpringIOUtils.closeQuietly(dataOut);
        }
    }

    public void writeLineNumbers(File filename) throws IOException {
        DataOutputStream dataOut = null;
        try {
            dataOut = new DataOutputStream(new BufferedOutputStream(
                    new FileOutputStream(filename)));
            int lineNumbersCount = out.getCurrentLineNumber() - 1;
            int[] lineNumbers = out.getLineNumbers();
            dataOut.writeInt(lineNumbersCount);
            for (int i = 0; i < lineNumbersCount; i++) {
                dataOut.writeInt(lineNumbers[i]);
            }
        } finally {
            SpringIOUtils.closeQuietly(dataOut);
        }
    }

    private void declare(boolean gsp) {
        String syntax = gsp ? "!{ ... }!" : "<%! ... %>";
        throw new GrailsTagException(
                "JSP-style declaration blocks (" + syntax + ") are not supported in Groovy Server Pages. " +
                "Use <% ... %> for scriptlet code or move logic to a controller or service.",
                pageName, getCurrentOutputLineNumber());
    }

    private void direct() {
        if (finalPass) {
            return;
        }

        String text = scan.getToken();
        text = text.trim();
        if (text.startsWith(TAGLIB_DIRECTIVE + " ")) {
            directJspTagLib(text);
        } else {
            directPage(text);
        }
    }

    private void directPage(String text) {

        text = text.trim();
        Matcher mat = PAGE_DIRECTIVE_PATTERN.matcher(text);
        Boolean compileStaticModeSetting = compileStaticMode;
        while (mat.find()) {
            String name = mat.group(1);
            String value = mat.group(3);
            if (name.equals(IMPORT_DIRECTIVE)) {
                pageImport(value);
            }
            if (name.equalsIgnoreCase(CONTENT_TYPE_DIRECTIVE)) {
                contentType(value);
            }
            if (name.equalsIgnoreCase(EXPRESSION_CODEC_DIRECTIVE)) {
                expressionCodecDirectiveValue = value.trim();
            }
            if (name.equalsIgnoreCase(EXPRESSION_CODEC_DIRECTIVE_ALIAS)) {
                expressionCodecDirectiveValue = value.trim();
            }
            if (name.equalsIgnoreCase(STATIC_CODEC_DIRECTIVE)) {
                staticCodecDirectiveValue = value.trim();
            }
            if (name.equalsIgnoreCase(OUT_CODEC_DIRECTIVE)) {
                outCodecDirectiveValue = value.trim();
            }
            if (name.equalsIgnoreCase(TAGLIB_CODEC_DIRECTIVE)) {
                taglibCodecDirectiveValue = value.trim();
            }
            if (name.equalsIgnoreCase(MODEL_DIRECTIVE)) {
                if (modelDirectiveValue != null) {
                    modelDirectiveValue += "\n" + value.trim();
                } else {
                    modelDirectiveValue = value.trim();
                }
                modelFieldsMode = true;
                if (compileStaticModeSetting == null) {
                    compileStaticModeSetting = true;
                }
            }
            if (name.equalsIgnoreCase(COMPILE_STATIC_DIRECTIVE)) {
                compileStaticModeSetting = GrailsStringUtils.toBoolean(value.trim());
            }
            if (name.equalsIgnoreCase(TAGLIBS_DIRECTIVE)) {
                allowedTaglibNamespaces.addAll(Arrays.asList(value.trim().split("\\s*,\\s*")));
            }
        }
        this.compileStaticMode = compileStaticModeSetting != null ? compileStaticModeSetting : false;
    }

    private void directJspTagLib(String text) {

        text = text.substring(TAGLIB_DIRECTIVE.length() + 1, text.length());
        Map<String, String> attrs = new LinkedHashMap<>();
        populateMapWithAttributes(attrs, text);

        String prefix = attrs.get("\"prefix\"");
        String uri = attrs.get("\"uri\"");

        if (uri != null && prefix != null) {

            final String namespace = prefix.substring(1, prefix.length() - 1);
            if (!GroovyPage.DEFAULT_NAMESPACE.equals(namespace)) {
                jspTags.put(namespace, uri.substring(1, uri.length() - 1));
            } else {
                LOG.error("You cannot override the default 'g' namespace with the directive <%@ taglib prefix=\"g\" %>. Please select another namespace.");
            }
        }
    }

    private void contentType(String value) {
        contentType = value;
    }

    private void scriptletExpr() {
        if (!finalPass) {
            return;
        }

        String token = scan.getToken();
        out.printlnToResponse(GroovyPage.OUT_STATEMENT, token.trim(), getLineNumberOfTrimmedToken(token));
    }

    private void expr() {
        if (!finalPass) return;

        String token = scan.getToken();
        int line = getLineNumberOfTrimmedToken(token);
        String text = getExpressionText(token.trim());
        if (text != null && text.length() > 2 && text.startsWith("(") && text.endsWith(")")) {
            out.printlnToResponse(GroovyPage.EXPRESSION_OUT_STATEMENT, text.substring(1, text.length() - 1), line);
        } else {
            out.printlnToResponse(GroovyPage.EXPRESSION_OUT_STATEMENT, text, line);
        }
    }

    /**
     * The line of the page that the text of the token starts on once the white space in front of it is
     * left out, as {@link String#trim()} leaves it out.
     */
    private int getLineNumberOfTrimmedToken(String token) {
        int line = getCurrentOutputLineNumber();
        for (int i = 0; i < token.length() && token.charAt(i) <= ' '; i++) {
            if (token.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /**
     * Returns an expression text for the given expression
     *
     * @param text The text
     * @return An expression text
     */
    public String getExpressionText(String text) {
        return getExpressionText(text, true);
    }

    public String getExpressionText(String text, boolean _safeDereference) {
        boolean safeDereference = false;
        if (text.endsWith("?")) {
            text = text.substring(0, text.length() - 1);
            safeDereference = _safeDereference;
        }
        if (!precompileMode && !isCompileStaticMode() &&
                (environment == Environment.DEVELOPMENT || environment == Environment.TEST) && !isLoopVariable(text)) {
            String escaped = escapeGroovy(text);
            text = "evaluate('" + escaped + "', " +
                    getCurrentOutputLineNumber() + ", it) { return " + text +
                    " }" + (safeDereference ? "?" : "");
        } else {
            // add extra parenthesis, see http://jira.codehaus.org/browse/GRAILS-4351
            // or GroovyPagesTemplateEngineTests.testForEachInProductionMode

            text = "(" + text + ")" + (safeDereference ? "?" : "");
        }
        return text;
    }

    // A local variable read cannot throw. Keep the diagnostic closure for property access
    // and other expressions, but avoid capturing a reference and a closure for every row.
    private boolean isLoopVariable(String text) {
        for (TagMeta tag : tagMetaStack) {
            if (text.equals(tag.loopVariable) && text.indexOf(',') < 0 && !"it".equals(text)) {
                return true;
            }
        }
        return false;
    }

    private String escapeGroovy(String text) {
        return text.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "\\r");
    }

    /**
     * Write to the outputstream ONLY if the string is not blank, else we hold
     * it back in case it is to be swallowed between tags
     */
    @SuppressWarnings("unused")
    private void bufferedPrintlnToResponse(String s) {
        if (currentlyBufferingWhitespace) {
            whitespaceBuffer.append(s);
        } else {
            flushTagBuffering();
            out.printlnToResponse(s);
        }
    }

    private void htmlPartPrintlnToResponse(int partNumber) {
        if (!tagMetaStack.isEmpty()) {
            TagMeta tm = tagMetaStack.peek();
            if (tm.bufferMode && tm.bufferPartNumber == -1) {
                tm.bufferPartNumber = partNumber;
                return;
            }
        }

        flushTagBuffering();

        htmlPartPrintlnRaw(partNumber);
    }

    private void htmlPartPrintlnRaw(int partNumber) {
        out.print("h(");
        out.print(String.valueOf(partNumber));
        out.print(")");
        out.println();
    }

    public void flushTagBuffering() {
        if (!tagMetaStack.isEmpty()) {
            TagMeta tm = tagMetaStack.peek();
            if (tm.bufferMode) {
                writeTagBodyStart(tm);
                if (tm.bufferPartNumber != -1) {
                    htmlPartPrintlnRaw(tm.bufferPartNumber);
                }
                tm.bufferMode = false;
            }
        }
    }

    private void html() {
        if (!finalPass) return;

        String text = scan.getToken();
        if (text.length() == 0) {
            return;
        }

        // A \${ the scanner left in the text is an escaped expression: render a literal ${
        text = text.replace("\\${", "${");

        // If we detect it is all whitespace, we need to keep it for later
        // If it is not whitespace, we need to flush any whitespace we do have
        boolean contentIsWhitespace = !NON_WHITESPACE_PATTERN.matcher(text).find();
        if (!contentIsWhitespace && currentlyBufferingWhitespace) {
            flushBufferedWhiteSpace();
        } else {
            currentlyBufferingWhitespace = contentIsWhitespace;
        }
        // We need to know if the last content output was not whitespace, for tag safety checks
        previousContentWasNonWhitespace = !contentIsWhitespace;

        if (currentlyBufferingWhitespace) {
            whitespaceBuffer.append(text);
        } else {
            appendHtmlPart(text);
        }
    }

    private void appendHtmlPart(String text) {
        // flush previous white space if any
        if (whitespaceBuffer.length() > 0) {
            if (text != null) {
                whitespaceBuffer.append(text);
            }
            text = whitespaceBuffer.toString();
            clearBufferedWhiteSpace();
        }

        // de-dupe constants
        Integer constantNumber = constantsToNumbers.get(text);
        if (constantNumber == null) {
            constantNumber = constantCount++;
            constantsToNumbers.put(text, constantNumber);
            htmlParts.add(text);
        }
        htmlPartPrintlnToResponse(constantNumber);
    }

    private void makeName(String uri) {
        String name;
        int slash = uri.lastIndexOf('/');
        if (slash > -1) {
            name = uri.substring(slash + 1);
            uri = uri.substring(0, (uri.length() - 1) - name.length());
            while (uri.endsWith("/")) {
                uri = uri.substring(0, uri.length() - 1);
            }
            slash = uri.lastIndexOf('/');
            if (slash > -1) {
                name = uri.substring(slash + 1) + '_' + name;
            }
        } else {
            name = uri;
        }
        StringBuilder buf = new StringBuilder(name.length());
        for (int ix = 0, ixz = name.length(); ix < ixz; ix++) {
            char c = name.charAt(ix);
            if (c < '0' || (c > '9' && c < '@') || (c > 'Z' && c < '_') ||
                    (c > '_' && c < 'a') || c > 'z') {
                c = '_';
            } else if (ix == 0 && c >= '0' && c <= '9') {
                c = '_';
            }
            buf.append(c);
        }
        className = buf.toString();
    }

    /**
     * find the simple name of this gsp
     *
     * @param filename the fully qualified file name
     */
    private void makeSourceName(String filename) {
        if (filename != null) {
            int lastSegmentStart = filename.lastIndexOf('/');
            if (lastSegmentStart == -1) {
                lastSegmentStart = filename.lastIndexOf('\\');
            }
            sourceName = filename.substring(lastSegmentStart + 1);
        } else {
            sourceName = className;
        }
    }

    private static boolean match(CharSequence pat, CharSequence text, int start) {
        int ix = start, ixz = text.length(), ixy = start + pat.length();
        if (ixz > ixy) {
            ixz = ixy;
        }
        if (pat.length() > ixz - start) {
            return false;
        }

        for (; ix < ixz; ix++) {
            if (Character.toLowerCase(text.charAt(ix)) != Character.toLowerCase(pat.charAt(ix - start))) {
                return false;
            }
        }
        return true;
    }

    private static int match(Pattern pat, CharSequence text, int start) {
        Matcher mat = pat.matcher(text);
        if (mat.find(start) && mat.start() == start) {
            return mat.end();
        }
        return 0;
    }

    private void page() {

        if (finalPass) {
            out.println();
            if (pluginAnnotation != null) {
                out.println(pluginAnnotation);
            }
            if (isCompileStaticMode()) {
                out.println("@groovy.transform.CompileStatic(extensions = ['" + GroovyPageTypeCheckingExtension.class.getName() + "'])");
                if (allowedTaglibNamespaces != null && !allowedTaglibNamespaces.isEmpty()) {
                    StringBuilder config = new StringBuilder("@")
                            .append(GroovyPageTypeCheckingConfig.class.getName())
                            .append("(taglibs = ['")
                            .append(DefaultGroovyMethods.join((Iterable) allowedTaglibNamespaces, "','"))
                            .append("']");
                    if (!pageScopeVariables.isEmpty()) {
                        config.append(", pageScopeVariables = ['")
                                .append(DefaultGroovyMethods.join((Iterable) pageScopeVariables, "','"))
                                .append("']");
                    }
                    // A page that declares its model has said what it is rendered with, so a name it
                    // did not declare is a mistake rather than something to defer. A page that
                    // declares nothing has said nothing, and is read the way a dynamic page reads it.
                    if (compileStaticStrict || modelFieldsMode) {
                        config.append(", strict = true");
                    }
                    out.println(config.append(')').toString());
                }
            }
            out.print("class ");
            out.print(className);
            out.print(" extends ");
            out.print(resolveGspSuperClassName());
            out.println(" {");
            if (modelDirectiveValue != null) {
                out.println("// start model fields");
                out.println(modelDirectiveValue);
                out.println("// end model fields");
            }
            writeFrameworkSuppliedAccessors();
            out.println("public String getGroovyPageFileName() { \"" +
                    pageName.replaceAll("\\\\", "/") + "\" }");
            out.println("public Object run() {");
            /*
            out.println("def params = binding.params");
            out.println("def request = binding.request");
            out.println("def flash = binding.flash");
            out.println("def response = binding.response");
            */
            out.println("Writer " + GroovyPage.OUT + " = getOut()");
            out.println("Writer " + GroovyPage.EXPRESSION_OUT + " = getExpressionOut()");
            //out.println("JspTagLib jspTag");
        }

        loop:
        for (; ; ) {
            if (doNextScan) {
                state = scan.nextToken();
            } else {
                doNextScan = true;
            }

            // Flush any buffered whitespace if there's not a possibility of more whitespace
            // or a new tag which will handle flushing as necessary
            if ((state != GSTART_TAG) && (state != HTML)) {
                flushBufferedWhiteSpace();
                previousContentWasNonWhitespace = false; // well, we don't know
            }

            switch (state) {
                case EOF:
                    break loop;
                case HTML:
                    html();
                    break;
                case JEXPR:
                    scriptletExpr();
                    break;
                case JSCRIPT:
                    script(false);
                    break;
                case JDIRECT:
                    direct();
                    break;
                case JDECLAR:
                    declare(false);
                    break;
                case GEXPR:
                    expr();
                    break;
                case GSCRIPT:
                    script(true);
                    break;
                case GDIRECT:
                    direct();
                    break;
                case GDECLAR:
                    declare(true);
                    break;
                case GSTART_TAG:
                    startTag();
                    break;
                case GEND_EMPTY_TAG:
                case GEND_TAG:
                    endTag();
                    break;
            }
        }

        if (finalPass) {
            if (!tagMetaStack.isEmpty()) {
                throw new GrailsTagException("Grails tags were not closed! [" +
                        tagMetaStack + "] in GSP " + pageName + "", pageName,
                        getCurrentOutputLineNumber());
            }

            out.println("}");

            out.println("public static final Map " + CONSTANT_NAME_JSP_TAGS + " = new HashMap()");
            if (jspTags != null && jspTags.size() > 0) {
                out.println("static {");
                for (Map.Entry<String, String> entry : jspTags.entrySet()) {
                    out.print("\t" + CONSTANT_NAME_JSP_TAGS + ".put('");
                    out.print(escapeGroovy(entry.getKey()));
                    out.print("','");
                    out.print(escapeGroovy(entry.getValue()));
                    out.println("')");
                }
                out.println("}");
            }

            out.println("protected void init() {");
            out.println("\tthis.jspTags = " + CONSTANT_NAME_JSP_TAGS);
            out.println("}");

            out.println("public static final String " +
                    CONSTANT_NAME_CONTENT_TYPE + " = '" +
                    escapeGroovy(contentType) + "'");

            // Initialised by a call, so that it is not a compile-time constant. A constant's value is part of the
            // class's API, and the checksum changes with every edit of the page: an edited page would change the
            // API of the jar it is packaged in, and every module compiled against that jar would miss the build
            // cache. GroovyPageMetaInfo reads the field reflectively, which sees the value either way.
            out.println("public static final String " +
                    CONSTANT_NAME_SOURCE_CHECKSUM + " = " +
                    (this.sourceChecksum == null ? "null" : "'" + escapeGroovy(this.sourceChecksum) + "'.toString()"));

            out.println("public static final String " +
                    CONSTANT_NAME_EXPRESSION_CODEC + " = '" + escapeGroovy(expressionCodecDirectiveValue) + "'");
            out.println("public static final String " +
                    CONSTANT_NAME_STATIC_CODEC + " = '" + escapeGroovy(staticCodecDirectiveValue) + "'");
            out.println("public static final String " +
                    CONSTANT_NAME_OUT_CODEC + " = '" + escapeGroovy(outCodecDirectiveValue) + "'");
            out.println("public static final String " +
                    CONSTANT_NAME_TAGLIB_CODEC + " = '" + escapeGroovy(taglibCodecDirectiveValue) + "'");

            if (isCompileStaticMode()) {
                out.println("public static final boolean " +
                        CONSTANT_NAME_COMPILE_STATIC_MODE + " = " + isCompileStaticMode());
            }
            if (modelFieldsMode) {
                out.println("public static final boolean " +
                        CONSTANT_NAME_MODEL_FIELDS_MODE + " = " + modelFieldsMode);
            }

            out.println("}");

            if (shouldAddLineNumbers()) {
                addLineNumbers();
            }
        } else {
            for (int i = 0; i < DEFAULT_IMPORTS.length; i++) {
                out.print("import ");
                out.println(DEFAULT_IMPORTS[i]);
            }
        }
    }

    /**
     * Writes an accessor for each name the framework binds that this page has not declared itself,
     * so that a statically compiled page can read them without declaring anything.
     */
    private void writeFrameworkSuppliedAccessors() {
        if (!isCompileStaticMode()) {
            return;
        }
        Set<String> declared = declaredModelNames();
        for (Map.Entry<String, String> supplied : FRAMEWORK_SUPPLIED_TYPES.entrySet()) {
            String name = supplied.getKey();
            if (declared.contains(name)) {
                continue;
            }
            String type = supplied.getValue();
            String accessor = "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
            out.println(type + " " + accessor + "() { (" + type + ") resolveProperty('" + name + "') }");
        }
    }

    /**
     * The names this page's model directive declares, which are the ones it has spoken for.
     */
    private Set<String> declaredModelNames() {
        Set<String> names = new LinkedHashSet<>();
        if (modelDirectiveValue == null) {
            return names;
        }
        for (String declaration : modelDirectiveValue.split("[;\n]")) {
            String withoutValue = declaration.split("=", 2)[0].trim();
            if (withoutValue.isEmpty()) {
                continue;
            }
            String[] tokens = WHITESPACE_PATTERN.split(withoutValue);
            String candidate = tokens[tokens.length - 1].trim();
            if (!candidate.isEmpty()) {
                names.add(candidate);
            }
        }
        return names;
    }

    private String resolveGspSuperClassName() {
        Class<?> gspSuperClass = isCompileStaticMode() ? CompileStaticGroovyPage.class : (isModelRecordingModeEnabled() ? ModelRecordingGroovyPage.class : GroovyPage.class);
        return gspSuperClass.getName();
    }

    private boolean isModelRecordingModeEnabled() {
        return ModelRecordingGroovyPage.ENABLED;
    }

    /**
     * Determines if the line numbers array should be added to the generated Groovy class.
     *
     * @return true if they should
     */
    private boolean shouldAddLineNumbers() {
        try {
            // for now, we support this through a system property.
            return Boolean.valueOf(System.getenv("GROOVY_PAGE_ADD_LINE_NUMBERS"));
        } catch (Exception e) {
            // something wild happened
            return false;
        }
    }

    /**
     * Adds the line numbers array to the end of the generated Groovy ModuleNode
     * in a way suitable for the LineNumberTransform AST transform to operate on it
     */
    private void addLineNumbers() {
        out.println();
        out.println("@LineNumber(");
        out.print("\tlines = [");
        // get the line numbers here.  this will mean that the last 2 lines will not be captured in the
        // line number information, but that's OK since a user cannot set a breakpoint there anyway.
        int[] lineNumbers = filterTrailing0s(out.getLineNumbers());

        for (int i = 0; i < lineNumbers.length; i++) {
            out.print(lineNumbers[i]);
            if (i < lineNumbers.length - 1) {
                out.print(", ");
            }
        }
        out.println("],");
        out.println("\tsourceName = \"" + sourceName + "\"");
        out.println(")");
        out.println("class ___LineNumberPlaceholder { }");
    }

    /**
     * Filters trailing 0s from the line number array
     *
     * @param lineNumbers the line number array
     * @return a new array that removes all 0s from the end of it
     */
    private int[] filterTrailing0s(int[] lineNumbers) {
        int startLocation = lineNumbers.length - 1;
        for (int i = lineNumbers.length - 1; i >= 0; i--) {
            if (lineNumbers[i] > 0) {
                startLocation = i + 1;
                break;
            }
        }

        int[] newLineNumbers = new int[startLocation];
        System.arraycopy(lineNumbers, 0, newLineNumbers, 0, startLocation);
        return newLineNumbers;
    }

    /**
     * @return true when the name has to be declared here, false when an enclosing block already
     *         declared it and this occurrence assigns to that declaration
     */
    private boolean declareTypedSetVariable(String var) {
        for (Set<String> scope : typedSetScopes) {
            if (scope.contains(var)) {
                return false;
            }
        }
        typedSetScopes.peek().add(var);
        return true;
    }

    private void endTag() {
        if (!finalPass) return;

        String tagName = scan.getToken().trim();
        String ns = scan.getNamespace();

        if (tagMetaStack.isEmpty())
            throw new GrailsTagException(
                    "Found closing Grails tag with no opening [" + tagName + "]", pageName,
                    getCurrentOutputLineNumber());

        TagMeta tm = tagMetaStack.pop();
        if (!tm.emptyTag && typedSetScopes.size() > 1) {
            typedSetScopes.pop();
        }
        String lastInStack = tm.name;
        String lastNamespaceInStack = tm.namespace;

        // if the tag name is blank then it has been closed by the start tag ie <tag />
        if (GrailsStringUtils.isBlank(tagName)) {
            tagName = lastInStack;
        }

        if (!lastInStack.equals(tagName) || !lastNamespaceInStack.equals(ns)) {
            throw new GrailsTagException("Grails tag [" + lastNamespaceInStack +
                    ":" + lastInStack + "] was not closed", pageName, getCurrentOutputLineNumber());
        }

        if (GroovyPage.DEFAULT_NAMESPACE.equals(ns) && tagRegistry.isSyntaxTag(tagName)) {
            if (tm.instance instanceof GroovySyntaxTag) {
                GroovySyntaxTag tag = (GroovySyntaxTag) tm.instance;
                tag.doEndTag();
            } else {
                throw new GrailsTagException("Grails tag [" + tagName +
                        "] was not closed", pageName,
                        getCurrentOutputLineNumber());
            }
        } else {
            int bodyTagIndex = -1;
            if (!tm.emptyTag && !tm.bufferMode) {
                bodyTagIndex = tagIndex;
                out.println("})");
                closureLevel--;
            }

            if (tm.bufferMode && tm.bufferPartNumber != -1) {
                if (!bodyVarsDefined.contains(tm.tagIndex)) {
                    //out.print("def ");
                    bodyVarsDefined.add(tm.tagIndex);
                }
                out.println("createClosureForHtmlPart(" + tm.bufferPartNumber + ", " + tm.tagIndex + ")");
                bodyTagIndex = tm.tagIndex;
                tm.bufferMode = false;
            }

            if (jspTags.containsKey(ns)) {
                String uri = jspTags.get(ns);
                out.println("jspTag = getJspTag('" + uri + "', '" + tagName + "')");
                out.println("if (!jspTag) throw new GrailsTagException('Unknown JSP tag " +
                        ns + ":" + tagName + "')");
                out.print("jspTag.doTag(out," + attrsVarsMapDefinition.get(tagIndex) + ",");
                if (bodyTagIndex > -1) {
                    out.print("getBodyClosure(" + bodyTagIndex + ")");
                } else {
                    out.print("null");
                }
                out.println(")");
            } else {
                if (tm.hasAttributes) {
                    out.println("invokeTag('" + tagName + "','" + ns + "'," +
                            getCurrentOutputLineNumber() + "," + attrsVarsMapDefinition.get(tagIndex) +
                            "," + bodyTagIndex + ")");
                } else {
                    out.println("invokeTag('" + tagName + "','" + ns + "'," +
                            getCurrentOutputLineNumber() + ",[:]," + bodyTagIndex + ")");
                }
            }
        }

        tm.bufferMode = false;

        tagIndex--;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void startTag() {
        if (!finalPass) return;

        tagIndex++;

        String text;
        StringBuilder buf = new StringBuilder(scan.getToken());
        String ns = scan.getNamespace();

        boolean emptyTag = false;

        state = scan.nextToken();
        while (state != HTML && state != GEND_TAG && state != GEND_EMPTY_TAG && state != EOF) {
            if (state == GTAG_EXPR) {
                buf.append("${");
                buf.append(scan.getToken().trim());
                buf.append("}");
            } else {
                buf.append(scan.getToken());
            }
            state = scan.nextToken();
        }
        if (state == GEND_EMPTY_TAG) {
            emptyTag = true;
        }

        doNextScan = false;

        text = buf.toString();

        String tagName;
        Map attrs = new LinkedHashMap();

        Matcher m = WHITESPACE_PATTERN.matcher(text);

        if (m.find()) { // ignores carriage returns and new lines
            tagName = text.substring(0, m.start());
            if (state != EOF) {
                String attrTokens = text.substring(m.start(), text.length());
                populateMapWithAttributes(attrs, attrTokens);
            }
        } else {
            tagName = text;
        }

        if (state == EOF) {
            throw new GrailsTagException(
                    "Unexpected end of file encountered parsing Tag [" + tagName + "] for " + className +
                            ". Are you missing a closing brace '}'?", pageName,
                    getCurrentOutputLineNumber());
        }

        flushTagBuffering();

        TagMeta tm = new TagMeta();
        tm.name = tagName;
        tm.namespace = ns;
        tm.hasAttributes = !attrs.isEmpty();
        tm.lineNumber = getCurrentOutputLineNumber();
        tm.emptyTag = emptyTag;
        tm.tagIndex = tagIndex;
        tagMetaStack.push(tm);
        if (!emptyTag) {
            // The body is emitted inside a block, so a name declared in it belongs to that block.
            typedSetScopes.push(new LinkedHashSet<>());
        }

        if (GroovyPage.DEFAULT_NAMESPACE.equals(ns) && tagRegistry.isSyntaxTag(tagName)) {
            if (tagContext == null) {
                tagContext = new HashMap<>();
                tagContext.put(GroovyPage.OUT, out);
                tagContext.put(GroovyPageParser.class, this);
            }
            GroovySyntaxTag tag = (GroovySyntaxTag) tagRegistry.newTag(tagName);
            tag.init(tagContext);
            tag.setAttributes(attrs);

            if (tag.isKeepPrecedingWhiteSpace() && currentlyBufferingWhitespace) {
                flushBufferedWhiteSpace();
            } else if (!tag.isAllowPrecedingContent() && previousContentWasNonWhitespace) {
                throw new GrailsTagException("Tag [" + tag.getName() +
                        "] cannot have non-whitespace characters directly preceding it.", pageName,
                        getCurrentOutputLineNumber());
            } else {
                // If tag does not specify buffering of WS, we swallow it here
                clearBufferedWhiteSpace();
            }

            tag.doStartTag();

            tm.instance = tag;
            if (tag instanceof GroovyEachTag) {
                tm.loopVariable = attributeText(attrs, "var");
            }
        } else {
            // Custom taglibs have to always flush the whitespace, there's no
            // "allowPrecedingWhitespace" property on tags yet
            flushBufferedWhiteSpace();

            writeTypedSetDeclaration(ns, tagName, attrs);

            if (attrs.size() > 0) {
                FastStringWriter buffer = new FastStringWriter();
                boolean single = attrs.size() == 1 && !jspTags.containsKey(ns) &&
                        !GroovyPage.TEMPLATE_NAMESPACE.equals(ns) && !GroovyPage.LINK_NAMESPACE.equals(ns);
                if (!single) {
                    buffer.print("[");
                }
                for (Iterator<?> i = attrs.keySet().iterator(); i.hasNext(); ) {
                    String name = (String) i.next();
                    String cleanedName = name;
                    if (name.startsWith("\"") && name.endsWith("\"")) {
                        cleanedName = "'" + name.substring(1, name.length() - 1) + "'";
                    }
                    buffer.print(cleanedName);
                    buffer.print(single ? ',' : ':');

                    buffer.print(getExpressionText(attrs.get(name).toString()));
                    if (i.hasNext()) {
                        buffer.print(',');
                    } else if (!single) {
                        buffer.print("]");
                    }
                }
                attrsVarsMapDefinition.put(tagIndex, buffer.toString());
                buffer.close();
            }

            if (!emptyTag) {
                tm.bufferMode = true;
            }
        }
    }

    private void writeTagBodyStart(TagMeta tm) {
        if (tm.bufferMode) {
            tm.bufferMode = false;
            if (!bodyVarsDefined.contains(tm.tagIndex)) {
                //out.print("def ");
                bodyVarsDefined.add(tm.tagIndex);
            }
            out.println("createTagBody(" + tm.tagIndex + ", {->");
            closureLevel++;
        }
    }

    private void clearBufferedWhiteSpace() {
        whitespaceBuffer.delete(0, whitespaceBuffer.length());
        currentlyBufferingWhitespace = false;
    }

    // Write out any whitespace we saved between tags
    private void flushBufferedWhiteSpace() {
        if (currentlyBufferingWhitespace) {
            appendHtmlPart(null);
        }
        currentlyBufferingWhitespace = false;
    }

    /**
     * Declares the variable a {@code <g:set type="...">} names, so that the rest of the page reads it
     * with a type rather than through the page binding.
     *
     * <p>The tag keeps doing what it did: the declaration is written first and the tag is then called
     * with the declared variable as its value, so the write into the scope still happens and
     * {@code scope} still decides where. What it adds is that the page itself no longer has to look
     * the name up to read it.</p>
     *
     * <p>Only a {@code value} can be typed. Where the value is the tag's body or a {@code bean}, there
     * is no expression to declare the variable from -- both are produced when the tag runs -- so
     * asking for a type there is rejected rather than quietly ignored.</p>
     */
    private void writeTypedSetDeclaration(String ns, String tagName, Map<String, String> attrs) {
        if (!GroovyPage.DEFAULT_NAMESPACE.equals(ns) || !SET_TAG_NAME.equals(tagName)) {
            return;
        }
        String type = attributeText(attrs, TYPE_ATTRIBUTE);
        if (type == null) {
            return;
        }
        String var = attributeText(attrs, VAR_ATTRIBUTE);
        if (GrailsStringUtils.isBlank(var)) {
            throw new GrailsTagException("Tag [set] with a [type] needs a [var] naming what to declare",
                    pageName, getCurrentOutputLineNumber());
        }
        Object value = attrs.get("\"value\"");
        if (value == null) {
            throw new GrailsTagException("Tag [set] can only be given a [type] together with a [value]; " +
                    "the body and the [bean] attribute are produced when the tag runs, so there is nothing " +
                    "to declare the variable from", pageName, getCurrentOutputLineNumber());
        }
        attrs.remove("\"" + TYPE_ATTRIBUTE + "\"");
        // A name typed once is declared; typing it again assigns to what was declared. Declaring it
        // twice would not compile, where the untyped tag simply writes the scope again.
        String declaration = declareTypedSetVariable(var) ? type + " " + var : var;
        // A Groovy cast rather than Class.cast, which only accepts what is already of the type: a
        // long declared from an integer literal, a String from a GString and a List from an array are
        // all ordinary things to write, and all of them are conversions rather than instances.
        out.println(declaration + " = (" + type + ") (" + getExpressionText(value.toString()) + ")");
        // and the tag is called with what was just declared, so it writes the same value into the scope
        attrs.put("\"value\"", var);
    }

    /** The plain text of a quoted attribute, or {@code null} where the page did not give one. */
    private static String attributeText(Map<String, String> attrs, String name) {
        Object raw = attrs.get("\"" + name + "\"");
        if (raw == null) {
            return null;
        }
        String text = raw.toString().trim();
        if (text.length() > 1 && (text.startsWith("\"") || text.startsWith("'")) &&
                text.charAt(0) == text.charAt(text.length() - 1)) {
            return text.substring(1, text.length() - 1).trim();
        }
        return text;
    }

    private void populateMapWithAttributes(Map<String, String> attrs, String attrTokens) {
        attrTokens = attrTokens.trim();
        int startPos = 0;
        while (startPos < attrTokens.length()) {
            // parse name (before '=' character)
            int equalsignPos = attrTokens.indexOf('=', startPos);
            if (equalsignPos == -1) {
                throw new GrailsTagException("Expecting '=' after attribute name (" + attrTokens + ").", pageName, getCurrentOutputLineNumber());
            }
            String name = attrTokens.substring(startPos, equalsignPos).trim();

            // parse value
            startPos = equalsignPos + 1;
            char ch = attrTokens.charAt(startPos++);
            while (Character.isWhitespace(ch) && startPos < attrTokens.length()) {
                ch = attrTokens.charAt(startPos++);
            }
            if (!(ch == '\'' || ch == '"')) {
                throw new GrailsTagException("Attribute value must be quoted (" + attrTokens + ").", pageName, getCurrentOutputLineNumber());
            }
            char quoteChar = ch;

            GroovyPageExpressionParser expressionParser = new GroovyPageExpressionParser(attrTokens, startPos, quoteChar, (char) 0, false);
            int endQuotepos = expressionParser.parse();
            if (endQuotepos == -1) {
                throw new GrailsTagException("Attribute value quote wasn't closed (" + attrTokens + ").", pageName, getCurrentOutputLineNumber());
            }

            String val = attrTokens.substring(startPos, endQuotepos);

            if (val.startsWith("${") && val.endsWith("}") && !expressionParser.isContainsGstrings()) {
                val = val.substring(2, val.length() - 1);
            } else if (!(val.startsWith("[") && val.endsWith("]"))) {
                if (val.indexOf('"') == -1) {
                    quoteChar = '"';
                }
                String quoteStr;
                // use multiline groovy string if the value contains newlines
                if (val.indexOf('\n') != -1 || val.indexOf('\r') != -1) {
                    if (quoteChar == '"') {
                        quoteStr = MULTILINE_GROOVY_STRING_DOUBLEQUOTES;
                    } else {
                        quoteStr = MULTILINE_GROOVY_STRING_SINGLEQUOTES;
                    }
                } else {
                    quoteStr = String.valueOf(quoteChar);
                }
                val = quoteStr + val + quoteStr;
            }
            attrs.put("\"" + name + "\"", val);
            startPos = endQuotepos + 1;
        }
    }

    private void pageImport(String value) {
        String[] imports = IMPORT_SEMICOLON_PATTERN.split(value.subSequence(0, value.length()));
        for (int ix = 0; ix < imports.length; ix++) {
            out.print("import ");
            out.print(imports[ix]);
            out.println();
        }
    }

    private static String readStream(InputStream in, String gspEncoding) throws IOException {
        if (gspEncoding == null) {
            gspEncoding = DEFAULT_ENCODING;
        }
        return IOUtils.toString(in, gspEncoding);
    }

    public static String getGspEncoding() {
        return DEFAULT_ENCODING;
    }

    private void script(boolean gsp) {
        flushTagBuffering();
        if (!finalPass) return;

        out.println();
        String token = scan.getToken();
        int line = getLineNumberOfTrimmedToken(token);
        if (gsp) {
            printlnGspScript(token.trim(), line);
        } else {
            out.printlnPageText(token.trim(), line);
        }
        out.println();
    }

    /**
     * Prints the code of a {@code %{ }%} scriptlet. Each run of white space in it is printed as one space,
     * and a line break of HTML, such as {@code <br>}, as a line feed. Each line of the generated source is
     * recorded with the line of the page that its code starts on.
     * <p>
     * A run of white space with a line break of the page in it ends the line instead, with a space and a
     * backslash, so that the code after it is on a line of its own: Groovy takes a backslash in front of a
     * line break for white space in code and leaves both out of a string, so the code means what it means
     * with the one space. It is one space after code that ends with a backslash, and up to the end of the line
     * after code that {@link #continuesOnNextLine(StringBuilder)} says cannot go on on the next line, so a
     * line of the generated source can have the code of several lines of the page.
     *
     * @param line the line of the page that the code starts on
     */
    private void printlnGspScript(String text, int line) {
        StringBuilder code = new StringBuilder();
        // the line of the page that the character at ix is on
        int pageLine = line;
        // the line of the page that the code of the line being printed starts on, or 0 before its code starts
        int codeLine = 0;
        // whether the code of the line being printed cannot go on on the next line, which it then cannot up to its end
        boolean joinsLines = false;
        for (int ix = 0, ixz = text.length(); ix < ixz; ix++) {
            int from = ix;
            char c = text.charAt(ix);
            String rep = null;
            boolean lineFeed = false;
            boolean continued = false;
            if (Character.isWhitespace(c)) {
                boolean pageLineBreak = c == '\n';
                for (ix++; ix < ixz; ix++) {
                    char next = text.charAt(ix);
                    if (Character.isWhitespace(next)) {
                        pageLineBreak |= next == '\n';
                        continue;
                    }
                    ix--;
                    rep = " ";
                    if (pageLineBreak && codeLine > 0) {
                        joinsLines = joinsLines || !continuesOnNextLine(code);
                        continued = !joinsLines && code.charAt(code.length() - 1) != '\\';
                    }
                    break;
                }
            } else if (c == '&') {
                if (match("&semi;", text, ix)) {
                    rep = ";";
                    ix += 5;
                } else if (match("&amp;", text, ix)) {
                    rep = "&";
                    ix += 4;
                } else if (match("&lt;", text, ix)) {
                    rep = "<";
                    ix += 3;
                } else if (match("&gt;", text, ix)) {
                    rep = ">";
                    ix += 3;
                }
            } else if (c == '<') {
                if (match("<br>", text, ix) || match("<hr>", text, ix)) {
                    lineFeed = true;
                    ix += 3;
                } else {
                    int end = match(PARA_BREAK, text, ix);
                    if (end <= 0)
                        end = match(ROW_BREAK, text, ix);
                    if (end > 0) {
                        lineFeed = true;
                        ix = end;
                    }
                }
            }
            if (continued) {
                code.append(" \\");
            }
            if (lineFeed || continued) {
                out.printlnCode(code.toString(), codeLine > 0 ? codeLine : pageLine, true);
                code.setLength(0);
                codeLine = 0;
                joinsLines = false;
            } else {
                if (codeLine == 0 && (rep != null ? !" ".equals(rep) : !Character.isWhitespace(c))) {
                    codeLine = pageLine;
                }
                if (rep != null) {
                    code.append(rep);
                } else {
                    code.append(c);
                }
            }
            // the line feeds of the page in the characters this has gone past, up to and including the one at ix
            for (int i = from; i <= ix && i < ixz; i++) {
                if (text.charAt(i) == '\n') {
                    pageLine++;
                }
            }
        }
        out.printlnCode(code.toString(), codeLine > 0 ? codeLine : pageLine, false);
    }

    /**
     * Whether the code of a line of a {@code %{ }%} scriptlet can go on on the next line after a backslash and
     * mean what it means with a space in place of the line break. It cannot after a {@code /}, which can start
     * a comment that a line break ends, nor after the word {@code assert}, as an assertion that fails quotes its
     * code and would quote the backslash. A name that only contains assert, such as {@code assertValid}, does not
     * count. The word in a string or in a quoted name, as in {@code m.'assert'}, does, as telling it apart from the
     * keyword would take parsing Groovy; the code of that line then goes on up to the end of the line.
     */
    private static boolean continuesOnNextLine(StringBuilder code) {
        return code.indexOf("/") < 0 && !containsWordAssert(code);
    }

    private static boolean containsWordAssert(StringBuilder code) {
        int ix = code.indexOf("assert");
        while (ix >= 0) {
            int end = ix + "assert".length();
            boolean wordStart = ix == 0 || !Character.isJavaIdentifierPart(code.charAt(ix - 1));
            boolean wordEnd = end == code.length() || !Character.isJavaIdentifierPart(code.charAt(end));
            if (wordStart && wordEnd) {
                return true;
            }
            ix = code.indexOf("assert", ix + 1);
        }
        return false;
    }

    /**
     * Computes the checksum recorded in the {@code SOURCE_CHECKSUM} field of a generated page.
     * <p>
     * Both the compiler that writes the constant and the runtime that compares against it use this method, so
     * that the two can never disagree on how a GSP source is digested.
     * <p>
     * The argument must be the <strong>raw stored bytes</strong> of the page, exactly as they sit on disk or in
     * the jar entry — not the decoded, re-encoded or otherwise decorated source the runtime parse path works
     * with. That is the invariant that lets a checksum taken at compile time be compared against one taken by
     * re-reading the resource at reload time.
     *
     * @param source the raw bytes of the GSP source
     * @return the checksum as a lower-case hex string
     * @since 8.0.0
     */
    public static String checksumOf(byte[] source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(CHECKSUM_ALGORITHM).digest(source));
        }
        catch (NoSuchAlgorithmException e) {
            // every JVM is required to provide SHA-256
            throw new IllegalStateException("Checksum algorithm " + CHECKSUM_ALGORITHM + " is not available", e);
        }
    }

    /**
     * @return a checksum of the GSP source this page was generated from, or {@code null} if none was recorded
     * @since 8.0.0
     */
    public String getSourceChecksum() {
        return this.sourceChecksum;
    }

    /**
     * Records a checksum of the GSP source, emitted as the {@code SOURCE_CHECKSUM} field so that the
     * runtime can detect an edited source without depending on its modification time.
     *
     * @param sourceChecksum the checksum, or {@code null} to record none
     * @since 8.0.0
     */
    public void setSourceChecksum(String sourceChecksum) {
        this.sourceChecksum = sourceChecksum;
    }

    public List<String> getHtmlParts() {
        return htmlParts;
    }

    public String[] getHtmlPartsArray() {
        return htmlParts.toArray(new String[htmlParts.size()]);
    }

    public boolean isInClosure() {
        return closureLevel > 0;
    }

    public String getExpressionCodecDirectiveValue() {
        return expressionCodecDirectiveValue;
    }

    public String getPageName() {
        return pageName;
    }

    public String getOutCodecDirectiveValue() {
        return outCodecDirectiveValue;
    }

    public String getStaticCodecDirectiveValue() {
        return staticCodecDirectiveValue;
    }

    public String getTaglibCodecDirectiveValue() {
        return taglibCodecDirectiveValue;
    }

    public void setTaglibCodecDirectiveValue(String taglibCodecDirectiveValue) {
        this.taglibCodecDirectiveValue = taglibCodecDirectiveValue;
    }

    public void setExpressionCodecDirectiveValue(String expressionCodecDirectiveValue) {
        this.expressionCodecDirectiveValue = expressionCodecDirectiveValue;
    }

    public void setOutCodecDirectiveValue(String outCodecDirectiveValue) {
        this.outCodecDirectiveValue = outCodecDirectiveValue;
    }

    public void setStaticCodecDirectiveValue(String staticCodecDirectiveValue) {
        this.staticCodecDirectiveValue = staticCodecDirectiveValue;
    }

    public boolean isCompileStaticMode() {
        return compileStaticMode != null ? compileStaticMode : false;
    }

    public boolean isModelFieldsMode() {
        return modelFieldsMode;
    }
}

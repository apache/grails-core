<%--
  ~  Licensed to the Apache Software Foundation (ASF) under one
  ~  or more contributor license agreements.  See the NOTICE file
  ~  distributed with this work for additional information
  ~  regarding copyright ownership.  The ASF licenses this file
  ~  to you under the Apache License, Version 2.0 (the
  ~  "License"); you may not use this file except in compliance
  ~  with the License.  You may obtain a copy of the License at
  ~
  ~    https://www.apache.org/licenses/LICENSE-2.0
  ~
  ~  Unless required by applicable law or agreed to in writing,
  ~  software distributed under the License is distributed on an
  ~  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
  ~  KIND, either express or implied.  See the License for the
  ~  specific language governing permissions and limitations
  ~  under the License.
  --%>
<!DOCTYPE html>
<html>
<head>
    <title>Number Input Step Validation</title>
</head>
<body>

<g:form name="zero-min-misaligned-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="zeroMinMisaligned"/>
    <g:textField name="note" value="${command.note}"/>
    <f:widget bean="${command}" property="zeroMinMisaligned"/>
    <button type="submit" id="submit-zeroMinMisaligned">Submit</button>
</g:form>

<g:form name="zero-min-aligned-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="zeroMinAligned"/>
    <f:widget bean="${command}" property="zeroMinAligned"/>
    <button type="submit" id="submit-zeroMinAligned">Submit</button>
</g:form>

<g:form name="zero-min-explicit-step-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="zeroMinExplicitStep"/>
    <f:widget bean="${command}" property="zeroMinExplicitStep" step="0.05"/>
    <button type="submit" id="submit-zeroMinExplicitStep">Submit</button>
</g:form>

<g:form name="scale-15-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="scale15"/>
    <f:widget bean="${command}" property="scale15"/>
    <button type="submit" id="submit-scale15">Submit</button>
</g:form>

<g:form name="scale-16-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="scale16"/>
    <f:widget bean="${command}" property="scale16"/>
    <button type="submit" id="submit-scale16">Submit</button>
</g:form>

<g:form name="scale-19-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="scale19"/>
    <f:widget bean="${command}" property="scale19"/>
    <button type="submit" id="submit-scale19">Submit</button>
</g:form>

<g:form name="scale-323-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="scale323"/>
    <f:widget bean="${command}" property="scale323"/>
    <button type="submit" id="submit-scale323">Submit</button>
</g:form>

<g:form name="range-misaligned-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="rangeMisaligned"/>
    <f:widget bean="${command}" property="rangeMisaligned"/>
    <button type="submit" id="submit-rangeMisaligned">Submit</button>
</g:form>

<g:form name="range-scale-16-form" controller="numberInputStep" action="submit" method="POST">
    <input type="hidden" name="submittedField" value="rangeScale16"/>
    <f:widget bean="${command}" property="rangeScale16"/>
    <button type="submit" id="submit-rangeScale16">Submit</button>
</g:form>

</body>
</html>

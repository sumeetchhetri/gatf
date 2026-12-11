#!/usr/bin/env bash
#    Copyright 2013-2026, Sumeet Chhetri
#
#    Licensed under the Apache License, Version 2.0 (the "License");
#    you may not use this file except in compliance with the License.
#    You may obtain a copy of the License at
#
#    http://www.apache.org/licenses/LICENSE-2.0
#
#    Unless required by applicable law or agreed to in writing, software
#    distributed under the License is distributed on an "AS IS" BASIS,
#    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#    See the License for the specific language governing permissions and
#    limitations under the License.
#
# xpath-locators-e2e.sh -- Δ244c: XPath `and` / `or` / `|` locators and `&` if-conditions, end to end.
#
# Runs the GATF CLI (-selenium) on a local Chrome against a local page: `and` / `or` inside predicates (quoted and
# unquoted, after ??- / ??N / ?? / click / type), `and` / `or` / `|` between paths, groups, `? A & B` / `?! A & B` if-blocks, two locators joined by and / or (`? xpath@"A" and xpath@"B"`); every step is followed by a
# value check, so an action that is silently dropped fails the run. A second script checks the one-line
# "Invalid XPath at line N" failure.
#
# Usage: tools/smoke/xpath-locators-e2e.sh            (needs chromedriver on the PATH, JAVA_HOME, a built shaded jar)
#   GATF_JAR=<jar>   explicit shaded jar (else alldep-jar/target/gatf-alldep-jar-*.jar)
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
: "${JAVA_HOME:?needs a JDK in JAVA_HOME}"
GATF_JAR="${GATF_JAR:-$(ls -t "${REPO_ROOT}"/alldep-jar/target/gatf-alldep-jar-*.jar 2>/dev/null | grep -Ev 'sources|javadoc|original' | head -1)}"
[ -f "${GATF_JAR}" ] || { echo "no shaded jar: mvn -pl alldep-jar -am package -DskipTests"; exit 1; }
command -v chromedriver >/dev/null || { echo "no chromedriver on the PATH"; exit 2; }
WORK="$(mktemp -d)"
[ -n "${KEEP:-}" ] || trap 'rm -rf "${WORK}"' EXIT
mkdir -p "${WORK}/data" "${WORK}/out"

cat > "${WORK}/page.html" <<'HTML'
<html><body>
<form><input id='i1' type='text' class='q a' name='user'><input id='i2' type='password' class='q' name='pass'>
<button id='b1' type='button' class='btn primary' onclick="document.getElementById('out').textContent='saved'">Save and Close</button>
<a id='l1' href='#t?a=1&b=2' class='lnk'>Terms and Conditions</a></form>
<div id='out'></div>
<div data-vitaltype='SPO2'><label>SpO2</label><input id='v1'><input id='v2'></div>
<select class='form labTestsCls'><option>CBC !Investigationsorder1!</option><option>LFT Investigationsorder2</option></select>
<table><tr><td>x</td><td>y</td><td><input id='t1'></td></tr><tr><td>x</td><td>z</td><td><input id='t2'></td></tr></table>
</body></html>
HTML

cat > "${WORK}/data/xpath-ok.sel" <<SEL
open chrome
goto file://${WORK}/page.html
// and / or inside a predicate: plain XPath (quoted and unquoted)
??- xpath@"//input[@type='text' and contains(@class,'q')]" type "u"
?? id@"i1" attr@value ="u"
??- xpath@//input[@type='password' and @name='pass'] type "p"
?? id@"i2" attr@value ="p"
??5 xpath@//input[@name='nope' or @name='user'] type "1"
?? id@"i1" attr@value ="u1"
??- xpath@"//tr[td[1]='x' and td[2]='y']//input" type "t"
?? id@"t1" attr@value ="t"
??- xpath@"//a[contains(@href,'a=1&b=2') and text()='Terms and Conditions']" click
// and / or / | between paths
??- xpath@"(//div[@data-vitaltype='Spo2']//input)[2] or (//div[@data-vitaltype='SPO2']//input)[2]" type "98"
?? id@"v2" attr@value ="98"
??- xpath@(//input[@name='nope'])[1] or (//input[@name='pass' and @type='password'])[1] type "2"
?? id@"i2" attr@value ="p2"
??- xpath@"//input[@type='password'] and //input[contains(@class,'q')]" type "3"
?? id@"i2" attr@value ="p23"
??- xpath@"(//td//input)[2] | (//div[@data-vitaltype='Spo2']//input)[2]" type "z"
?? id@"t2" attr@value ="z"
?? xpath@"(//input[@name='nope'] or //input[@type='text']) and //*[@class='q a']" attr@id ="i1"
?? xpath@"//input[@name='nope'] or //input[@name='none'] or //button and //*[contains(@class,'primary')]" text ="Save and Close"
type "x" xpath@//tr[td[2]='z']//input
?? id@"t2" attr@value ="zx"
// & between if conditions
? xpath@"//input[@name='user'] and //input[@type='text']" & xpath@//input[@type='password' and @name='pass']
{
    ??- id@"i1" type "A"
}
?? id@"i1" attr@value ="u1A"
? xpath@"//input[@name='nope'] or //input[@name='user']" & xpath@"//nothing"
{
    ??- id@"i1" type "B"
}
?? id@"i1" attr@value ="u1A"
?! xpath@"//nothing and //input" & xpath@"//nothing | //nada"
{
    ??- id@"i1" type "C"
}
?? id@"i1" attr@value ="u1AC"
// two xpath locators joined by and / or (Δ244d)
? xpath@"//select[contains(@class,'labTestsCls')]/option[contains(.,'!Investigationsorder1!')]" and xpath@"//select[contains(@class,'labTestsCls')]/option[contains(.,'Investigationsorder2')]"
{
    ??- id@"i1" type "D"
}
?? id@"i1" attr@value ="u1ACD"
? xpath@"//select[contains(@class,'labTestsCls')]/option[contains(.,'!Investigationsorder1!')]" and xpath@"//select[contains(@class,'labTestsCls')]/option[contains(.,'Investigationsorder3')]"
{
    ??- id@"i1" type "E"
}
?? id@"i1" attr@value ="u1ACD"
??- xpath@"//input[@name='nope']" or xpath@"//input[@name='user']" type "F"
?? id@"i1" attr@value ="u1ACDF"
click xpath@"//button[text()='Save and Close'] or //button[@id='b1']"
?? id@"out" text ="saved"
close
SEL

cat > "${WORK}/data/xpath-bad.sel" <<SEL
open chrome
goto file://${WORK}/page.html
click xpath@"count(//input)"
close
SEL

cat > "${WORK}/cfg.xml" <<CFG
<gatf-execute-config>
  <testCasesBasePath>${WORK}</testCasesBasePath>
  <testCaseDir>data</testCaseDir>
  <outFilesBasePath>${WORK}</outFilesBasePath>
  <outFilesDir>out</outFilesDir>
  <authEnabled>false</authEnabled>
  <numConcurrentExecutions>1</numConcurrentExecutions>
  <concurrentUserSimulationNum>0</concurrentUserSimulationNum>
  <enabled>true</enabled>
  <loadTestingEnabled>false</loadTestingEnabled>
  <isSeleniumExecutor>true</isSeleniumExecutor>
  <seleniumScripts><string>xpath-ok.sel</string><string>xpath-bad.sel</string></seleniumScripts>
  <seleniumDriverConfigs><seleniumDriverConfig><name>chrome</name><arguments>--headless=new --no-sandbox --disable-gpu</arguments></seleniumDriverConfig></seleniumDriverConfigs>
  <javaHome>${JAVA_HOME}/</javaHome>
  <gatfJarPath>${GATF_JAR}</gatfJarPath>
  <selDebugger>false</selDebugger>
</gatf-execute-config>
CFG

( cd "${WORK}" && "${JAVA_HOME}/bin/java" -jar "${GATF_JAR}" -selenium cfg.xml ) > "${WORK}/run.log" 2>&1 || true
grep -vE '^\s+at |SeleniumManager|Picked up' "${WORK}/run.log" | sed -n '/Running GATF/,$p'
fail=0
grep -q 'ok .*xpath-ok.sel' "${WORK}/run.log" || { echo "FAIL: xpath-ok.sel did not pass"; fail=1; }
grep -q 'Invalid XPath at line 3: count(//input): the expression is not a node set' "${WORK}/run.log" || { echo "FAIL: no one-line Invalid XPath for xpath-bad.sel"; fail=1; }
if grep -q 'InvalidSelectorException' "${WORK}/run.log"; then echo "FAIL: the browser's error reached the console"; fail=1; fi
[ $fail = 0 ] && echo "xpath-locators-e2e: OK"
exit $fail

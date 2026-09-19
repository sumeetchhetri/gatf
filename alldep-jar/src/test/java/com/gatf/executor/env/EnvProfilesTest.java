/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.executor.env;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.dataprovider.GatfTestDataProvider;

/** Δ173: environment profile selection and overlay (scalars replace, maps merge, lists replace). */
class EnvProfilesTest {

    // configured as WorkflowContextHandler.OM / XOM are
    static final ObjectMapper OM = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    static final XmlMapper XOM = (XmlMapper) new XmlMapper().enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    static final String XML = String.join("\n",
        "<gatf-execute-config>",
        "  <baseUrl>http://localhost:8080</baseUrl>",
        "  <enableTrace>true</enableTrace>",
        "  <numConcurrentExecutions>1</numConcurrentExecutions>",
        "  <seleniumScripts><seleniumScripts>a.sel</seleniumScripts><seleniumScripts>b.sel</seleniumScripts></seleniumScripts>",
        "  <extraProperties><keep>1</keep><drop>2</drop><change>3</change></extraProperties>",
        "  <gatfTestDataConfig>",
        "    <globalVariables><user>alice</user><region>eu</region></globalVariables>",
        "    <providerTestDataList><providerTestDataList><providerName>p1</providerName><sourceProperties>x</sourceProperties></providerTestDataList>",
        "      <providerTestDataList><providerName>p2</providerName></providerTestDataList></providerTestDataList>",
        "  </gatfTestDataConfig>",
        "  <defaultProfile>dev</defaultProfile>",
        "  <profiles>",
        "    <profiles><name>dev</name></profiles>",
        "    <profiles>",
        "      <name>staging</name>",
        "      <protected>true</protected>",
        "      <overrides>",
        "        <baseUrl>https://staging.example</baseUrl>",
        "        <enableTrace>false</enableTrace>",
        "        <numConcurrentExecutions>4</numConcurrentExecutions>",
        "        <seleniumScripts><seleniumScripts>smoke.sel</seleniumScripts></seleniumScripts>",
        "        <extraProperties><change>33</change><added>4</added></extraProperties>",
        "        <gatfTestDataConfig>",
        "          <globalVariables><region>us</region></globalVariables>",
        "          <providerTestDataList><providerTestDataList><providerName>s1</providerName></providerTestDataList></providerTestDataList>",
        "        </gatfTestDataConfig>",
        "      </overrides>",
        "    </profiles>",
        "  </profiles>",
        "</gatf-execute-config>");

    static final String JSON = "{\"baseUrl\":\"http://localhost:8080\",\"enableTrace\":true,\"numConcurrentExecutions\":1,"
        + "\"seleniumScripts\":[\"a.sel\",\"b.sel\"],\"extraProperties\":{\"keep\":\"1\",\"drop\":\"2\",\"change\":\"3\"},"
        + "\"gatfTestDataConfig\":{\"globalVariables\":{\"user\":\"alice\",\"region\":\"eu\"},"
        + "\"providerTestDataList\":[{\"providerName\":\"p1\",\"sourceProperties\":\"x\"},{\"providerName\":\"p2\"}]},"
        + "\"defaultProfile\":\"dev\",\"profiles\":[{\"name\":\"dev\"},{\"name\":\"staging\",\"protected\":true,\"overrides\":{"
        + "\"baseUrl\":\"https://staging.example\",\"enableTrace\":false,\"numConcurrentExecutions\":4,"
        + "\"seleniumScripts\":[\"smoke.sel\"],\"extraProperties\":{\"change\":\"33\",\"added\":\"4\",\"drop\":null},"
        + "\"gatfTestDataConfig\":{\"globalVariables\":{\"region\":\"us\"},\"providerTestDataList\":[{\"providerName\":\"s1\"}]}}}]}";

    @AfterEach
    void reset() { EnvProfiles.reset(); }

    static GatfExecutorConfig xml(String s) throws Exception { return XOM.readValue(s, GatfExecutorConfig.class); }
    static GatfExecutorConfig json(String s) throws Exception { return OM.readValue(s, GatfExecutorConfig.class); }

    static void assertStaging(GatfExecutorConfig c, boolean dropRemoved) {
        assertThat(c.getBaseUrl()).isEqualTo("https://staging.example");                 // scalar replaces
        assertThat(c.isEnableTrace()).isFalse();                                          // false overrides true
        assertThat(c.getNumConcurrentExecutions()).isEqualTo(4);
        assertThat(c.getSeleniumScripts()).containsExactly("smoke.sel");                  // list replaces
        assertThat(c.getExtraProperties()).containsEntry("keep", "1").containsEntry("change", "33").containsEntry("added", "4");
        if (dropRemoved) assertThat(c.getExtraProperties()).doesNotContainKey("drop");    // null removes a map key
        assertThat(c.getGatfTestDataConfig().getGlobalVariables())                        // nested map merges
            .containsEntry("user", "alice").containsEntry("region", "us");
        assertThat(c.getGatfTestDataConfig().getProviderTestDataList())                   // data providers: list replaces
            .extracting(GatfTestDataProvider::getProviderName).containsExactly("s1");
        assertThat(c.getActiveProfile()).isEqualTo("staging");
        assertThat(c.isActiveProfileProtected()).isTrue();
        assertThat(EnvProfiles.active()).isEqualTo("staging");
        assertThat(EnvProfiles.activeProtected()).isTrue();
    }

    @Test
    void xmlProfileOverlaysScalarsMapsAndLists() throws Exception {
        GatfExecutorConfig c = xml(XML);
        EnvProfiles.apply(c, "staging");
        assertStaging(c, false);
    }

    @Test
    void jsonProfileOverlaysScalarsMapsAndLists() throws Exception {
        GatfExecutorConfig c = json(JSON);
        EnvProfiles.apply(c, "staging");
        assertStaging(c, true);
    }

    @Test
    void defaultProfileAppliesWhenNothingSelectsAndAnEmptyProfileChangesNothing() throws Exception {
        GatfExecutorConfig c = json(JSON);
        String before = OM.writeValueAsString(c);
        EnvProfiles.apply(c);
        assertThat(c.getActiveProfile()).isEqualTo("dev");
        assertThat(OM.writeValueAsString(c)).isEqualTo(before);
        assertThat(EnvProfiles.activeProtected()).isFalse();
    }

    @Test
    void configWithoutProfilesIsUntouched() throws Exception {
        String src = "{\"baseUrl\":\"http://a\",\"enableTrace\":true,\"seleniumScripts\":[\"x.sel\"]}";
        GatfExecutorConfig c = json(src);
        String before = OM.writeValueAsString(c);
        EnvProfiles.apply(c);
        assertThat(OM.writeValueAsString(c)).isEqualTo(before);
        assertThat(c.getActiveProfile()).isNull();
        assertThat(EnvProfiles.active()).isNull();
        // the transient fields never reach the saved config
        assertThat(before).doesNotContain("activeProfile").doesNotContain("profilesResolved").doesNotContain("profiles");
        assertThat(XOM.writeValueAsString(c)).doesNotContain("activeProfile").doesNotContain("profiles");
    }

    @Test
    void precedenceIsExplicitThenEnvVarThenDefault() throws Exception {
        GatfExecutorConfig c = json(JSON);
        EnvProfile[] ps = c.getProfiles();
        assertThat(EnvProfiles.select(ps, "dev", "staging", "dev").profile.getName()).isEqualTo("staging");
        assertThat(EnvProfiles.select(ps, "dev", "staging", "dev").source).isEqualTo("--env");
        assertThat(EnvProfiles.select(ps, "dev", null, "staging").source).isEqualTo("GATF_ENV");
        assertThat(EnvProfiles.select(ps, "dev", " ", "staging").profile.getName()).isEqualTo("staging");
        assertThat(EnvProfiles.select(ps, "dev", null, null).source).isEqualTo("defaultProfile");
        assertThat(EnvProfiles.select(ps, null, null, null)).isNull();
    }

    @Test
    void cliEnvIsUsedAndAnExplicitUiChoiceWinsOverIt() throws Exception {
        EnvProfiles.setCliEnv("staging");
        GatfExecutorConfig c = json(JSON);
        EnvProfiles.apply(c);
        assertThat(c.getActiveProfile()).isEqualTo("staging");

        GatfExecutorConfig d = json(JSON);
        EnvProfiles.apply(d, "dev");
        assertThat(d.getActiveProfile()).isEqualTo("dev");
        assertThat(d.getBaseUrl()).isEqualTo("http://localhost:8080");
    }

    @Test
    void unknownProfileFailsAndListsTheDeclaredOnes() throws Exception {
        GatfExecutorConfig c = json(JSON);
        assertThatThrownBy(() -> EnvProfiles.apply(c, "prod"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("unknown environment profile 'prod'")
            .hasMessageContaining("dev, staging");
        assertThat(c.getBaseUrl()).isEqualTo("http://localhost:8080");
        assertThat(c.isProfilesResolved()).isFalse();
        assertThatThrownBy(() -> EnvProfiles.select(c.getProfiles(), null, null, "qa"))
            .hasMessageContaining("(from GATF_ENV)");
        assertThatThrownBy(() -> EnvProfiles.select(c.getProfiles(), "missing", null, null))
            .hasMessageContaining("(from defaultProfile)");
        EnvProfiles.setCliEnv("staging");
        assertThatThrownBy(() -> EnvProfiles.apply(c, "qa")).hasMessageContaining("(from the run's env choice)");
        assertThatThrownBy(() -> EnvProfiles.apply(c, "a/b")).hasMessageContaining("the run's env choice: invalid profile name");
    }

    @Test
    void envVarIsIgnoredWithoutProfilesButAnExplicitEnvIsNot() {
        assertThat(EnvProfiles.select(null, null, null, "staging")).isNull();
        assertThat(EnvProfiles.select(new EnvProfile[0], null, null, "staging")).isNull();
        assertThatThrownBy(() -> EnvProfiles.select(null, null, "staging", null))
            .hasMessageContaining("the config declares no profiles");
    }

    @Test
    void malformedNamesAndDeclarationsAreRefused() {
        assertThatThrownBy(() -> EnvProfiles.setCliEnv("../etc")).hasMessageContaining("--env: invalid profile name");
        assertThatThrownBy(() -> EnvProfiles.setCliEnv("")).isInstanceOf(IllegalArgumentException.class);
        EnvProfile a = new EnvProfile("dev", null), b = new EnvProfile("dev", null), blank = new EnvProfile(" ", null);
        assertThatThrownBy(() -> EnvProfiles.select(new EnvProfile[] {a, b}, null, "dev", null))
            .hasMessageContaining("duplicate profile name 'dev'");
        assertThatThrownBy(() -> EnvProfiles.select(new EnvProfile[] {blank}, null, "dev", null))
            .hasMessageContaining("profiles: invalid profile name");
    }

    @Test
    void unknownAndForbiddenOverrideKeysAreRefused() throws Exception {
        GatfExecutorConfig typo = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"baseURL\":\"http://y\"}}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(typo, "x")).hasMessageContaining("unknown config key 'baseURL'");
        GatfExecutorConfig nested = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"profiles\":[]}}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(nested, "x")).hasMessageContaining("'profiles' cannot be set");
        GatfExecutorConfig dflt = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"defaultProfile\":\"x\"}}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(dflt, "x")).hasMessageContaining("'defaultProfile' cannot be set");
        GatfExecutorConfig notObj = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":[1]}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(notObj, "x")).hasMessageContaining("overrides must be an object");
    }

    @Test
    void aBadValueNeverAppearsInTheError() throws Exception {
        GatfExecutorConfig c = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"numConcurrentExecutions\":\"s3cr3t-Value\"}}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(c, "x"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("profile 'x': overrides do not fit the config")
            .hasMessageNotContaining("s3cr3t")
            .satisfies(e -> assertThat(e.getCause()).isNull());
        GatfExecutorConfig x = xml("<gatf-execute-config><profiles><profiles><name>x</name><overrides>"
            + "<httpRequestTimeout>s3cr3t-Value</httpRequestTimeout></overrides></profiles></profiles></gatf-execute-config>");
        assertThatThrownBy(() -> EnvProfiles.apply(x, "x")).hasMessageNotContaining("s3cr3t");
    }

    @Test
    void applyIsOncePerConfigAndRepublishes() throws Exception {
        GatfExecutorConfig c = json(JSON);
        EnvProfiles.apply(c, "staging");
        c.setNumConcurrentExecutions(9);          // e.g. --workers after the overlay
        EnvProfiles.reset();
        EnvProfiles.apply(c, "dev");              // a later call (doExecute after execute) changes nothing
        assertThat(c.getActiveProfile()).isEqualTo("staging");
        assertThat(c.getNumConcurrentExecutions()).isEqualTo(9);
        assertThat(EnvProfiles.active()).isEqualTo("staging");
    }

    @Test
    void aRunWithoutAProfileClearsThePublishedName() throws Exception {
        EnvProfiles.apply(json(JSON), "staging");
        assertThat(EnvProfiles.active()).isEqualTo("staging");
        EnvProfiles.apply(json("{\"baseUrl\":\"http://a\"}"));
        assertThat(EnvProfiles.active()).isNull();
    }

    @Test
    void xmlConfigSavedAsJsonAndBackKeepsItsProfiles() throws Exception {
        // the UI saves a loaded config back (sometimes in the other format): overrides must survive both ways
        String asJson = OM.writeValueAsString(xml(XML));
        assertThat(asJson).contains("\"seleniumScripts\":[\"smoke.sel\"]");
        GatfExecutorConfig fromJson = json(asJson);
        EnvProfiles.apply(fromJson, "staging");
        assertStaging(fromJson, false);

        String asXml = XOM.writeValueAsString(json(JSON));
        GatfExecutorConfig fromXml = xml(asXml);
        EnvProfiles.apply(fromXml, "staging");
        assertStaging(fromXml, false);   // XML has no null: a removed key can't be written, so it reads back absent

        String xmlAgain = XOM.writeValueAsString(xml(XML));
        GatfExecutorConfig again = xml(xmlAgain);
        EnvProfiles.apply(again, "staging");
        assertStaging(again, false);
    }

    @Test
    void setterAliasesSetTheirFieldAndNeverFlipIt() throws Exception {
        // verifier M1: "seleniumExecutor" is the documented alias of isSeleniumExecutor; it was silently set to false
        GatfExecutorConfig c = json("{\"isSeleniumExecutor\":true,\"isOrderByFileName\":false,\"profiles\":[{\"name\":\"x\","
            + "\"overrides\":{\"seleniumExecutor\":true,\"orderByFileName\":true}}]}");
        EnvProfiles.apply(c, "x");
        assertThat(c.isSeleniumExecutor()).isTrue();
        assertThat(c.isOrderByFileName()).isTrue();
        GatfExecutorConfig off = xml("<gatf-execute-config><isSeleniumExecutor>true</isSeleniumExecutor><profiles><profiles><name>x</name>"
            + "<overrides><seleniumExecutor>false</seleniumExecutor></overrides></profiles></profiles></gatf-execute-config>");
        EnvProfiles.apply(off, "x");
        assertThat(off.isSeleniumExecutor()).isFalse();
        GatfExecutorConfig both = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"seleniumExecutor\":true,\"isSeleniumExecutor\":false}}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(both, "x")).hasMessageContaining("'isSeleniumExecutor' is set twice");
        // an alias round-trips through a save in the other format as its field
        GatfExecutorConfig saved = xml(XOM.writeValueAsString(json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"seleniumExecutor\":true}}]}")));
        EnvProfiles.apply(saved, "x");
        assertThat(saved.isSeleniumExecutor()).isTrue();
    }

    @Test
    void aTopLevelNullIsRefusedAndAMapNullRemoves() throws Exception {
        GatfExecutorConfig c = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"traceNetwork\":null}}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(c, "x")).hasMessageContaining("'traceNetwork' is null");
        assertThat(c.isTraceNetwork()).isTrue();
    }

    @Test
    void aNestedBindingErrorNamesThePathOnly() throws Exception {
        GatfExecutorConfig c = json("{\"profiles\":[{\"name\":\"x\",\"overrides\":{\"gatfTestDataConfig\":{\"globalVariables\":[\"s3cr3t\"]}}}]}");
        assertThatThrownBy(() -> EnvProfiles.apply(c, "x"))
            .hasMessageEndingWith("at gatfTestDataConfig.globalVariables")
            .hasMessageNotContaining("s3cr3t").hasMessageNotContaining("com.gatf");
    }

    @Test
    void protectedIsAFlagOnly() throws Exception {
        GatfExecutorConfig c = json("{\"profiles\":[{\"name\":\"prod\",\"protected\":true,\"overrides\":{\"baseUrl\":\"https://p\"}}]}");
        assertThat(c.getProfiles()[0].isProtected()).isTrue();
        EnvProfiles.apply(c, "prod");
        assertThat(c.getBaseUrl()).isEqualTo("https://p");
        assertThat(EnvProfiles.activeProtected()).isTrue();
        assertThat(OM.writeValueAsString(c)).contains("\"protected\":true");
    }

    @Test
    void twoProfilesGiveTheSameSuiteTwoBaseUrls() throws Exception {
        String src = "{\"baseUrl\":\"http://unused\",\"profiles\":["
            + "{\"name\":\"dev\",\"overrides\":{\"baseUrl\":\"http://dev.local\"}},"
            + "{\"name\":\"staging\",\"overrides\":{\"baseUrl\":\"https://staging.example\"}}]}";
        String[] got = Arrays.stream(new String[] {"dev", "staging"}).map(p -> {
            try { GatfExecutorConfig c = json(src); EnvProfiles.apply(c, p); return c.getBaseUrl(); }
            catch (Exception e) { throw new AssertionError(e); }
        }).toArray(String[]::new);
        assertThat(got).containsExactly("http://dev.local", "https://staging.example");
    }
}

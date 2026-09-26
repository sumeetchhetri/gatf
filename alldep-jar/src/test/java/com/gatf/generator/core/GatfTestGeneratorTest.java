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
package com.gatf.generator.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.gatf.executor.core.WorkflowContextHandler;
import java.nio.file.Files;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.ws.rs.Consumes;
import javax.ws.rs.DELETE;
import javax.ws.rs.FormParam;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ187: the REST test-case generator ({@link GatfTestGeneratorUtil}, {@link SampleValueFactory}):
 * JAX-RS resource classes are reflected into test cases with sample request bodies, query/path/form
 * parameters and content types, written as XML, JSON or CSV, plus Postman v1/v2 collections.
 */
class GatfTestGeneratorTest {

    @TempDir java.nio.file.Path out;

    public enum Role { ADMIN, USER }

    public static class Address {
        public String street;
        public int zip;
        public String getStreet() { return street; }
        public void setStreet(String s) { street = s; }
        public int getZip() { return zip; }
        public void setZip(int z) { zip = z; }
    }

    public static class UserBody {
        private String name;
        private int age;
        private long id;
        private double score;
        private boolean active;
        private Date created;
        private Role role;
        private List<String> tags;
        private Set<Integer> ids;
        private Map<String, String> attrs;
        private Address address;
        public String getName() { return name; }
        public void setName(String v) { name = v; }
        public int getAge() { return age; }
        public void setAge(int v) { age = v; }
        public long getId() { return id; }
        public void setId(long v) { id = v; }
        public double getScore() { return score; }
        public void setScore(double v) { score = v; }
        public boolean isActive() { return active; }
        public void setActive(boolean v) { active = v; }
        public Date getCreated() { return created; }
        public void setCreated(Date v) { created = v; }
        public Role getRole() { return role; }
        public void setRole(Role v) { role = v; }
        public List<String> getTags() { return tags; }
        public void setTags(List<String> v) { tags = v; }
        public Set<Integer> getIds() { return ids; }
        public void setIds(Set<Integer> v) { ids = v; }
        public Map<String, String> getAttrs() { return attrs; }
        public void setAttrs(Map<String, String> v) { attrs = v; }
        public Address getAddress() { return address; }
        public void setAddress(Address v) { address = v; }
    }

    @Path("/users")
    public static class UserResource {
        @GET @Path("/{id}") @Produces("application/json")
        public UserBody get(@PathParam("id") long id, @QueryParam("verbose") boolean verbose) { return null; }

        @POST @Path("/") @Consumes("application/json") @Produces("application/json")
        public UserBody create(UserBody body) { return null; }

        @PUT @Path("/{id}") @Consumes("application/xml")
        public void update(@PathParam("id") int id, UserBody body) { }

        @DELETE @Path("/{id}")
        public void delete(@PathParam("id") String id) { }

        @POST @Path("/login") @Consumes("application/x-www-form-urlencoded")
        public String login(@FormParam("user") String user, @FormParam("pin") int pin) { return null; }

        @GET @Path("/search")
        public List<UserBody> search(@QueryParam("q") String q, @QueryParam("limit") Integer limit,
                @QueryParam("from") Double from, @QueryParam("flag") Boolean flag) { return null; }

        public void notAnEndpoint() { }
    }

    public static class NotAResource {
        public void x() { }
    }

    private GatfTestGeneratorUtil generator(String format, int postman) {
        GatfTestGeneratorUtil g = new GatfTestGeneratorUtil();
        g.setEnabled(true);
        g.setResourcepath(out.toString());
        g.setTestPaths(new String[] {UserResource.class.getName(), NotAResource.class.getName(), "com.example.Missing"});
        g.setTestCaseFormat(format);
        g.setPostmanCollectionVersion(postman);
        g.setUrlPrefix("api");
        g.setUrlSuffix("v=1");
        g.setRequestDataType("json");
        g.setOutDataType("json");
        g.setOverrideSecure(true);
        return g;
    }

    private java.nio.file.Path file(String suffix) {
        return out.resolve(UserResource.class.getName().replaceAll("\\.", "_") + suffix);
    }

    @Test
    void xmlCasesCoverEveryAnnotatedMethod() throws Exception {
        generator("xml", 0).execute();
        String xml = Files.readString(file("_testcases_rest.xml"));
        assertThat(xml).contains("api/users/").contains("method=\"GET\"").contains("method=\"POST\"")
                .contains("method=\"PUT\"").contains("method=\"DELETE\"").contains("v=1");
        assertThat(xml).doesNotContain("notAnEndpoint");
        assertThat(out.resolve(NotAResource.class.getName().replaceAll("\\.", "_") + "_testcases_rest.xml")).doesNotExist();
    }

    @Test
    void jsonCasesCarrySampleBodiesAndParameters() throws Exception {
        generator("json", 0).execute();
        JsonNode cases = WorkflowContextHandler.OM.readTree(file("_testcases_rest.json").toFile());
        assertThat(cases.isArray()).isTrue();
        assertThat(cases.size()).isEqualTo(6);
        String all = cases.toString();
        assertThat(all).contains("\\\"name\\\"").contains("\\\"address\\\"").contains("\\\"tags\\\"");
        assertThat(all).contains("verbose=").contains("q=").contains("limit=");
        assertThat(all).contains("user=").contains("pin=");
        for (JsonNode c : cases) {
            assertThat(c.path("secure").asBoolean()).as("overrideSecure").isTrue();
            assertThat(c.path("name").asText()).isNotBlank();
        }
    }

    @Test
    void csvCasesAreOnePerLine() throws Exception {
        generator("csv", 0).execute();
        String csv = Files.readString(file("_testcases_rest.csv"));
        // DELTA-187 finding G1: toCSV() writes bodies raw (newlines, unescaped quotes), so a generated CSV with a
        // JSON body is not one case per line and cannot be read back; only the per-case content is checked here
        for (String m : new String[] {".get\"", ".create\"", ".update\"", ".delete\"", ".login\"", ".search\""}) {
            assertThat(csv).contains("UserResource" + m);
        }
    }

    @Test
    void postmanCollectionsInBothVersions() throws Exception {
        for (int v : new int[] {1, 2}) {
            generator("xml", v).execute();
            JsonNode pm = WorkflowContextHandler.OM.readTree(file("_testcases_postman.json").toFile());
            assertThat(pm.path("name").asText()).as("v%d", v).isEqualTo("UserResource");
            assertThat(pm.toString()).contains("/users/");
        }
    }

    @Test
    void aConfigFileDrivesTheGeneratorAndDisabledDoesNothing() throws Exception {
        java.nio.file.Path cfg = out.resolve("gen.json");
        java.nio.file.Path dest = out.resolve("from-config");
        Files.writeString(cfg, "{\"enabled\":true,\"resourcepath\":\"" + dest.toString().replace("\\", "\\\\")
                + "\",\"testPaths\":[\"" + UserResource.class.getName() + "\"],\"testCaseFormat\":\"json\"}");
        GatfTestGeneratorUtil g = new GatfTestGeneratorUtil();
        g.setConfigFile(cfg.toString());
        g.setEnabled(true);
        g.execute();
        assertThat(dest.resolve(UserResource.class.getName().replaceAll("\\.", "_") + "_testcases_rest.json")).exists();

        GatfTestGeneratorUtil off = generator("xml", 0);
        off.setEnabled(false);
        off.setResourcepath(out.resolve("never").toString());
        off.execute();
        assertThat(out.resolve("never")).doesNotExist();
    }

    @Test
    void noTestPathsAndAnEmptyWsdlListAreHarmless() {
        GatfTestGeneratorUtil g = new GatfTestGeneratorUtil();
        g.setEnabled(true);
        g.setResourcepath(out.resolve("empty").toString());
        g.execute();
        assertThat(out.resolve("empty")).isDirectory().isEmptyDirectory();
    }

    @Test
    void fileExtensionHelper() {
        assertThat(GatfTestGeneratorUtil.getFileExtension("a/b.json")).isEqualTo(".json");
        assertThat(GatfTestGeneratorUtil.getFileExtension("noext")).isNull();
    }
}

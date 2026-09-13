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

import java.io.IOException;
import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.dataformat.xml.deser.FromXmlParser;
import com.fasterxml.jackson.dataformat.xml.ser.ToXmlGenerator;

/**
 * Δ173: one named environment profile (dev, staging, prod, ...) declared in the executor config's {@code profiles}.
 * Its {@code overrides} hold any executor-config keys; when the profile is selected they are overlaid on the config
 * (scalars replace, maps and nested objects merge, lists replace). {@code protected} only marks the profile (for
 * example a production one); nothing here enforces it.
 */
@JsonAutoDetect(getterVisibility=Visibility.NONE, fieldVisibility=Visibility.ANY, isGetterVisibility=Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class EnvProfile implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Profile name, selected with `--env`, `GATF_ENV` or `defaultProfile`: letters, digits, `.`, `_` and `-`, at most 64 characters, unique. */
    private String name;

    /** Optional note shown next to the name in the Execute view's environment list. */
    private String description;

    /** Marks the profile as protected (for example production); a flag only for now, shown in the run header. */
    @JsonProperty("protected")
    private Boolean protectedProfile;

    /** Executor-config keys this profile sets, written as in the config itself (for example `baseUrl`, `gatfTestDataConfig`, `extraProperties`). `profiles` and `defaultProfile` cannot be set. */
    @SuppressWarnings("serial")
    @JsonDeserialize(using = Overrides.Deser.class)
    @JsonSerialize(using = Overrides.Ser.class)
    private Overrides overrides;

    public EnvProfile() {}

    public EnvProfile(String name, Overrides overrides) {
        this.name = name;
        this.overrides = overrides;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    /** True when the profile is marked {@code protected} (flag only, see the class comment). */
    public boolean isProtected() { return Boolean.TRUE.equals(protectedProfile); }

    public Overrides getOverrides() { return overrides; }
    public void setOverrides(Overrides overrides) { this.overrides = overrides; }

    /**
     * The overrides exactly as written: the raw tree tells the overlay which keys the profile sets (so a profile can
     * set {@code false} or {@code 0}), and {@code xml} says which mapper's shape the tree has.
     */
    public static final class Overrides implements Serializable {
        private static final long serialVersionUID = 1L;
        public final JsonNode raw;
        public final boolean xml;

        public Overrides(JsonNode raw, boolean xml) {
            this.raw = raw;
            this.xml = xml;
        }

        public static final class Deser extends JsonDeserializer<Overrides> {
            @Override
            public Overrides deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
                boolean xml = p instanceof FromXmlParser;
                JsonNode n = ctxt.readTree(p);
                return new Overrides(n, xml);
            }
        }

        public static final class Ser extends JsonSerializer<Overrides> {
            @Override
            public void serialize(Overrides v, JsonGenerator g, SerializerProvider sp) throws IOException {
                if (v == null || v.raw == null) { g.writeNull(); return; }
                JsonNode n;
                try {
                    // keep the shape the target format reads back (an XML config saved as JSON, or the reverse)
                    n = g instanceof ToXmlGenerator ? EnvProfiles.xmlShape(v) : EnvProfiles.jsonShape(v);
                } catch (RuntimeException | IOException e) {
                    n = v.raw;   // a profile that does not bind is reported when it is selected, not on save
                }
                g.writeTree(n);
            }
        }
    }
}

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
package com.gatf.db;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Δ184: one statement plus its bind values, immutable.
 *
 * <p>Binds:
 * <ul>
 * <li><b>positional</b> {@code ?}: values from {@link Builder#bind(Object...)} in order (the count must match);</li>
 * <li><b>named</b> {@code :name}: values from {@link Builder#named(Function)} (workflow variables, a map, ...).</li>
 * </ul>
 * With {@link Builder#strict(boolean) strict} binds (the default for new callers such as Δ185), an unknown
 * {@code :name} fails. The legacy data-source paths use lenient binds: an unknown {@code :name} stays text, so
 * existing SQL with {@code :} in it (Oracle {@code :new} in a trigger, say) runs as before.
 *
 * <p>{@code target} is the store-specific object name: the Mongo collection; unused by JDBC.
 */
public final class DbQuery {

    private static final Function<String, Optional<Object>> NONE = n -> Optional.empty();

    private final String text;
    private final String target;
    private final List<Object> positional;
    private final Function<String, Optional<Object>> named;
    private final boolean strict;
    private final boolean readOnly;
    private final int timeoutSec;
    private final int maxRows;
    private final boolean asText;

    private DbQuery(Builder b) {
        this.text = b.text;
        this.target = b.target;
        this.positional = b.positional == null ? null : Collections.unmodifiableList(new ArrayList<>(b.positional));
        this.named = b.named == null ? NONE : b.named;
        this.strict = b.strict;
        this.readOnly = b.readOnly;
        this.timeoutSec = b.timeoutSec;
        this.maxRows = b.maxRows;
        this.asText = b.asText;
    }

    public static Builder of(String text) {
        return new Builder(text);
    }

    public String text() { return text; }
    public String target() { return target; }
    /** Positional values, or null when the caller passed none (then {@code ?} is left to the driver). */
    public List<Object> positional() { return positional; }
    public Function<String, Optional<Object>> named() { return named; }
    public boolean strict() { return strict; }
    /**
     * Read-only: JDBC refuses anything but a single query with no data-changing keyword at any depth
     * ({@link SqlKind#isReadOnlySafe}) and runs it in a read-only transaction that is always rolled back; Mongo runs
     * find/aggregate only and refuses $out/$merge.
     */
    public boolean readOnly() { return readOnly; }
    /** Per-statement timeout override in seconds; -1 uses {@link DbConfig#queryTimeoutSec()}. */
    public int timeoutSec() { return timeoutSec; }
    /** Max rows to fetch; 0 = all. */
    public int maxRows() { return maxRows; }
    /** Map every value to a string the way the legacy providers did (scalars via {@code getString}). */
    public boolean asText() { return asText; }

    /** Masked statement for logs and errors (binds are never shown, only their count). */
    @Override
    public String toString() {
        int n = positional == null ? 0 : positional.size();
        return DbMask.mask(text) + (target != null ? " on " + target : "") + (n > 0 ? " [" + n + " positional binds]" : "");
    }

    public static final class Builder {
        private final String text;
        private String target;
        private List<Object> positional;
        private Function<String, Optional<Object>> named;
        private boolean strict = true;
        private boolean readOnly;
        private int timeoutSec = -1;
        private int maxRows;
        private boolean asText;

        private Builder(String text) {
            if (text == null || text.trim().isEmpty()) {
                throw new DbException("query cannot be empty");
            }
            this.text = text;
        }

        public Builder target(String v) { this.target = v; return this; }

        public Builder bind(Object... values) {
            if (positional == null) positional = new ArrayList<>();
            Collections.addAll(positional, values);
            return this;
        }

        public Builder bind(List<?> values) {
            if (values != null) {
                if (positional == null) positional = new ArrayList<>();
                positional.addAll(values);
            }
            return this;
        }

        public Builder named(Function<String, Optional<Object>> lookup) { this.named = lookup; return this; }

        /** Named binds from a map; a key present with a null value binds SQL NULL. */
        public Builder named(Map<String, ?> values) {
            if (values != null) {
                this.named = n -> values.containsKey(n) ? Optional.of(values.get(n) == null ? DbValues.NULL : values.get(n)) : Optional.empty();
            }
            return this;
        }

        public Builder strict(boolean v) { this.strict = v; return this; }
        public Builder readOnly(boolean v) { this.readOnly = v; return this; }
        public Builder timeoutSec(int v) { this.timeoutSec = v; return this; }
        public Builder maxRows(int v) { this.maxRows = Math.max(0, v); return this; }
        public Builder asText(boolean v) { this.asText = v; return this; }

        public DbQuery build() {
            return new DbQuery(this);
        }
    }
}

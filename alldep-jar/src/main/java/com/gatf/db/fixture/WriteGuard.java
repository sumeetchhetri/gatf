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
package com.gatf.db.fixture;

import com.gatf.db.DbException;

/**
 * Δ201: the one gate every fixture write (seed, restore, teardown) passes. A write needs {@code allowWrites: true} on
 * the data source, and is refused outright while the active environment profile (Δ173) is marked {@code protected},
 * whatever the data source says. Reads (snapshot, diff, the query console) never come here.
 */
public final class WriteGuard {

    private WriteGuard() {
    }

    /**
     * @param action          what is being attempted, for the message ({@code "db seed"})
     * @param dsn             data-source name
     * @param allowWrites     the data source's {@code allowWrites} flag
     * @param profile         the active profile's name, or null
     * @param profileProtected whether that profile is marked {@code protected}
     * @throws DbException when the write is not allowed
     */
    public static void check(String action, String dsn, boolean allowWrites, String profile, boolean profileProtected) {
        if (profileProtected) {
            throw new DbException(action + " refused on data source '" + dsn + "': the active environment profile"
                    + (profile == null || profile.isEmpty() ? "" : " '" + profile + "'")
                    + " is marked protected, and GATF never writes to a database under a protected profile");
        }
        if (!allowWrites) {
            throw new DbException(action + " refused on data source '" + dsn + "': it is read-only for fixtures; set "
                    + "allowWrites: true on the data source to let GATF seed and restore it");
        }
    }
}

/*
 * (c) Copyright 2026 Multiversio LLC. All rights reserved.
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 2 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */
package io.tileverse.geoserver.web.storage.browser;

import java.util.Map;

/** What the browser knows of the format values of one file: what the columns found in it, or why its read failed. */
sealed interface FileDetails {

    /** What the columns found in a file. The shared cache keeps it: it holds until the file changes. */
    sealed interface Read extends FileDetails {}

    /** The values read, by column key. */
    record Values(Map<String, ColumnValue> byColumn) implements Read {

        public Values {
            byColumn = Map.copyOf(byColumn);
        }
    }

    /** A file rejected by the store, such as a TIFF that is no COG: the reason shows across its format cells. */
    record Rejected(String reason) implements Read {}

    /** A failed read, such as a 403 or a truncated file: "unavailable" and the reason show across its format cells. */
    record Unavailable(String reason) implements FileDetails {}
}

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
package io.tileverse.geoserver.web.storage.migration;

import java.io.Serializable;

/**
 * Choices made on the page for a check or a migration.
 *
 * @param copyEnvironmentCredentials whether the credentials found in the environment of the server are copied into the
 *     migrated stores
 */
public record MigrationOptions(boolean copyEnvironmentCredentials) implements Serializable {

    /** The choices of a page left as it opens. */
    public static final MigrationOptions DEFAULTS = new MigrationOptions(true);
}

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

/** One setting of the environment as the server sees it. The value is already masked when the setting is a secret. */
public record EnvironmentSetting(String name, String value, Origin origin) implements Serializable {

    /** Where the server reads the setting from. */
    public enum Origin {
        ENVIRONMENT_VARIABLE,
        SYSTEM_PROPERTY
    }
}

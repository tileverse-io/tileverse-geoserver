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

import java.io.IOException;

/**
 * Thrown by {@link FileColumns#read} for a file rejected by the store, such as a TIFF that is no COG. The message is
 * the reason shown to the user in place of the values of the file.
 *
 * <p>It is an {@link IOException}, like the format errors of the Java library, such as {@code ZipException}.
 */
public class FileRejectedException extends IOException {

    private static final long serialVersionUID = 1L;

    public FileRejectedException(String reason) {
        super(reason);
    }
}

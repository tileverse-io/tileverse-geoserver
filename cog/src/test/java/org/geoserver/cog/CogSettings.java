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
package org.geoserver.cog;

import java.io.Serializable;

/**
 * Stands in for the settings class of the community module: the same names, the range reader enum with its mixed-case
 * constants, and the two properties with their accessors. The migration reads and rebuilds these objects by reflection.
 */
public class CogSettings implements Serializable {

    private static final long serialVersionUID = 1L;

    /** The range readers of the community module. */
    public enum RangeReaderType {
        HTTP,
        S3,
        GS,
        Azure
    }

    /** Whether the store reads through the caching stream of the community module. */
    protected boolean useCachingStream = false;

    /** The range reader of the store. */
    protected RangeReaderType rangeReaderSettings = RangeReaderType.HTTP;

    public RangeReaderType getRangeReaderSettings() {
        return rangeReaderSettings;
    }

    public void setRangeReaderSettings(RangeReaderType rangeReaderSettings) {
        this.rangeReaderSettings = rangeReaderSettings;
    }

    public boolean isUseCachingStream() {
        return useCachingStream;
    }

    public void setUseCachingStream(boolean useCachingStream) {
        this.useCachingStream = useCachingStream;
    }
}

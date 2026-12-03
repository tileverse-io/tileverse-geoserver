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
package io.tileverse.geoserver.cog.migration;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/**
 * The range readers of the community COG module, one per backend, with the storage provider of the COG store for the
 * same backend.
 */
enum RangeReaderKind {
    HTTP("HTTP", "http"),
    S3("S3", "s3"),
    GS("GS", "gcs"),
    AZURE("Azure", "azure");

    private static final Set<String> GOOGLE_HOSTS = Set.of("storage.googleapis.com", "storage.cloud.google.com");

    /** The constant name of the range reader enum of the community module, in its mixed case. */
    private final String communityName;

    /** The value of {@code storage.provider} for this backend. */
    private final String provider;

    RangeReaderKind(String communityName, String provider) {
        this.communityName = communityName;
        this.provider = provider;
    }

    String communityName() {
        return communityName;
    }

    String provider() {
        return provider;
    }

    static Optional<RangeReaderKind> ofCommunityName(String name) {
        return Arrays.stream(values())
                .filter(kind -> kind.communityName.equals(name))
                .findFirst();
    }

    /**
     * The range reader matching the scheme or the host of a location. A location without a known scheme or host is read
     * over HTTP, the default of the community module. An S3 bucket named in an HTTP host is not recognized: such a
     * location reads over HTTP as well.
     */
    static RangeReaderKind inferredFrom(String location) {
        CommunityLocation parsed = CommunityLocation.of(location);
        String scheme = parsed.scheme();
        String host = parsed.host();
        if ("s3".equals(scheme)) {
            return S3;
        }
        if ("gs".equals(scheme) || GOOGLE_HOSTS.contains(host)) {
            return GS;
        }
        if (host.endsWith(CommunityLocation.AZURE_HOST_SUFFIX)) {
            return AZURE;
        }
        return HTTP;
    }
}

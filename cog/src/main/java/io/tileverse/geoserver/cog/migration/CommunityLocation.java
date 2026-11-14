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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

/**
 * The location of a community store: its URL without the prefix of the community module. The range readers of
 * imageio-ext find their backend, bucket, region and account in its scheme, host and query. A text that is not a valid
 * URI has no scheme and no host, but keeps its query.
 */
final class CommunityLocation {

    static final String AZURE_HOST_SUFFIX = ".blob.core.windows.net";

    private static final String AMAZON_DOMAIN = ".amazonaws.com";
    private static final List<String> PATH_STYLE_HOST_PREFIXES = List.of("s3.", "s3-");
    private static final List<String> VIRTUAL_HOST_MARKERS = List.of(".s3-", ".s3.");
    private static final char QUERY_START = '?';

    /** The location as written in the store. */
    private final String text;

    /** The parsed location, empty when the text is not a valid URI. */
    private final Optional<URI> uri;

    private CommunityLocation(String text) {
        this.text = Objects.requireNonNull(text, "text");
        this.uri = parse(text);
    }

    static CommunityLocation of(String text) {
        return new CommunityLocation(text);
    }

    String text() {
        return text;
    }

    /** The scheme in lower case, empty when there is none. */
    String scheme() {
        String scheme = uri.map(URI::getScheme).orElse("");
        return scheme.toLowerCase(Locale.ROOT);
    }

    /** The host in lower case, empty when there is none. */
    String host() {
        return rawHost().toLowerCase(Locale.ROOT);
    }

    boolean isHttp() {
        return scheme().startsWith("http");
    }

    /** The text after the first "?", as written; empty when there is none. */
    String query() {
        int queryStart = text.indexOf(QUERY_START);
        if (queryStart < 0) {
            return "";
        }
        return text.substring(queryStart + 1);
    }

    /** The value of a query parameter, the name in any case. */
    Optional<String> parameter(String name) {
        return parameterOf(query(), name);
    }

    /** The values of the query parameters, as written, in order. */
    List<String> parameterValues() {
        List<String> values = new ArrayList<>();
        for (String parameter : parameters(query())) {
            int separator = parameter.indexOf('=');
            if (separator >= 0) {
                values.add(parameter.substring(separator + 1));
            }
        }
        return values;
    }

    /** The text up to the first "?". */
    String withoutQuery() {
        int queryStart = text.indexOf(QUERY_START);
        if (queryStart < 0) {
            return text;
        }
        return text.substring(0, queryStart);
    }

    /** The text with its query replaced by {@link MigrationPlan#MASK}; the text itself when the query is empty. */
    String withQueryMasked() {
        if (query().isEmpty()) {
            return text;
        }
        return withoutQuery() + QUERY_START + MigrationPlan.MASK;
    }

    /**
     * The region named by the amazonaws host of an http(s) location, as parsed by the S3 reader: the first label after
     * "s3." or "s3-" at the start of a path-style host, or the text between ".s3-" or ".s3." and the domain in a
     * virtual-hosted host.
     */
    Optional<String> regionInHost() {
        String host = isHttp() ? host() : "";
        int domainStart = host.indexOf(AMAZON_DOMAIN);
        int regionStart = regionStartIn(host);
        if (regionStart < 0 || regionStart >= domainStart) {
            return Optional.empty();
        }
        String regionPart = host.substring(regionStart, domainStart);
        if (isPathStyle(host)) {
            return Optional.of(firstLabelOf(regionPart));
        }
        return Optional.of(regionPart);
    }

    /** The account named by the host of an Azure blob URL, in the case of the URL; empty for another host. */
    Optional<String> azureAccount() {
        String host = rawHost();
        boolean blobHost = host().endsWith(AZURE_HOST_SUFFIX);
        int suffixStart = host.length() - AZURE_HOST_SUFFIX.length();
        if (!blobHost || suffixStart == 0) {
            return Optional.empty();
        }
        return Optional.of(host.substring(0, suffixStart));
    }

    /** The value of a parameter of a query string, the name in any case. */
    static Optional<String> parameterOf(String query, String name) {
        for (String parameter : parameters(query)) {
            int separator = parameter.indexOf('=');
            String parameterName = separator < 0 ? parameter : parameter.substring(0, separator);
            if (parameterName.equalsIgnoreCase(name)) {
                String value = separator < 0 ? "" : parameter.substring(separator + 1);
                return Optional.of(value);
            }
        }
        return Optional.empty();
    }

    private static List<String> parameters(String query) {
        if (query.isEmpty()) {
            return List.of();
        }
        return List.of(query.split("&"));
    }

    private String rawHost() {
        String host = uri.map(URI::getHost).orElse(null);
        return Objects.requireNonNullElse(host, "");
    }

    /** Where the region would start in an S3 host, -1 when the host is not an S3 host. */
    private static int regionStartIn(String host) {
        if (isPathStyle(host)) {
            return PATH_STYLE_HOST_PREFIXES.get(0).length();
        }
        for (String marker : VIRTUAL_HOST_MARKERS) {
            int markerStart = host.indexOf(marker);
            if (markerStart >= 0) {
                return markerStart + marker.length();
            }
        }
        return -1;
    }

    private static boolean isPathStyle(String host) {
        return PATH_STYLE_HOST_PREFIXES.stream().anyMatch(host::startsWith);
    }

    private static String firstLabelOf(String hostPart) {
        int labelEnd = hostPart.indexOf('.');
        return labelEnd < 0 ? hostPart : hostPart.substring(0, labelEnd);
    }

    private static Optional<URI> parse(String location) {
        try {
            return Optional.of(new URI(location));
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }
}

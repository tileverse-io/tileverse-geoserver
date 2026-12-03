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
package io.tileverse.geoserver.cog.web;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;

import io.tileverse.storage.RangeReader;

import io.tileverse.cog.CogImage;
import io.tileverse.cog.CogImageSummary;
import io.tileverse.cog.CogImageSummary.PixelSize;
import io.tileverse.cog.CogVerificationException;

import io.tileverse.geoserver.web.storage.browser.ColumnSort;
import io.tileverse.geoserver.web.storage.browser.ColumnValue;
import io.tileverse.geoserver.web.storage.browser.FileColumn;
import io.tileverse.geoserver.web.storage.browser.FileColumns;
import io.tileverse.geoserver.web.storage.browser.FileRejectedException;

/**
 * The COG columns of the storage browser: the size, bands, compression, overviews, resolution and CRS of a {@code .tif}
 * file. The file is opened as the COG store opens it, and opening verifies its layout. A file rejected by the
 * verification has no values: the browser shows the reason in their place.
 */
public final class CogFileColumns implements FileColumns {

    private static final long serialVersionUID = 1L;

    static final String SIZE = "size";
    static final String BANDS = "bands";
    static final String COMPRESSION = "compression";
    static final String OVERVIEWS = "overviews";
    static final String RESOLUTION = "resolution";
    static final String CRS = "crs";

    // The number format is explicit because the default one stops at three decimals, and a size in degrees needs more.
    private static final String ONE_SIZE = "{0,number,#,##0.###############}{1}";
    private static final String TWO_SIZES = "{0,number,#,##0.###############} x {1,number,#,##0.###############}{2}";

    private static final MathContext SIX_DIGITS = new MathContext(6);

    private static final List<FileColumn> COLUMNS = List.of(
            new FileColumn(SIZE, "CogFileColumns.size", ColumnSort.NUMBER),
            new FileColumn(BANDS, "CogFileColumns.bands", ColumnSort.NUMBER),
            new FileColumn(COMPRESSION, "CogFileColumns.compression", ColumnSort.TEXT),
            new FileColumn(OVERVIEWS, "CogFileColumns.overviews", ColumnSort.NUMBER),
            new FileColumn(RESOLUTION, "CogFileColumns.resolution", ColumnSort.NUMBER),
            new FileColumn(CRS, "CogFileColumns.crs", ColumnSort.TEXT));

    @Override
    public List<FileColumn> columns() {
        return COLUMNS;
    }

    @Override
    public boolean reads(String fileName) {
        String lowerCased = fileName.toLowerCase(Locale.ROOT);
        return lowerCased.endsWith(".tif") || lowerCased.endsWith(".tiff");
    }

    /**
     * Closing the image closes {@code file}. The browser closes it again after the read. A second close is harmless.
     *
     * @throws FileRejectedException for a file rejected by the verification, with the reason given by the engine
     */
    @Override
    public Map<String, ColumnValue> read(RangeReader file) throws IOException {
        try (CogImage image = CogImage.open(file)) {
            return valuesOf(image);
        } catch (CogVerificationException rejected) {
            throw new FileRejectedException(rejected.getMessage());
        }
    }

    private static Map<String, ColumnValue> valuesOf(CogImage image) {
        CogImageSummary summary = image.summary();
        Map<String, ColumnValue> values = new LinkedHashMap<>();
        values.put(SIZE, sizeOf(image));
        values.put(BANDS, bandsOf(summary));
        values.put(COMPRESSION, ColumnValue.text(summary.compressionName()));
        values.put(OVERVIEWS, overviewsOf(image));
        resolutionOf(summary).ifPresent(resolution -> values.put(RESOLUTION, resolution));
        values.put(CRS, ColumnValue.text(crsOf(summary)));
        return values;
    }

    private static ColumnValue sizeOf(CogImage image) {
        CogImage.Level full = image.levels().get(0);
        double pixels = (double) full.width() * full.height();
        return ColumnValue.formatted(pixels, "{0} x {1}", full.width(), full.height());
    }

    private static ColumnValue bandsOf(CogImageSummary summary) {
        int bands = summary.bands();
        return ColumnValue.formatted(bands, "{0} x {1}", bands, summary.sampleType());
    }

    /** The first level is the full-resolution image, not an overview. */
    private static ColumnValue overviewsOf(CogImage image) {
        int overviews = image.levels().size() - 1;
        return ColumnValue.count(overviews);
    }

    /**
     * The pixel size of the full-resolution image, in the unit of its CRS. The column sorts by the width of a pixel in
     * meters, whatever the unit. A size in an unknown unit has no sort number.
     */
    static Optional<ColumnValue> resolutionOf(CogImageSummary summary) {
        Optional<PixelSize> pixelSize = summary.pixelSize();
        if (pixelSize.isEmpty()) {
            return Optional.empty();
        }
        PixelSize size = pixelSize.get();
        Optional<GroundUnit> unit = unitOf(summary);
        if (unit.isEmpty()) {
            return Optional.of(resolutionWithoutUnit(size));
        }
        return Optional.of(resolutionIn(size, unit.get()));
    }

    private static Optional<GroundUnit> unitOf(CogImageSummary summary) {
        OptionalInt epsgCode = summary.epsgCode();
        if (epsgCode.isEmpty()) {
            return Optional.empty();
        }
        return GroundUnit.ofEpsg(epsgCode.getAsInt());
    }

    private static ColumnValue resolutionWithoutUnit(PixelSize size) {
        return resolutionValue(size, "", OptionalDouble.empty());
    }

    private static ColumnValue resolutionIn(PixelSize size, GroundUnit unit) {
        double meters = size.x() * unit.meters();
        return resolutionValue(size, unit.suffix(), OptionalDouble.of(meters));
    }

    /** A square pixel shows one size. */
    private static ColumnValue resolutionValue(PixelSize size, String unitSuffix, OptionalDouble meters) {
        BigDecimal x = sixDigitsOf(size.x());
        BigDecimal y = sixDigitsOf(size.y());
        // equals() would tell 10.0000 from 10.0 by their scale
        if (x.compareTo(y) == 0) {
            return new ColumnValue(ONE_SIZE, List.of(x, unitSuffix), meters);
        }
        return new ColumnValue(TWO_SIZES, List.of(x, y, unitSuffix), meters);
    }

    private static BigDecimal sixDigitsOf(double size) {
        BigDecimal exact = BigDecimal.valueOf(size);
        return exact.round(SIX_DIGITS);
    }

    static String crsOf(CogImageSummary summary) {
        if (summary.epsgCode().isPresent()) {
            return "EPSG:" + summary.epsgCode().getAsInt();
        }
        if (summary.geoKeys()) {
            return "user-defined";
        }
        return "none";
    }
}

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.storage.RangeReader;
import io.tileverse.storage.Storage;
import io.tileverse.storage.StorageException;
import io.tileverse.storage.StorageFactory;

import io.tileverse.cog.ByteArrayRangeReader;
import io.tileverse.cog.CogImageSummary;
import io.tileverse.cog.CogImageSummary.PixelSize;
import io.tileverse.cog.Fixtures;

import io.tileverse.geoserver.web.storage.browser.ColumnValue;
import io.tileverse.geoserver.web.storage.browser.FileColumn;
import io.tileverse.geoserver.web.storage.browser.FileRejectedException;

class CogFileColumnsTest {

    private final CogFileColumns columns = new CogFileColumns();

    @Test
    void readsTiffFilesOnly() {
        assertThat(columns.reads("scene.tif")).isTrue();
        assertThat(columns.reads("SCENE.TIFF")).isTrue();
        assertThat(columns.reads("scene.jp2")).isFalse();
    }

    @Test
    void readsACog() throws IOException {
        Map<String, ColumnValue> values = read(Fixtures.COG_DEFLATE);

        ColumnValue size = values.get(CogFileColumns.SIZE);
        ColumnValue bands = values.get(CogFileColumns.BANDS);
        assertThat(size.textIn(Locale.ENGLISH)).isEqualTo("1,024 x 1,024");
        assertThat(size.number()).isEqualTo(OptionalDouble.of(1024 * 1024));
        assertThat(bands.textIn(Locale.ENGLISH)).isEqualTo("3 x Byte");
        assertThat(bands.number()).isEqualTo(OptionalDouble.of(3));
        assertThat(values.get(CogFileColumns.COMPRESSION)).isEqualTo(ColumnValue.text("Deflate"));
        assertThat(values.get(CogFileColumns.OVERVIEWS)).isEqualTo(ColumnValue.count(2));
        assertThat(values.get(CogFileColumns.CRS)).isEqualTo(ColumnValue.text("EPSG:32633"));
        ColumnValue resolution = values.get(CogFileColumns.RESOLUTION);
        assertThat(resolution.textIn(Locale.ENGLISH)).isEqualTo("1 m");
        assertThat(resolution.number()).isEqualTo(OptionalDouble.of(1));
    }

    @Test
    void hasNoStatusColumn() {
        assertThat(columns.columns())
                .extracting(FileColumn::key)
                .containsExactly("size", "bands", "compression", "overviews", "resolution", "crs");
    }

    @Test
    void aRejectedFileGivesItsReason() {
        assertThatThrownBy(() -> read(Fixtures.REJECT_STRIPPED))
                .isInstanceOf(FileRejectedException.class)
                .hasMessageStartingWith("stripped TIFF");
    }

    // empty, one byte short of a header, and cut before the first IFD
    @ParameterizedTest
    @MethodSource("shortFiles")
    void aShortFileGivesItsReason(int length, String reason) throws IOException {
        byte[] whole = Files.readAllBytes(Fixtures.path(Fixtures.COG_DEFLATE));
        ByteArrayRangeReader cutOff = new ByteArrayRangeReader(Arrays.copyOf(whole, length));

        assertThatThrownBy(() -> columns.read(cutOff))
                .isInstanceOf(FileRejectedException.class)
                .hasMessageStartingWith(reason);
    }

    // the browser shows the file as unavailable, with the reason
    @Test
    void aReadFailureIsNoRejection() {
        RangeReader denied = new DeniedRangeReader();

        assertThatThrownBy(() -> columns.read(denied))
                .isInstanceOf(StorageException.class)
                .isNotInstanceOf(FileRejectedException.class)
                .hasMessage("access denied");
    }

    // a missing label shows the raw column key as the header
    @Test
    void columnsHaveTitles() throws IOException {
        Properties labels = moduleLabels();

        for (FileColumn column : columns.columns()) {
            String title = labels.getProperty(column.titleKey());
            assertThat(title).as(column.titleKey()).isNotBlank();
        }
    }

    @ParameterizedTest
    @MethodSource("crsSummaries")
    void namesTheCrs(CogImageSummary summary, String expected) {
        assertThat(CogFileColumns.crsOf(summary)).isEqualTo(expected);
    }

    static Stream<Arguments> crsSummaries() {
        return Stream.of(
                Arguments.of(summaryOf(true, OptionalInt.of(32633)), "EPSG:32633"),
                Arguments.of(summaryOf(true, OptionalInt.empty()), "user-defined"),
                Arguments.of(summaryOf(false, OptionalInt.empty()), "none"));
    }

    @ParameterizedTest
    @MethodSource("resolutions")
    void writesTheResolution(CogImageSummary summary, String text, OptionalDouble meters) {
        ColumnValue resolution = CogFileColumns.resolutionOf(summary).orElseThrow();

        assertThat(resolution.textIn(Locale.ENGLISH)).isEqualTo(text);
        if (meters.isPresent()) {
            assertThat(resolution.number().orElseThrow()).isCloseTo(meters.getAsDouble(), within(1e-9));
        } else {
            assertThat(resolution.number()).isEmpty();
        }
    }

    static Stream<Arguments> resolutions() {
        double arcSecond = 1.0 / 3600;
        double degree = 6378137.0 * 2.0 * Math.PI / 360;
        double zoom15 = 4.777314267823516;
        return Stream.of(
                Arguments.of(sized(10, 10, OptionalInt.of(32633)), "10 m", OptionalDouble.of(10)),
                Arguments.of(sized(0.2, 0.2, OptionalInt.of(2154)), "0.2 m", OptionalDouble.of(0.2)),
                Arguments.of(sized(10, 10, OptionalInt.of(2222)), "10 ft", OptionalDouble.of(3.048)),
                Arguments.of(sized(10, 10, OptionalInt.of(2263)), "10 ftUS", OptionalDouble.of(12000.0 / 3937.0)),
                Arguments.of(
                        sized(arcSecond, arcSecond, OptionalInt.of(4326)),
                        "0.000277778\u00b0",
                        OptionalDouble.of(arcSecond * degree)),
                // sorted by the first size
                Arguments.of(sized(10, 20, OptionalInt.of(32633)), "10 x 20 m", OptionalDouble.of(10)),
                // six significant digits
                Arguments.of(sized(zoom15, zoom15, OptionalInt.of(3857)), "4.77731 m", OptionalDouble.of(zoom15)),
                Arguments.of(sized(10.0000001, 10, OptionalInt.of(32633)), "10 m", OptionalDouble.of(10.0000001)),
                Arguments.of(sized(1000, 1000, OptionalInt.of(32633)), "1,000 m", OptionalDouble.of(1000)),
                // a user-defined CRS, and a code unknown to the EPSG database
                Arguments.of(sized(10, 10, OptionalInt.empty()), "10", OptionalDouble.empty()),
                Arguments.of(sized(10, 10, OptionalInt.of(1)), "10", OptionalDouble.empty()));
    }

    @Test
    void writesInTheUsersLanguage() {
        ColumnValue resolution = CogFileColumns.resolutionOf(sized(0.2, 0.2, OptionalInt.of(2154)))
                .orElseThrow();

        assertThat(resolution.textIn(Locale.FRENCH)).isEqualTo("0,2 m");
    }

    @Test
    void noResolutionWithoutAPixelSize() {
        assertThat(CogFileColumns.resolutionOf(summaryOf(true, OptionalInt.of(32633))))
                .isEmpty();
    }

    static Stream<Arguments> shortFiles() {
        return Stream.of(
                Arguments.of(0, "not a TIFF/BigTIFF: a 0-byte file"),
                Arguments.of(7, "not a TIFF/BigTIFF: a 7-byte file"),
                Arguments.of(16, "truncated IFD at offset"));
    }

    private static CogImageSummary summaryOf(boolean geoKeys, OptionalInt epsgCode) {
        return new CogImageSummary(1, "Byte", 1, geoKeys, epsgCode, Optional.empty());
    }

    private static CogImageSummary sized(double x, double y, OptionalInt epsgCode) {
        return new CogImageSummary(1, "Byte", 1, true, epsgCode, Optional.of(new PixelSize(x, y)));
    }

    private static Properties moduleLabels() throws IOException {
        URL bundle = CogTranslationsTest.fileOf(null);
        return CogTranslationsTest.read(bundle);
    }

    private Map<String, ColumnValue> read(String fixture) throws IOException {
        Path file = Fixtures.path(fixture);
        try (Storage storage = StorageFactory.open(file.getParent().toUri());
                RangeReader reader = storage.openRangeReader(file.getFileName().toString())) {
            return columns.read(reader);
        }
    }

    /** The reader of a file that the storage refuses to serve. */
    private static final class DeniedRangeReader implements RangeReader {

        @Override
        public int readRange(long offset, int length, ByteBuffer target) {
            throw new StorageException("access denied");
        }

        @Override
        public OptionalLong size() {
            return OptionalLong.empty();
        }

        @Override
        public String getSourceIdentifier() {
            return "denied";
        }

        @Override
        public void close() {}
    }
}

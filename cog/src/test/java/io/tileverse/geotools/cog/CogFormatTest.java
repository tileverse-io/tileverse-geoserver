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
package io.tileverse.geotools.cog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.stream.Stream;

import org.geotools.api.coverage.grid.Format;
import org.geotools.api.coverage.grid.GridEnvelope;
import org.geotools.api.data.DataSourceException;
import org.geotools.coverage.grid.io.AbstractGridCoverage2DReader;
import org.geotools.coverage.grid.io.AbstractGridFormat;
import org.geotools.coverage.grid.io.GridFormatFinder;
import org.geotools.gce.geotiff.GeoTiffReader;
import org.geotools.referencing.CRS;
import org.geotools.util.factory.Hints;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.cog.Fixtures;
import io.tileverse.cog.collection.FixtureFolder;

/**
 * Holds {@link CogFormat} to the contract of {@code AbstractGridFormat} and {@code GridFormatFinder}: its name, which
 * sources it accepts without reading them, which reader it returns, and its discovery by GeoTools.
 */
class CogFormatTest {

    @TempDir
    Path folder;

    private AbstractGridCoverage2DReader reader;

    @AfterEach
    void disposeReader() {
        if (reader != null) {
            reader.dispose();
        }
    }

    @Test
    void nameIsCOG() {
        assertThat(new CogFormat().getName()).isEqualTo("COG");
    }

    @Test
    void declaresTheGeoTiffReadParametersPlusTheOverviewPolicy() {
        List<String> declared = new CogFormat()
                .getReadParameters().getDescriptor().descriptors().stream()
                        .map(descriptor -> descriptor.getName().getCode())
                        .toList();

        assertThat(declared)
                .containsExactlyInAnyOrder(
                        AbstractGridFormat.READ_GRIDGEOMETRY2D.getName().getCode(),
                        AbstractGridFormat.INPUT_TRANSPARENT_COLOR.getName().getCode(),
                        AbstractGridFormat.SUGGESTED_TILE_SIZE.getName().getCode(),
                        AbstractGridFormat.RESCALE_PIXELS.getName().getCode(),
                        AbstractGridFormat.BANDS.getName().getCode(),
                        AbstractGridFormat.OVERVIEW_POLICY.getName().getCode());
    }

    static Stream<Arguments> acceptedSources() {
        return Stream.of(
                Arguments.of(new CogSource("s3://bucket/x.tif", new Properties()), true),
                Arguments.of(new CogSource("s3://bucket/no-extension", new Properties()), true),
                Arguments.of("https://host/x.tif", true),
                Arguments.of("https://host/x.tiff", true),
                Arguments.of("https://host/no-extension", false),
                Arguments.of("https://host/cogs/", false),
                Arguments.of("s3://bucket/anything", true),
                Arguments.of("s3://bucket/x.tif", true),
                Arguments.of("s3://bucket/prefix/", true),
                Arguments.of(URI.create("s3://bucket/anything"), true),
                Arguments.of("unknownscheme://host/anything", false),
                Arguments.of("/data/rasters/orthophoto.tif", true),
                Arguments.of("/data/rasters/", false),
                Arguments.of("/data/rasters/*.tif", true),
                Arguments.of(new File("/tmp/whatever.tif"), true),
                Arguments.of(new File("/tmp/whatever.shp"), false),
                Arguments.of(Integer.valueOf(42), false),
                Arguments.of(null, false));
    }

    @ParameterizedTest
    @MethodSource("acceptedSources")
    void acceptsSniffsTheSourceWithoutReadingIt(Object source, boolean expected) {
        assertThat(new CogFormat().accepts(source, null)).isEqualTo(expected);
    }

    @Test
    void acceptsReturnsFastForANonExistentHost() {
        Instant start = Instant.now();

        boolean accepted = new CogFormat().accepts("https://cog-format-test-host.invalid/data", null);

        Duration elapsed = Duration.between(start, Instant.now());
        assertThat(accepted).isFalse();
        assertThat(elapsed).as("accepts must never attempt a network probe").isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void getReaderOpensAWorkingReader() throws IOException {
        CogSource source = sourceFor(Fixtures.COG_DEFLATE);

        reader = new CogFormat().getReader(source);

        assertThat(reader).isInstanceOf(CogGridCoverage2DReader.class);
        assertThat(reader.getGridCoverageNames()).containsExactly(source.coverageName());
    }

    @Test
    void getReaderReturnsNullForASourceThatIsNotACogSource() {
        assertThat(new CogFormat().getReader("not a cog source")).isNull();
    }

    @Test
    void getReaderThrowsWithTheReasonWhenACogSourceCannotBeOpened() {
        CogSource source = sourceFor(Fixtures.REJECT_STRIPPED);
        CogFormat format = new CogFormat();

        assertThatThrownBy(() -> format.getReader(source))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith(source.uri() + " is not a Cloud Optimized GeoTIFF: ")
                .hasCauseInstanceOf(DataSourceException.class);
    }

    @Test
    void getReaderWithNoHintsMatchesTheLongitudeFirstReferenceReader() throws IOException {
        CogSource source = sourceFor(Fixtures.COG_DEFLATE);

        reader = new CogFormat().getReader(source);
        GeoTiffReader reference =
                new GeoTiffReader(Fixtures.path(Fixtures.COG_DEFLATE).toFile());
        try {
            boolean sameCrs = CRS.equalsIgnoreMetadata(
                    reader.getCoordinateReferenceSystem(), reference.getCoordinateReferenceSystem());
            assertThat(sameCrs).isTrue();
        } finally {
            reference.dispose();
        }
    }

    @Test
    void getReaderOpensADirectoryAsACollection() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);

        reader = new CogFormat().getReader(new CogSource(folder.toUri().toString(), new Properties()));

        assertThat(reader).isInstanceOf(CogCollectionGridCoverage2DReader.class);
        assertThat(reader.getGridCoverageNames()).containsExactly("a");
    }

    @Test
    void getReaderOpensAGlobAsACollection() throws IOException {
        FixtureFolder.put(folder, "x/a.tif", Fixtures.COG_DEFLATE);

        reader = new CogFormat().getReader(new CogSource(folder.toUri() + "**/*.tif", new Properties()));

        assertThat(reader).isInstanceOf(CogCollectionGridCoverage2DReader.class);
        assertThat(reader.getGridCoverageNames()).containsExactly("x.a");
    }

    // the storage browser writes a local choice as a plain absolute path, not as an escaped URI
    @Test
    void opensABrowsedPath() throws IOException {
        Path file = copyIntoAnOddFolder();

        reader = new CogFormat().getReader(new CogSource(file.toString(), new Properties(), OptionalInt.empty()));

        assertThat(reader.getGridCoverageNames()).containsExactly("scene");
    }

    @Test
    void opensABrowsedFolder() throws IOException {
        Path file = copyIntoAnOddFolder();
        String folderPath = file.getParent() + File.separator;

        reader = new CogFormat().getReader(new CogSource(folderPath, new Properties(), OptionalInt.empty()));

        assertThat(reader).isInstanceOf(CogCollectionGridCoverage2DReader.class);
        assertThat(reader.getGridCoverageNames()).containsExactly("scene");
        GridEnvelope sceneRange = reader.getOriginalGridRange("scene");
        assertThat(sceneRange.getSpan(0)).isPositive();
    }

    @Test
    void aStoreWithALimitOfOneOpensAndReadsBothOfItsCoverages() throws IOException {
        FixtureFolder.put(folder, "a.tif", Fixtures.COG_DEFLATE);
        FixtureFolder.put(folder, "b.tif", Fixtures.COG_DEFLATE);
        String url = folder.toUri().toString();
        CogSource source = new CogSource(url, new Properties(), OptionalInt.of(1));

        reader = new CogFormat().getReader(source);

        assertThatThrownBy(() -> reader.getGridCoverageNames())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining(": more than 1 entries; ");
        assertThat(reader.read("a")).isNotNull();
        assertThat(reader.read("b")).isNotNull();
    }

    @Test
    void getReaderRejectsAnHttpDirectoryOfAStoreNamingNoProviderWithTheRemedies() {
        CogSource source = new CogSource("https://host/cogs/", new Properties());
        CogFormat format = new CogFormat();

        assertThatThrownBy(() -> format.getReader(source))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessage("https://host/cogs/ cannot be listed over plain HTTP(S): select the storage provider of"
                        + " its bucket (storage.provider: s3, azure, azure-datalake or gcs), or list through s3://,"
                        + " az://, gs:// or a local path");
    }

    @Test
    void getReaderHandsAnHttpDirectoryToTheProviderNamedByTheStore() {
        Properties namingAProviderOfLocalFiles = new Properties();
        namingAProviderOfLocalFiles.setProperty("storage.provider", "file");
        CogSource source = new CogSource("https://host/cogs/", namingAProviderOfLocalFiles);
        CogFormat format = new CogFormat();

        assertThatThrownBy(() -> format.getReader(source))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("cannot open https://host/cogs/: ");
    }

    @Test
    void getReaderProbesAnExtensionLessPathAndOpensTheObjectFoundThere() throws IOException {
        Path object = FixtureFolder.put(folder, "my-cog", Fixtures.COG_DEFLATE);

        reader = new CogFormat().getReader(new CogSource(object.toString(), new Properties()));

        assertThat(reader).isInstanceOf(CogGridCoverage2DReader.class);
        assertThat(reader.getGridCoverageNames()).containsExactly("my-cog");
    }

    @Test
    void getReaderProbesAnExtensionLessPathAndListsTheDirectoryFoundThere() throws IOException {
        Path data = Files.createDirectories(folder.resolve("data"));
        FixtureFolder.put(data, "a.tif", Fixtures.COG_DEFLATE);

        reader = new CogFormat().getReader(new CogSource(data.toString(), new Properties()));

        assertThat(reader).isInstanceOf(CogCollectionGridCoverage2DReader.class);
        assertThat(reader.getGridCoverageNames()).containsExactly("a");
    }

    @Test
    void getReaderNamesBothReadingsWhenAProbedDirectoryIsEmpty() throws IOException {
        Path empty = Files.createDirectories(folder.resolve("empty"));
        CogSource source = new CogSource(empty.toString(), new Properties());
        CogFormat format = new CogFormat();

        assertThatThrownBy(() -> format.getReader(source))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessage(empty + " names no object, and as a directory: no Cloud Optimized GeoTIFF among the objects"
                        + " directly under " + empty.toUri());
    }

    @Test
    void getReaderNamesBothReadingsWhenAProbedPathIsNeither() {
        Path missing = folder.resolve("missing");
        CogSource source = new CogSource(missing.toString(), new Properties());
        CogFormat format = new CogFormat();

        assertThatThrownBy(() -> format.getReader(source))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith(missing + " names no object, and as a directory: cannot open ");
    }

    @Test
    void getReaderNamesTheProbeWhenItCannotRun() {
        Path probed = folder.resolve("no-such-dir/x");
        CogSource source = new CogSource(probed.toString(), new Properties());
        CogFormat format = new CogFormat();

        assertThatThrownBy(() -> format.getReader(source))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith("cannot tell whether " + probed + " is an object or a directory: ");
    }

    @Test
    void getReaderProbesWithAMetadataRequestNotByOpeningTheObject() throws IOException {
        Path notACog = FixtureFolder.put(folder, "not-a-cog", Fixtures.REJECT_STRIPPED);
        CogSource source = new CogSource(notACog.toString(), new Properties());
        CogFormat format = new CogFormat();

        assertThatThrownBy(() -> format.getReader(source))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageStartingWith(notACog + " is not a Cloud Optimized GeoTIFF: ")
                .hasMessageNotContaining("names no object");
    }

    @Test
    void effectiveHintsForcesLongitudeFirstAxisOrderWhenNoneWereGiven() {
        Hints defaulted = CogFormat.effectiveHints(null);

        assertThat(defaulted.get(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER)).isEqualTo(Boolean.TRUE);
    }

    @Test
    void effectiveHintsHonorsTheCallersOwnHints() {
        Hints given = new Hints(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER, Boolean.FALSE);

        assertThat(CogFormat.effectiveHints(given)).isSameAs(given);
    }

    @Test
    void writingIsNotSupported() {
        CogFormat format = new CogFormat();
        File destination = new File("/tmp/whatever.tif");

        assertThatThrownBy(() -> format.getWriter(destination)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> format.getWriter(destination, null)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(format::getDefaultImageIOWriteParameters).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void readerGetFormatReturnsACogFormat() throws IOException {
        reader = new CogGridCoverage2DReader(sourceFor(Fixtures.COG_DEFLATE));

        Format format = reader.getFormat();

        assertThat(format).isInstanceOf(CogFormat.class);
        assertThat(format.getName()).isEqualTo("COG");
    }

    @Test
    void isDiscoverableThroughGridFormatFinder() {
        GridFormatFinder.scanForPlugins();

        Format[] formats = GridFormatFinder.getFormatArray();

        assertThat(formats).extracting(Format::getName).contains("COG");
    }

    private static CogSource sourceFor(String fixture) {
        return new CogSource("file://" + Fixtures.path(fixture), new Properties());
    }

    /** Copies a COG into a folder named with a space, #, % and an accented letter: characters escaped in a URI. */
    private Path copyIntoAnOddFolder() throws IOException {
        return FixtureFolder.put(folder, "my dir#1%-caf\u00e9/scene.tif", Fixtures.COG_DEFLATE);
    }
}

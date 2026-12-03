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

import static java.util.Objects.requireNonNull;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.geom.Rectangle2D;
import java.awt.image.ColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.RenderedImage;
import java.awt.image.SampleModel;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;

import org.eclipse.imagen.ImageLayout;
import org.eclipse.imagen.ImageN;
import org.eclipse.imagen.PlanarImage;
import org.eclipse.imagen.ROI;
import org.eclipse.imagen.RenderedOp;
import org.eclipse.imagen.media.imageread.ImageReadDescriptor;
import org.eclipse.imagen.media.range.NoDataContainer;
import org.geotools.api.coverage.ColorInterpretation;
import org.geotools.api.coverage.grid.Format;
import org.geotools.api.data.DataSourceException;
import org.geotools.api.geometry.Bounds;
import org.geotools.api.parameter.GeneralParameterValue;
import org.geotools.api.parameter.ParameterValue;
import org.geotools.api.referencing.FactoryException;
import org.geotools.api.referencing.ReferenceIdentifier;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.api.referencing.operation.CoordinateOperation;
import org.geotools.api.referencing.operation.MathTransform;
import org.geotools.api.referencing.operation.TransformException;
import org.geotools.coverage.GridSampleDimension;
import org.geotools.coverage.TypeMap;
import org.geotools.coverage.grid.GridCoverage2D;
import org.geotools.coverage.grid.GridEnvelope2D;
import org.geotools.coverage.grid.GridGeometry2D;
import org.geotools.coverage.grid.io.AbstractGridCoverage2DReader;
import org.geotools.coverage.grid.io.AbstractGridFormat;
import org.geotools.coverage.grid.io.OverviewPolicy;
import org.geotools.coverage.grid.io.imageio.MaskOverviewProvider;
import org.geotools.coverage.grid.io.imageio.geotiff.GeoTiffIIOMetadataDecoder;
import org.geotools.coverage.grid.io.imageio.geotiff.GeoTiffMetadata2CRSAdapter;
import org.geotools.coverage.util.CoverageUtilities;
import org.geotools.geometry.GeneralBounds;
import org.geotools.image.ImageWorker;
import org.geotools.image.util.ImageUtilities;
import org.geotools.referencing.CRS;
import org.geotools.referencing.operation.matrix.XAffineTransform;
import org.geotools.referencing.operation.transform.ProjectiveTransform;
import org.geotools.util.factory.Hints;
import org.geotools.util.logging.Logging;

import io.tileverse.cog.CogImage;
import io.tileverse.cog.CogVerificationException;
import io.tileverse.cog.CogWindow;

import it.geosolutions.imageio.plugins.tiff.TIFFImageReadParam;
import it.geosolutions.imageio.utilities.ImageIOUtilities;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageReaderSpi;

/**
 * Reads a Cloud Optimized GeoTIFF from object storage as a GeoTools coverage, mirroring {@code GeoTiffReader}.
 *
 * <p>Opening reads the file's directories and no tile data. The georeferencing comes from the
 * {@link CogImage#openMetadataStream() metadata} of the full-resolution image, and the resolution levels from the
 * overview pyramid.
 *
 * <p>Unlike {@code GeoTiffReader}, which decodes a whole resolution level and leaves cropping to its caller, a read
 * decodes only the requested window and fetches only the tiles under it: over object storage, a full level would mean
 * downloading most of the file.
 *
 * <p>The reader owns its {@link CogImage} and cannot read after {@link #dispose()}.
 */
public class CogGridCoverage2DReader extends AbstractGridCoverage2DReader {

    private static final Logger LOGGER = Logging.getLogger(CogGridCoverage2DReader.class);

    private static final TIFFImageReaderSpi TIFF_READER_SPI = new TIFFImageReaderSpi();

    /**
     * The distance from a whole pixel within which a requested edge counts as landing on it, keeping floating point
     * noise at an exact pixel boundary from adding a row or column to the window.
     */
    private static final double PIXEL_SNAP = 1e-6;

    private static final GeneralParameterValue[] NO_PARAMETERS = new GeneralParameterValue[0];

    /** The image property name under which GeoTools looks for a region of interest. */
    private static final String ROI_PROPERTY = "ROI";

    private final CogImage image;

    private Double noData;

    /**
     * Opens the COG at {@code source} with longitude first axis order, as a GeoTIFF is written.
     *
     * @param source the object location and its storage parameters
     * @throws IOException if the object cannot be opened, is not a Cloud Optimized GeoTIFF, or has no georeferencing
     */
    public CogGridCoverage2DReader(CogSource source) throws IOException {
        this(source, new Hints(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER, Boolean.TRUE));
    }

    /**
     * Opens the COG at {@code source}.
     *
     * @param source the object location and its storage parameters
     * @param hints the hints to read with, notably the axis order and the coverage factory
     * @throws IOException if the object cannot be opened, is not a Cloud Optimized GeoTIFF, or has no georeferencing
     */
    public CogGridCoverage2DReader(CogSource source, Hints hints) throws IOException {
        this(source, hints, openImage(source));
    }

    /**
     * Reads the COG at {@code source} through an image opened by the caller, naming the coverage after the object. The
     * reader takes ownership of the image and closes it on {@link #dispose()}.
     *
     * @param source the object location and its storage parameters
     * @param hints the hints to read with
     * @param image the opened COG to read
     * @throws IOException if the COG has no georeferencing
     */
    CogGridCoverage2DReader(CogSource source, Hints hints, CogImage image) throws IOException {
        this(
                source,
                hints,
                image,
                requireNonNull(source, "source cannot be null").coverageName());
    }

    /**
     * Reads the COG at {@code source} through an image opened by the caller, naming the coverage {@code coverageName}:
     * inside a directory or glob store a coverage is named after its key, not after its object alone. The reader takes
     * ownership of the image and closes it on {@link #dispose()}.
     *
     * @param source the object location and its storage parameters
     * @param hints the hints to read with
     * @param image the opened COG to read
     * @param coverageName the name of the coverage
     * @throws IOException if the COG has no georeferencing
     */
    CogGridCoverage2DReader(CogSource source, Hints hints, CogImage image, String coverageName) throws IOException {
        super(requireNonNull(source, "source cannot be null"), hints);
        this.coverageName = requireNonNull(coverageName, "coverageName cannot be null");
        this.closeMe = true;
        this.image = image;

        try {
            initGeoreferencing();
        } catch (IOException | RuntimeException e) {
            close(image);
            throw asDataSourceException(e, source.uri());
        }
    }

    private static CogImage openImage(CogSource source) throws DataSourceException {
        requireNonNull(source, "source cannot be null");
        try {
            return CogImage.open(source.uri(), source.storageParams());
        } catch (RuntimeException e) {
            throw asDataSourceException(e, source.uri());
        }
    }

    /**
     * Returns the format of COG coverage stores.
     *
     * @return a new {@link CogFormat}
     */
    @Override
    public Format getFormat() {
        return new CogFormat();
    }

    /**
     * Reads the requested envelope at the requested resolution, rounded outwards to whole pixels of the chosen level to
     * cover the whole request. Without an envelope, reads the whole coverage at full resolution.
     *
     * @param parameters the read parameters; {@code READ_GRIDGEOMETRY2D}, {@code OVERVIEW_POLICY}, {@code BANDS},
     *     {@code SUGGESTED_TILE_SIZE}, {@code RESCALE_PIXELS} and {@code INPUT_TRANSPARENT_COLOR} are honored, others
     *     are ignored
     * @return the coverage, or null if the request does not overlap it
     * @throws IOException if the pixels cannot be read
     */
    @Override
    public GridCoverage2D read(GeneralParameterValue... parameters) throws IOException {
        ReadRequest request = ReadRequest.of(parameters);
        TIFFImageReadParam readParam = new TIFFImageReadParam();
        CogImage.Level level = selectLevel(request, readParam);
        OutputGrid grid = outputGridOf(level, readParam);

        Rectangle window = requestedPixelsOf(request.envelope(), grid);
        if (window.isEmpty()) {
            return null;
        }
        return readWindow(level, grid, window, readParam, request);
    }

    /** Picks the level and sets the subsampling on top of it exactly as {@code GeoTiffReader} does. */
    private CogImage.Level selectLevel(ReadRequest request, ImageReadParam readParam) throws IOException {
        try {
            Integer chosen =
                    setReadParams(request.overviewPolicy(), readParam, request.envelope(), request.dimension());
            return image.levels().get(chosen);
        } catch (TransformException e) {
            throw new DataSourceException("cannot place the requested envelope on " + uri(), e);
        }
    }

    /** The grid produced by decoding all of {@code level} at the chosen subsampling. */
    private OutputGrid outputGridOf(CogImage.Level level, ImageReadParam readParam) {
        int subsamplingX = readParam.getSourceXSubsampling();
        int subsamplingY = readParam.getSourceYSubsampling();
        int width = ceilDiv(level.width(), subsamplingX);
        int height = ceilDiv(level.height(), subsamplingY);

        AffineTransform cornerToModel = anchorAtPixelCorner(raster2Model);
        cornerToModel.scale(
                originalGridRange.getSpan(0) / (double) width, originalGridRange.getSpan(1) / (double) height);
        return new OutputGrid(width, height, subsamplingX, subsamplingY, cornerToModel);
    }

    /**
     * The pixels of {@code grid} covered by the request, rounded outwards and clipped to the grid: the whole grid
     * without a request, empty when the request is off the coverage.
     */
    private Rectangle requestedPixelsOf(GeneralBounds requested, OutputGrid grid) throws IOException {
        Rectangle wholeGrid = new Rectangle(0, 0, grid.width(), grid.height());
        if (requested == null) {
            return wholeGrid;
        }
        Rectangle2D pixels = groundToPixels(inCoverageCrs(requested), grid.cornerToModel());
        return roundOutwards(pixels).intersection(wholeGrid);
    }

    private GridCoverage2D readWindow(
            CogImage.Level level, OutputGrid grid, Rectangle window, TIFFImageReadParam readParam, ReadRequest request)
            throws IOException {
        Rectangle levelPixels = grid.toLevelPixels(window, level);
        CogImage.WindowAndMask windows = image.windowAndMask(level.index(), levelPixels);
        CogWindow pixelsWindow = windows.pixels();

        readParam.setSourceRegion(pixelsWindow.sourceRegion());
        selectBands(readParam, request.bands());

        Hints decodeHints = decodeHintsFor(request.suggestedTileSize());
        PlanarImage pixels = withDeclaredNoData(decode(pixelsWindow, readParam, decodeHints));
        pixels = rescaled(pixels, request, decodeHints);
        pixels = withTransparentColor(pixels, request.inputTransparentColor(), decodeHints);
        ROI mask = readMask(windows, readParam, decodeHints, pixels.getBounds());
        return createWindowCoverage(pixels, mask, grid.gridToWorld(window));
    }

    /** Uses a new stream and decoder on every call, sharing no state between reads. */
    private RenderedOp decode(CogWindow window, ImageReadParam readParam, Hints decodeHints) throws IOException {
        ImageInputStream stream = window.openStream();
        ImageReader tiffReader = TIFF_READER_SPI.createReaderInstance();
        return ImageReadDescriptor.create(
                stream, 0, false, false, false, null, null, readParam, tiffReader, decodeHints);
    }

    /**
     * Sets the destination type along with the bands, as {@code GeoTiffReader} does: the ImageRead operation does not
     * recognize a band selection without it.
     */
    private void selectBands(TIFFImageReadParam readParam, int[] bands) throws IOException {
        if (bands == null) {
            return;
        }
        readParam.setBands(bands);
        SampleModel sampleModel = getImageLayout().getSampleModel(null);
        readParam.setDestinationType(ImageIOUtilities.getBandSelectedType(bands.length, sampleModel));
    }

    /** The reader's hints, plus the suggested tile layout when there is one. */
    private Hints decodeHintsFor(int[] suggestedTileSize) {
        Hints decodeHints = hints.clone();
        if (suggestedTileSize == null) {
            return decodeHints;
        }
        ImageLayout tileLayout = new ImageLayout();
        tileLayout.setTileGridXOffset(0);
        tileLayout.setTileGridYOffset(0);
        tileLayout.setTileWidth(suggestedTileSize[0]);
        tileLayout.setTileHeight(suggestedTileSize[1]);
        decodeHints.add(new RenderingHints(ImageN.KEY_IMAGE_LAYOUT, tileLayout));
        return decodeHints;
    }

    /**
     * Marks nodata on the decoded pixels before rescaling, as {@code GeoTiffReader} does: the rescale reads the mark to
     * leave nodata pixels untouched.
     */
    private PlanarImage withDeclaredNoData(RenderedOp decoded) {
        if (hasNoData()) {
            decoded.setProperty(NoDataContainer.GC_NODATA, new NoDataContainer(noData));
        }
        return decoded;
    }

    /**
     * Applies each band's declared scale and offset, producing double samples, as {@code GeoTiffReader} does for
     * {@code RESCALE_PIXELS}.
     */
    private PlanarImage rescaled(PlanarImage pixels, ReadRequest request, Hints decodeHints) {
        if (!request.rescalePixels()) {
            return pixels;
        }
        Double[] bandScales = selectElements(scales, request.bands());
        Double[] bandOffsets = selectElements(offsets, request.bands());
        RenderedImage rescaled = ImageUtilities.applyRescaling(bandScales, bandOffsets, pixels, decodeHints);
        return PlanarImage.wrapRenderedImage(rescaled);
    }

    /**
     * Makes the given color transparent through an added alpha band, as {@code GeoTiffReader} does for
     * {@code INPUT_TRANSPARENT_COLOR}.
     */
    private static PlanarImage withTransparentColor(PlanarImage pixels, Color transparentColor, Hints decodeHints) {
        if (transparentColor == null) {
            return pixels;
        }
        return new ImageWorker(pixels)
                .setRenderingHints(decodeHints)
                .makeColorTransparent(transparentColor)
                .getRenderedOperation();
    }

    /**
     * The level's internal mask over the same window and subsampling as the pixels, as the region of interest provided
     * by {@code GeoTiffReader}: renderers leave pixels outside it transparent. Null when the level has no mask. The
     * mask tiles come with the pixel tiles, in the same request.
     */
    private ROI readMask(
            CogImage.WindowAndMask windows, ImageReadParam pixelsParam, Hints decodeHints, Rectangle pixelBounds)
            throws IOException {
        Optional<CogWindow> mask = windows.mask();
        if (mask.isEmpty()) {
            return null;
        }
        ImageReadParam maskParam = maskReadParam(mask.get(), pixelsParam);
        RenderedOp maskPixels = decode(mask.get(), maskParam, decodeHints);
        return MaskOverviewProvider.scaleROI(maskPixels, pixelBounds);
    }

    /** The region and subsampling of {@code pixelsParam}, without its band selection. */
    private static ImageReadParam maskReadParam(CogWindow maskWindow, ImageReadParam pixelsParam) {
        TIFFImageReadParam maskParam = new TIFFImageReadParam();
        maskParam.setSourceSubsampling(
                pixelsParam.getSourceXSubsampling(),
                pixelsParam.getSourceYSubsampling(),
                pixelsParam.getSubsamplingXOffset(),
                pixelsParam.getSubsamplingYOffset());
        maskParam.setSourceRegion(maskWindow.sourceRegion());
        return maskParam;
    }

    /** The values of the selected bands in selection order, or all of them without a selection. */
    private static Double[] selectElements(Double[] source, int[] bands) {
        if (bands == null || source == null) {
            return source;
        }
        Double[] selected = new Double[bands.length];
        for (int band = 0; band < bands.length; band++) {
            selected[band] = source[bands[band]];
        }
        return selected;
    }

    private GridCoverage2D createWindowCoverage(PlanarImage image, ROI mask, MathTransform gridToWorld)
            throws IOException {
        Map<String, Object> properties = new HashMap<>();
        attachNoData(image, properties);
        attachMask(image, mask, properties);
        return coverageFactory.create(
                coverageName, image, crs, gridToWorld, sampleDimensionsOf(image), null, properties);
    }

    /** Sets nodata on both the image and the coverage, as {@code GeoTiffReader} does. */
    private void attachNoData(PlanarImage image, Map<String, Object> properties) {
        if (!hasNoData()) {
            return;
        }
        image.setProperty(NoDataContainer.GC_NODATA, new NoDataContainer(noData));
        CoverageUtilities.setNoDataProperty(properties, noData);
    }

    /** Sets the mask as region of interest on both the image and the coverage, as {@code GeoTiffReader} does. */
    private static void attachMask(PlanarImage image, ROI mask, Map<String, Object> properties) {
        if (mask == null) {
            return;
        }
        image.setProperty(ROI_PROPERTY, mask);
        CoverageUtilities.setROIProperty(properties, mask);
    }

    /** Only a declared, finite nodata value is usable. */
    private boolean hasNoData() {
        return noData != null && !noData.isInfinite();
    }

    private GridSampleDimension[] sampleDimensionsOf(RenderedImage image) throws IOException {
        ColorModel colorModel = image.getColorModel();
        int bandCount = image.getSampleModel().getNumBands();
        GridSampleDimension[] bands = new GridSampleDimension[bandCount];
        for (int band = 0; band < bandCount; band++) {
            ColorInterpretation color = TypeMap.getColorInterpretation(colorModel, band);
            if (color == null) {
                throw new DataSourceException("band " + band + " of " + uri() + " has no recognizable color meaning");
            }
            bands[band] = new GridSampleDimension(color.name());
        }
        return bands;
    }

    /** The requested envelope, reprojected to the coverage CRS when it is in another one. */
    private GeneralBounds inCoverageCrs(GeneralBounds requested) throws IOException {
        CoordinateReferenceSystem requestedCrs = CRS.getHorizontalCRS(requested.getCoordinateReferenceSystem());
        if (requestedCrs == null || CRS.equalsIgnoreMetadata(crs, requestedCrs)) {
            return requested;
        }
        try {
            CoordinateOperation toCoverage =
                    CRS.getCoordinateOperationFactory(true).createOperation(requestedCrs, crs);
            return CRS.transform(toCoverage, requested);
        } catch (FactoryException | TransformException e) {
            throw new DataSourceException("cannot place the requested envelope on " + uri(), e);
        }
    }

    /** The fractional pixel rectangle covered by a ground rectangle. */
    private Rectangle2D groundToPixels(GeneralBounds ground, AffineTransform cornerToModel) throws IOException {
        Rectangle2D groundRectangle = new Rectangle2D.Double(
                ground.getMinimum(0), ground.getMinimum(1), ground.getSpan(0), ground.getSpan(1));
        try {
            AffineTransform modelToCorner = cornerToModel.createInverse();
            return modelToCorner.createTransformedShape(groundRectangle).getBounds2D();
        } catch (NoninvertibleTransformException e) {
            throw new DataSourceException("the grid to world transform of " + uri() + " cannot be inverted", e);
        }
    }

    /** The whole pixels touched by a fractional rectangle, give or take {@link #PIXEL_SNAP}. */
    private static Rectangle roundOutwards(Rectangle2D pixels) {
        int minX = (int) Math.floor(pixels.getMinX() + PIXEL_SNAP);
        int minY = (int) Math.floor(pixels.getMinY() + PIXEL_SNAP);
        int maxX = (int) Math.ceil(pixels.getMaxX() - PIXEL_SNAP);
        int maxY = (int) Math.ceil(pixels.getMaxY() - PIXEL_SNAP);
        return new Rectangle(minX, minY, maxX - minX, maxY - minY);
    }

    private static int ceilDiv(long numerator, long denominator) {
        return Math.toIntExact((numerator + denominator - 1) / denominator);
    }

    /** Closes the COG; the reader cannot read afterwards. */
    @Override
    public void dispose() {
        super.dispose();
        close(image);
    }

    /** The COG read by this reader. */
    CogImage image() {
        return image;
    }

    /** The declared nodata value, or null. */
    Double noData() {
        return noData;
    }

    /** Describes the coverage from the georeferencing view of the full-resolution directory. */
    private void initGeoreferencing() throws IOException {
        ImageReader tiffReader = TIFF_READER_SPI.createReaderInstance();
        try (ImageInputStream input = image.openMetadataStream()) {
            tiffReader.setInput(input);
            IIOMetadata imageMetadata = tiffReader.getImageMetadata(0);
            GeoTiffIIOMetadataDecoder geoKeys = new GeoTiffIIOMetadataDecoder(imageMetadata);

            initCoordinateReferenceSystem(geoKeys);
            initGridGeometry(geoKeys);
            initResolutionLadder();
            this.noData = readNoData(geoKeys, tiffReader);
            collectScaleOffset(imageMetadata);
            setLayout(tiffReader);
        } finally {
            tiffReader.dispose();
        }
    }

    /** Falls back to the default CRS when the file declares none, as {@code GeoTiffReader} does. */
    @SuppressWarnings("java:S2221") // createCoordinateSystem declares a bare Exception
    private void initCoordinateReferenceSystem(GeoTiffIIOMetadataDecoder geoKeys) throws DataSourceException {
        if (!geoKeys.hasGeoKey()) {
            LOGGER.log(Level.WARNING, "{0} declares no coordinate reference system; assuming the default one", uri());
            this.crs = AbstractGridFormat.getDefaultCRS();
            return;
        }
        GeoTiffMetadata2CRSAdapter adapter = new GeoTiffMetadata2CRSAdapter(hints);
        try {
            this.crs = adapter.createCoordinateSystem(geoKeys);
        } catch (Exception e) {
            throw new DataSourceException("cannot read the coordinate reference system of " + uri(), e);
        }
    }

    /** Derives the grid range, envelope and highest resolution from the full-resolution image. */
    private void initGridGeometry(GeoTiffIIOMetadataDecoder geoKeys) throws IOException {
        CogImage.Level fullResolution = fullResolution();
        Rectangle imageBounds =
                new Rectangle(0, 0, Math.toIntExact(fullResolution.width()), Math.toIntExact(fullResolution.height()));
        this.originalGridRange = new GridEnvelope2D(imageBounds);
        this.raster2Model = readGridToWorld(geoKeys);

        AffineTransform cornerAnchored = anchorAtPixelCorner(raster2Model);
        this.originalEnvelope = groundBounds(imageBounds, cornerAnchored);
        this.highestRes =
                new double[] {XAffineTransform.getScaleX0(cornerAnchored), XAffineTransform.getScaleY0(cornerAnchored)};
    }

    /** The declared pixel center to ground transform, from a model transformation or a tie point and pixel scales. */
    private MathTransform readGridToWorld(GeoTiffIIOMetadataDecoder geoKeys) throws IOException {
        requireGeoreferencing(geoKeys);
        MathTransform gridToWorld = GeoTiffMetadata2CRSAdapter.getRasterToModel(geoKeys);
        if (gridToWorld == null) {
            throw new DataSourceException("the grid to world transform of " + uri() + " cannot be inverted");
        }
        return gridToWorld;
    }

    /**
     * Requires georeferencing in the file itself: a remote object has no world file or other sidecar to fall back on.
     */
    private void requireGeoreferencing(GeoTiffIIOMetadataDecoder geoKeys) throws DataSourceException {
        boolean hasTiePointAndScales = geoKeys.hasTiePoints() && geoKeys.hasPixelScales();
        if (!geoKeys.hasModelTrasformation() && !hasTiePointAndScales) {
            throw new DataSourceException("no georeferencing in " + uri()
                    + ": the file declares neither a model transformation nor a tie point with pixel scales");
        }
    }

    /**
     * Shifts a grid to world transform from pixel centers, as GeoTIFF maps them, to pixel corners, as envelopes need.
     */
    private static AffineTransform anchorAtPixelCorner(MathTransform gridToWorld) {
        AffineTransform cornerAnchored = new AffineTransform((AffineTransform) gridToWorld);
        cornerAnchored.concatenate(CoverageUtilities.CENTER_TO_CORNER);
        return cornerAnchored;
    }

    /** The ground envelope covered by {@code imageBounds}, in the coverage CRS. */
    private GeneralBounds groundBounds(Rectangle imageBounds, AffineTransform cornerAnchored)
            throws DataSourceException {
        MathTransform gridToWorld = ProjectiveTransform.create(cornerAnchored);
        try {
            GeneralBounds bounds = CRS.transform(gridToWorld, new GeneralBounds(imageBounds));
            bounds.setCoordinateReferenceSystem(crs);
            return bounds;
        } catch (TransformException e) {
            throw new DataSourceException("cannot map " + uri() + " onto its coordinate reference system", e);
        }
    }

    /** One resolution per overview: the full-resolution ground span divided by the overview size in pixels. */
    private void initResolutionLadder() {
        List<CogImage.Level> levels = image.levels();
        this.numOverviews = levels.size() - 1;
        if (numOverviews < 1) {
            this.overViewResolutions = null;
            return;
        }
        double groundSpanX = highestRes[0] * originalGridRange.getSpan(0);
        double groundSpanY = highestRes[1] * originalGridRange.getSpan(1);
        this.overViewResolutions = new double[numOverviews][2];
        for (int overview = 0; overview < numOverviews; overview++) {
            CogImage.Level level = levels.get(overview + 1);
            overViewResolutions[overview][0] = groundSpanX / level.width();
            overViewResolutions[overview][1] = groundSpanY / level.height();
        }
    }

    /** Narrows the declared nodata to float for float pixels: at double precision it would never equal them. */
    private static Double readNoData(GeoTiffIIOMetadataDecoder geoKeys, ImageReader tiffReader) throws IOException {
        if (!geoKeys.hasNoData()) {
            return null;
        }
        double declared = geoKeys.getNoData();
        if (pixelsAreFloat(tiffReader)) {
            return Double.valueOf((float) declared);
        }
        return Double.valueOf(declared);
    }

    private static boolean pixelsAreFloat(ImageReader tiffReader) throws IOException {
        SampleModel sampleModel = tiffReader.getImageTypes(0).next().getSampleModel();
        return sampleModel.getDataType() == DataBuffer.TYPE_FLOAT;
    }

    private CogImage.Level fullResolution() {
        return image.levels().get(0);
    }

    /** The source location, for error messages. */
    private String uri() {
        return ((CogSource) source).uri();
    }

    /**
     * The failure as GeoServer shows it: the object and the reason in one message, with the cause attached. A
     * {@link DataSourceException} passes through unchanged.
     */
    static DataSourceException asDataSourceException(Exception failure, String uri) {
        if (failure instanceof DataSourceException dataSource) {
            return dataSource;
        }
        return new DataSourceException(openFailureMessage(failure, uri), failure);
    }

    /** Names the object and the reason: GeoServer's store pages show this message alone, never its cause. */
    private static String openFailureMessage(Exception failure, String uri) {
        String reason =
                Objects.toString(failure.getMessage(), failure.getClass().getName());
        if (failure instanceof CogVerificationException) {
            return uri + " is not a Cloud Optimized GeoTIFF: " + reason;
        }
        return "cannot open the Cloud Optimized GeoTIFF at " + uri + ": " + reason;
    }

    private static void close(CogImage image) {
        try {
            image.close();
        } catch (IOException e) {
            LOGGER.log(Level.FINE, "failed to close the Cloud Optimized GeoTIFF", e);
        }
    }

    /**
     * The honored read parameters of one read call. Objects are null when not given.
     *
     * @param envelope the ground extent, from {@code READ_GRIDGEOMETRY2D}
     * @param dimension the requested size in pixels, from {@code READ_GRIDGEOMETRY2D}
     * @param overviewPolicy how to choose a resolution level
     * @param bands the bands to read, in output order
     * @param suggestedTileSize the tile size of the decoded image
     * @param inputTransparentColor the color to make transparent
     * @param rescalePixels whether to apply the declared scale and offset; on by default, as in {@code GeoTiffReader}
     */
    @SuppressWarnings("java:S6218") // never compared, hashed or printed
    private record ReadRequest(
            GeneralBounds envelope,
            Rectangle dimension,
            OverviewPolicy overviewPolicy,
            int[] bands,
            int[] suggestedTileSize,
            Color inputTransparentColor,
            boolean rescalePixels) {

        static ReadRequest of(GeneralParameterValue[] parameters) {
            GeneralBounds envelope = null;
            Rectangle dimension = null;
            OverviewPolicy overviewPolicy = null;
            int[] bands = null;
            int[] suggestedTileSize = null;
            Color inputTransparentColor = null;
            boolean rescalePixels = AbstractGridFormat.RESCALE_PIXELS.getDefaultValue();

            GeneralParameterValue[] given = parameters == null ? NO_PARAMETERS : parameters;
            for (GeneralParameterValue generalParameter : given) {
                ParameterValue<?> parameter = (ParameterValue<?>) generalParameter;
                ReferenceIdentifier name = parameter.getDescriptor().getName();
                if (name.equals(AbstractGridFormat.READ_GRIDGEOMETRY2D.getName())) {
                    GridGeometry2D requested = (GridGeometry2D) parameter.getValue();
                    envelope = new GeneralBounds((Bounds) requested.getEnvelope2D());
                    dimension = requested.getGridRange2D().getBounds();
                } else if (name.equals(AbstractGridFormat.OVERVIEW_POLICY.getName())) {
                    overviewPolicy = (OverviewPolicy) parameter.getValue();
                } else if (name.equals(AbstractGridFormat.BANDS.getName())) {
                    bands = (int[]) parameter.getValue();
                } else if (name.equals(AbstractGridFormat.SUGGESTED_TILE_SIZE.getName())) {
                    suggestedTileSize = parseTileSize((String) parameter.getValue());
                } else if (name.equals(AbstractGridFormat.INPUT_TRANSPARENT_COLOR.getName())) {
                    inputTransparentColor = (Color) parameter.getValue();
                } else if (name.equals(AbstractGridFormat.RESCALE_PIXELS.getName())) {
                    rescalePixels = Boolean.TRUE.equals(parameter.getValue());
                }
            }
            return new ReadRequest(
                    envelope,
                    dimension,
                    overviewPolicy,
                    bands,
                    suggestedTileSize,
                    inputTransparentColor,
                    rescalePixels);
        }

        /** Parses {@code "width,height"}, or {@code "size"} for a square tile; null when nothing was suggested. */
        private static int[] parseTileSize(String suggested) {
            if (suggested == null || suggested.isBlank()) {
                return null;
            }
            String trimmed = suggested.trim();
            int comma = trimmed.indexOf(',');
            if (comma < 0) {
                int side = Integer.parseInt(trimmed);
                return new int[] {side, side};
            }
            int width = Integer.parseInt(trimmed.substring(0, comma));
            int height = Integer.parseInt(trimmed.substring(comma + 1));
            return new int[] {width, height};
        }
    }

    /**
     * The pixel grid of a whole resolution level decoded at some subsampling, placed on the ground. A window is a
     * rectangle of this grid.
     *
     * @param width the level width in decoded pixels
     * @param height the level height in decoded pixels
     * @param subsamplingX level columns per decoded column
     * @param subsamplingY level rows per decoded row
     * @param cornerToModel maps the pixel corners of this grid to ground coordinates
     */
    private record OutputGrid(
            int width, int height, int subsamplingX, int subsamplingY, AffineTransform cornerToModel) {

        /**
         * The level pixels decoded for {@code window}. Starting a whole number of subsampling steps from the level
         * origin keeps them on the sampling grid of a whole-level decode.
         */
        Rectangle toLevelPixels(Rectangle window, CogImage.Level level) {
            int x = window.x * subsamplingX;
            int y = window.y * subsamplingY;
            long endX = Math.min(level.width(), (long) (window.x + window.width) * subsamplingX);
            long endY = Math.min(level.height(), (long) (window.y + window.height) * subsamplingY);
            return new Rectangle(x, y, Math.toIntExact(endX - x), Math.toIntExact(endY - y));
        }

        /** The ground transform of the decoded pixels of {@code window}, counted from the window origin. */
        MathTransform gridToWorld(Rectangle window) {
            AffineTransform centerToModel = new AffineTransform(cornerToModel);
            centerToModel.concatenate(CoverageUtilities.CORNER_TO_CENTER);
            centerToModel.translate(window.x, window.y);
            return ProjectiveTransform.create(centerToModel);
        }
    }
}

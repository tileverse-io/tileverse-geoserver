# tileverse-geoserver-cog

A GeoServer coverage store that reads Cloud Optimized GeoTIFFs (COGs) through
[tileverse-storage](https://github.com/tileverse-io/tileverse), the same
`RangeReader` backends (local files, HTTP, S3, Azure, GCS) the rest of this
plugin family reads through. It appears in the GeoServer UI and REST API as
the "COG" coverage store.

This store is proper-COG-only: before it opens a file as a coverage, it
verifies the file's internal layout - tiling, IFD placement, BigTIFF and
ghost header conventions - and rejects anything that would force wasteful,
unbounded range reads over the network. See "Supported COGs" below for the
exact rules.

Like the parquetry plugin, this one reads through an engine published from
a separate repository: the tileverse module
[tileverse-cog](https://github.com/tileverse-io/tileverse/tree/main/tileverse-cog)
verifies the layout of a file, reads its tile index and its pixel windows,
and lists a directory or a glob. This module adds the GeoTools coverage
reader, the coverage names, the store-edit panel and the GeoServer wiring.

## Supported COGs

The store verifies a file's structure before it ever serves a tile, and
opens only files that satisfy cloud-read discipline.

**Accepted:**

- Tiled TIFF and BigTIFF, either byte order.
- With or without the GDAL "ghost" header (structural verification always
  runs regardless; when the ghost header is present, its
  incompatible-edition marker is honored).
- With or without overview IFDs.
- With or without transparency masks. The mask of a level is fetched with
  its tiles and set as the region of interest of the coverage, as the
  GeoTIFF store does: pixels outside it render transparent.
- Metadata and index arrays placed before the tile data (verified
  structurally, never assumed).
- Any codec the imageio-ext TIFF decoder handles: uncompressed, Deflate,
  LZW, JPEG, ZSTD, PackBits, and more.

**Rejected** when the file is first opened, with a diagnostic naming the
reason:

- Stripped (non-tiled) TIFFs. The diagnostic suggests re-tiling with the
  GDAL COG driver, or using the GeoTIFF store instead.
- Tiled TIFFs with IFDs or index arrays placed at or after the tile data -
  for example a plain tiled TIFF whose overviews were appended later with
  `gdaladdo`. The diagnostic names the offending offset.
- A ghost header declaring `KNOWN_INCOMPATIBLE_EDITION=YES`.
- IFD chains longer than 64 entries. A real pyramid stays well under that at
  any image size (roughly 25 levels covers anything realistic); the cap
  exists to reject corrupt chains and multi-page documents, not large
  images.
- Files with no georeferencing - the same failure the GeoTIFF store
  produces on the same input.
- Files that declare no image directories, or only mask subfiles.

A single-object store opens its file when the store is first opened: on
save in the store page, or on its first coverage listing or publish over
REST. A directory or glob store (see "Store URL" below) opens a file when
its coverage is published or first read.

The [format reference](https://tileverse.io/cog/reference/format-support/)
of tileverse-cog lists the rules of the reader in full.

Versus the GeoTIFF store, which reads almost any TIFF from a local file,
this store trades breadth for cloud-read discipline.

## Store configuration

A COG store takes a `url` naming one GeoTIFF, a directory or a glob (see
"Store URL" below), plus the `storage.*` connection parameters for the
backend hosting that URL: `file`, `http`, `s3`, `azure`, or `gcs`. These
are the same parameters, and the same store-edit panel behavior (provider
selector, masked secrets, backend selection by the URL scheme), as the other
stores in this plugin family - see [storage-web](../storage-web) for the
panel and the root [README](../README.md) for the family overview. The
store page follows the language of GeoServer's interface in German,
Spanish, French and Italian, and shows English otherwise.

### Caching

What the store learns about a TIFF stays in memory across reopens: its
directories with their tag values, and the chunks of its tile index read
for the windows served so far, 1,024 tile entries each. They live in the
metadata cache shared by the tileverse formats of the process, keyed by
the object and its version (the ETag on object storage), and expire
thirty minutes after their last use. The budget of that cache is set
with `io.tileverse.cache.metadata.max-size`, a share of the heap such as
`15%` or a size such as `512M`; it is 10% of the heap by default. A
reader opening a TIFF whose directories are cached reads nothing from
storage until it reads tiles.

The byte ranges of the tiles are cached by the storage, in the data cache
shared the same way (`io.tileverse.cache.data.max-size`, 20% of the heap
by default), when the `storage.caching.enabled` parameter is on. It is on
by default for a COG store, and the store page shows the box ticked for a
remote backend: a store serving the same tiles over and over, such as the
source of a tile cache being seeded, keeps them in memory; a store whose
tiles are read once, such as the source of a tile cache already seeded,
may turn the cache off and leave that heap to the index. Local files have
no byte-range cache whatever the setting.

A GeoServer reset (`POST /rest/reset`) or reload drops both caches for the
whole process. Run one after replacing a TIFF under its key on a backend
reporting no version.

### Store URL

| URL | Meaning |
|-----|---------|
| `s3://bucket/rasters/scene.tif` | one Cloud Optimized GeoTIFF, opened by key with no listing |
| `s3://bucket/rasters/` | the TIFFs directly under the prefix, one coverage each |
| `s3://bucket/rasters/**/*.tif` | the TIFFs matching the glob at any depth, one coverage each |

The rules apply in this order; the first one matching decides:

- A URL with `*` is a glob: `*` matches within a path segment, `**` across
  segments, and matching is case-sensitive (`*.tif` leaves `SCENE.TIF`
  out; `**` takes it in). The glob must match the objects, not their
  folders: `2024-*/` lists nothing, `2024-*/*.tif` is the form meant.
- A URL ending in `/` is a directory; its immediate children are listed.
- A bucket root, `s3://bucket` or `s3://bucket/`, lists the objects
  directly under the bucket.
- A URL ending in `.tif` or `.tiff`, in upper or lower case, is one object.
  So is any other HTTP(S) URL, to keep presigned URLs and GET-only
  credentials working.
- A URL with none of the above, such as `s3://bucket/my-cog`, names an
  object when one exists at that key and a directory otherwise, decided by
  one metadata request when the store opens. End a directory URL with `/`
  to skip the question.

In a URL, `?` and `#` start the query and fragment and are not glob
characters; a local path keeps them as file name characters. `[`, `]`, `{`
and `}` are rejected in a URL and in the glob part of a local path. In the
folder or file part of a local path they are ordinary characters. An HTTP
URL without `//` after its scheme is rejected. Local directories and globs
work like prefixes (`/data/rasters/`, `/data/rasters/**/*.tif`). On Azure
Data Lake accounts with a hierarchical namespace, the store cannot tell a
directory from an object by name: end a directory URL with a slash.

Listing a directory or glob needs the backend's list permission
(`s3:ListBucket` on the prefix for S3, and the equivalent on Google Cloud
and Azure). Plain HTTP(S) cannot list. An HTTP(S) directory or glob URL
lists through the storage provider selected for the store, when that is
S3, Azure, Azure Data Lake Gen2 or Google Cloud:
`https://minio.example:9000/bucket/rasters/` with S3 selected,
`https://account.blob.core.windows.net/container/rasters/**/*.tif` with
Azure. With HTTP selected, or over REST with no `storage.provider`, such a
URL is rejected with a message giving the two ways out: select the
provider of the bucket, or use `s3://`, `az://`, `gs://` or a local path.

### Browsing for the URL

The URL field has a "Browse..." button. It opens a dialog over the storage
named by the typed URL and storage parameters, and does not save the store.
The dialog lists one folder at a time, with the size, bands, compression,
overviews, resolution and CRS per `.tif` file. A file rejected by the store
shows the reason in place of those values: a stripped TIFF, for instance,
with the `gdal_translate` options to re-tile it. An unreadable file shows
as unavailable, with the reason. The resolution is the pixel size of the
full-resolution image in the units of its CRS, such as `10 m` or `10 ft`.
The column sorts by that size in meters, and counts a degree as its length
on the equator. A file without an EPSG code for its CRS shows the number
alone and sorts after the others. A local file or folder is written as an
absolute path: GeoServer's file sandbox reads a `file:` URL of a coverage
store as a file name relative to the working directory of the server.

### One store, many coverages

A directory or glob store exposes one coverage per matched TIFF, named
after its key relative to the container with the extension dropped and `/`
replaced by `.`: `2024/scene.tif` under the glob
`s3://bucket/rasters/**/*.tif` is the coverage `2024.scene`. Objects with a
file name starting with a dot, such as the macOS companion file
`._scene.tif`, are skipped. Keys with an empty segment, a `.` or `..`
segment, or a backslash, such as `a//b.tif` on object storage, are skipped
too. Two keys mapping to one name (`a/b.tif` and `a.b.tif`, or `x.tif` and
`x.tiff`) fail a listing reaching both, with a message naming them; rename
one or narrow the store URL. A read by name takes the first key found, in
the order given below. A name ending in a
format extension known to the REST API, `report.json` from the key
`report/json.tif`, needs the response format appended to its REST path,
`report.json.xml`, because the API reads a trailing `.json` as the format.

The store lists its objects when it is first opened: on save in the store
page, or on its first coverage listing or publish over REST. That listing
stops at the second TIFF, at the end of the folder or glob, or at the
listing limit (see "Listing limit" below). A missing local directory, or a
prefix or glob listed to its end without a TIFF, fails with a message; for
a folder with subfolders the message names up to three of them and
suggests the folder holding the TIFFs or a glob. A listing costs one
request per page of entries, 1,000 on S3 and Google Cloud and 5,000 on
Azure: opening takes one request when two TIFFs are within the first page,
and no more than a listing up to the limit otherwise.

A coverage is read by asking the storage for its key, with no listing. In a
directory store the coverage `scene` is the object `scene.tif`, then
`scene.tiff`, `scene.TIF` or `scene.TIFF`, the first one found. Such a
store lists an object with another spelling of the extension, such as
`scene.Tif`, and does not find it by key: rename it. In a glob store the
coverage `2024.scene` is tried as `2024/scene` first, then as
`2024.scene`, with the same four extensions, among the keys matching the
glob. Each TIFF is verified when its coverage is first published or read,
with the diagnostics of "Supported COGs".

A TIFF added later publishes by native name right after its upload when
found by key; a TIFF removed later fails only its own layer. A name not
found is asked for again at most once every five seconds, and a storage
failure during a lookup or a listing is reported as that failure, not as a
missing coverage, to the calls of the next five seconds. The store keeps a
TIFF open while its coverage is in use, and closes it after ten idle
minutes, when the store is modified, or on a global reset
(`POST /rest/reset`). Reopening a TIFF closed as idle reads nothing from
storage while its directories stay in the metadata cache (see "Caching").
Run a reset after replacing a TIFF under its key.

In a glob store the lookup by key does not find a nested key with a dot of
its own, such as `v1.2/dem.tif`. For a name not found by key the store
lists its objects, up to the listing limit, and finds the coverage in a
complete listing. It lists again for a name still not found no sooner than
ten times the duration of its last listing, and at least five seconds
later. A coverage found by key needs no listing, under a folder or glob of
any size.

After a failed listing the names not found by key fail with its failure
until the next one. It comes no sooner than ten times the duration of the
failed listing; a visit of the new-layer page or a REST coverage listing
lists without that wait. Past the limit such a coverage is not found, and
the failure gives the reason; narrow the store URL or raise the limit.

Creating a store over the REST API, listing its coverages and publishing
one by its native name:

```bash
curl -u admin:geoserver -XPOST -H "Content-type: text/xml" \
  -d '<coverageStore>
        <name>rasters</name>
        <type>COG</type>
        <enabled>true</enabled>
        <url>s3://example-bucket/rasters/</url>
        <connectionParameters>
          <entry key="storage.provider">s3</entry>
          <entry key="storage.s3.region">us-west-2</entry>
        </connectionParameters>
      </coverageStore>' \
  "http://localhost:8080/geoserver/rest/workspaces/example_ws/coveragestores"

# The coverages exposed by the store, published or not
curl -u admin:geoserver \
  "http://localhost:8080/geoserver/rest/workspaces/example_ws/coveragestores/rasters/coverages?list=all"

# Publish one; the layer name may differ from the native coverage name
curl -u admin:geoserver -XPOST -H "Content-type: text/xml" \
  -d '<coverage>
        <name>scene_2024</name>
        <nativeCoverageName>2024.scene</nativeCoverageName>
      </coverage>' \
  "http://localhost:8080/geoserver/rest/workspaces/example_ws/coveragestores/rasters/coverages"
```

Always pass `nativeCoverageName` when publishing from a directory or glob
store: a layer published without it reads through the store's
single-coverage path and fails once a second COG appears.

A single-object store is created the same way with the object's URL as
`url`; it exposes one coverage, named after the object.

#### Listing limit

The objects of the store are listed for the new-layer page, the coverage
view page and the REST coverage listing, at most once every five seconds;
TIFFs added since appear on the next visit. A listing examines entries up
to the limit, 10,000 by default, objects and folders alike, matched by the
glob or not. At the default limit that is ten requests on S3 or Google
Cloud, and two on Azure.

Past the limit the listing fails with a message. The new-layer page shows
the message; the REST coverage listing answers GeoServer's generic error
("Error getting coverages from coverage reader.") and the reason is in the
GeoServer log. The store keeps serving the published coverages found by
key and publishes new ones by native name over REST; narrow the store URL
or raise the limit to list its coverages.

These settings are read in this order; the first one present gives the
limit:

| Setting | Where |
|---------|-------|
| `cog.listing.limit` | a connection parameter of the store, "Listing limit" in its page |
| `io.tileverse.cog.listing.limit` | a Java system property of the GeoServer instance |
| `IO_TILEVERSE_COG_LISTING_LIMIT` | an environment variable of the GeoServer instance |
| 10,000 | the default |

Raise it for a store on a fast endpoint, and keep it low on a slow or
distant one: the pages above wait for the listing. A store parameter other
than a whole number above zero fails the store with a message; such a
system property or environment variable is ignored with a warning in the
log. In the store page the field is below the URL. An empty field leaves
the store without a limit of its own and shows the limit of the GeoServer
instance serving the page as sample text. An environment placeholder
(`${...}`) set over REST shows as the sample text of the empty field and
stays on save; saving the store removes another stored value not read as a
number.

#### One file per band

A product stored as one TIFF per band, such as a Sentinel-2 scene, takes
one directory store over its folder, with one coverage per band. A
coverage view of that store (Layers > Add a new layer > the store >
"Configure new CoverageView") composes bands of several coverages, such
as `B04`, `B03` and `B02`, into one layer. Bands of different resolutions
combine too.

#### GeoServer Cloud

The pods of a GeoServer Cloud deployment need nothing from one another for
this store: a pod reads a published coverage by its key, and a change of
the store's URL, credentials or limit reaches the pods as a modification
of the store. A change inside the bucket reaches none of them. After
replacing an object under its key, send the global reset
(`POST /rest/reset`): it reaches the pods, while the reset of one store or
one coverage acts only on the pod answering it.

## Building

```bash
# Build both tileverse-geoserver-parquetry-<version>-plugin.zip and
# tileverse-geoserver-cog-<version>-plugin.zip, in one reactor pass
make plugins

# Build only the COG plugin zip, under cog/target/
make cog-plugin
```

Either way the result is a flat set of jars. Unzip it into an existing
GeoServer installation and restart:

```bash
unzip tileverse-geoserver-cog-<version>-plugin.zip \
  -d "$GEOSERVER_HOME/webapps/geoserver/WEB-INF/lib"
```

To keep the plugin installed but hide the COG store type, start GeoServer
with the `tileverse.geotools.cog.disabled` system property set to `true`.
The type then disappears from the new store page, and stores already
configured with it cannot be opened until GeoServer restarts without the
property:

```bash
JAVA_OPTS="$JAVA_OPTS -Dtileverse.geotools.cog.disabled=true"
```

The plugin is plain Java 17 bytecode, with no preview features, and
requires the GeoServer/GeoTools series this repository currently tracks -
see the root [README](../README.md#requirements).

For a quick development loop without a GeoServer install,
`src/test/java/io/tileverse/geoserver/cog/StartGeoServer.java` boots the
full GeoServer web application with this plugin on the classpath, run from
an IDE (Run As > Java Application).

## Performance testing

The store's request-count discipline is pinned by unit tests against
local fixtures, not by a live network exercise: opening a store and
describing the coverage from its header costs one range read of 64 KB
for each block holding image directories (a single block in a file
written by GDAL), plus one batched read of the tag values and of the
first tile offsets lying past those blocks, whatever the number of
overviews; opening a TIFF whose directories are cached costs nothing. A
window read costs one batched read of its tiles, regardless of how many
tiles the window spans. The chunks of the tile index under the window
cost one more batched read, unless the metadata cache already holds them,
as it does for a file whose index fits the block read at open. A window
needing more than 64 chunks, such as a tall window over a very wide
level, reads them in batches of 64. The internal transparency mask of a
file adds no read: the mask tiles come with the image tiles, and the
mask's chunks of the tile index with the image's. An overview read never
touches the full-resolution level's tile index or tile data.

To validate that discipline against your own endpoint under realistic
network latency, point the store at an S3-compatible object store
fronted by a latency-injecting HTTP proxy and confirm it issues a
handful of well-aligned range requests instead of one request per tile.
Nothing in that setup is specific to this repository: any S3-compatible
endpoint and any latency-injecting proxy will do.

## License

This module is licensed under the **GNU General Public License, version 2
or later** (`GPL-2.0-or-later`), because it is a GeoServer plugin and
reuses GeoServer's GPL-2.0-or-later Wicket components (through
`storage-web`). The full license text is in the `LICENSE` file and the
third-party attribution is in `NOTICE`, both at the repository root and
baked into the module jar's `META-INF` at build time.

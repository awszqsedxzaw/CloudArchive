# CloudArchive Online Format 1

This document specifies the only format supported by the current online core.
The writable-book pages are ASCII Base64 and contain one binary record per book.
Records have a big-endian `CAON` header, format version 1, a 16-bit record type,
the record body, and a trailing SHA-256 of the header and body. Native writable
book `pages` is the only NBT field used. No item custom tags are written.

## Physical layout

Barrel IDs use 8 by 8 by 8 groups. ID zero is the origin. For all IDs, local X
changes fastest, then Z, then Y. Groups append along positive world X. Existing
IDs are stable when more barrels are explicitly included.

The origin uses slots 0 through 3 for the format header, two alternating root
descriptors, and the active commit record. Metadata and data books occupy slots
in explicitly allocated barrels. The initial implementation plans 64 KiB of
binary record bytes per book and 27 books per barrel. This is a software packing
choice and does not establish a server packet or service capacity guarantee.

The origin header records archive UUID, book record capacity, used-slot count,
raw content block size, and layout group edge. Metadata role assignments are
stored in the metadata index. Data and metadata barrels never share roles.
Unselected nearby barrels are never discovered or modified.

## Records

| Type | Contents |
| --- | --- |
| 1 | Origin header |
| 2 | Root descriptor with archive UUID, version and metadata page reference |
| 3 | Commit record selecting one descriptor and its SHA-256 |
| 10 | B+ tree metadata page |
| 20 | Directory or file node |
| 21 | Barrel allocation count |
| 22 | UUID index value |
| 23 | String index value |
| 30 | Content block codec, raw length, raw hash, stored hash and range count |
| 31 | Content block physical range |
| 42 | Local task publication recovery record |
| 50 | Upload source identity and listing fingerprint |

A metadata page is an immutable B+ tree node with at most four keys. Internal
pages contain child page references. Leaf entries hold small values inline.
References contain barrel ID, slot, encoded record length and SHA-256. Reads
enforce a maximum record size, key/value bounds, page fanout, and depth. The
reader keeps at most 64 decoded pages in its LRU cache. Updates copy modified
search paths and preserve the previous committed root until commit succeeds.

Node keys store UUID-addressed directory or file records. A separate folded
parent/name index enforces case-insensitive sibling uniqueness. File block
references are ordered by zero-padded logical offset. Empty files use no data
blocks and retain the SHA-256 of the empty byte sequence.

## Data books

Files are split into independent raw 1 MiB blocks. Each block is independently
compressed with Zstandard level 3 when smaller than raw data, otherwise stored
as RAW. Both original and stored bytes have SHA-256 checks. Identical blocks
with the same raw length and content hash share a block mapping.

Stored block bytes are packed sequentially into immutable books. A range record
contains barrel, slot, byte offset and byte length. One compressed block may span
multiple books. New writes never modify committed books. Replaced file mappings
are removed in the new root, and old owned books become reclaimable only when
no committed page or content mapping refers to them.

## Publication and recovery

Publication stages new data and copy-on-write metadata books, reads each staged
slot back, writes and verifies the inactive root descriptor, then compare-and-
sets the commit record. The commit record alone selects the visible root. The
client must remount and verify server state if a response is ambiguous.

Each in-flight task stores its base commit bytes, target descriptor, desired
commit, staged book bytes, archive UUID and source identity. Resume rechecks the
source, base commit, and all target slots before continuing. Cancel only removes
staged slots when the old commit is still active and the slots are unreferenced.
If neither state can be proven, the task remains for manual recovery. This is
transaction recovery state, not a user-visible file history.

Local ownership records support reclamation of old books. A server book is
removed only after the currently mounted index proves it unreferenced and the
book bytes still match the locally recorded ownership hash.

## Operational limits

The origin cannot hold an unbounded flat index. Metadata extends through
dedicated metadata barrels. Existing data addresses do not shift when metadata
capacity grows. Expansion is limited to empty barrels manually placed and
explicitly included by the user.

The format cannot establish actual writable-book NBT acceptance, network-frame
size, proxy limits, inventory sync behavior, world save ordering, or safe access
to barrels inside a dense layout. Those depend on Minecraft 1.20.1, the precise
Carpet Igny Addition build, rule state, and client/server setup. The
`MinecraftBookStore` performs real container reads and compare-and-set writes
using server-observed inventory updates. It compiles, but has not yet been
exercised against the target server and PCA build. Until that integration test
passes, this document does not claim verified server capacity or persistence
ordering.

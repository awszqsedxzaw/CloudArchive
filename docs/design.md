# Project Design

## Scope

CloudArchive targets Minecraft 1.20.1 with Fabric and Yarn mappings. It loads on the client and stores files in writable books in server-side barrels. The intended environment is single-user creative mode with operator permissions and Carpet Igny Addition's `disableChunkBan` rule enabled. File management, encoding, integrity checks, and transfers are client-side.

The project supports the current archive format only. Writable books use native `pages` NBT and no custom item tags. Uploads submit NBT-bearing items through the creative inventory path, then move them to barrels with server-observed confirmation. Barrel placement and expansion are manual. The mod does not place or replace blocks.

The origin barrel at local `(0,0,0)` stores the format entry point and commit records. Metadata may use dedicated metadata barrels. Data barrels store file data. Barrel IDs use dense `8x8x8` groups, with X changing fastest, then Z, then Y. Groups extend in positive world X. Explicitly adding metadata capacity does not shift existing data IDs.

## Supported Operations

The backend provides directory creation and listing, upload and download, overwrite, rename, move, delete, integrity verification, resumable transfers, and reclamation of unreferenced books. Directory uploads merge by default, replacing same-name files and preserving remote-only entries. Mirror sync is separate, stages changes first, and requires explicit confirmation before removing remote-only entries inside its destination.

There is no recycle bin or user-visible version history. Commit recovery state protects interrupted operations and is removed after resolution. Access assumes one writer. Other world changes are detected where possible and can pause an operation.

## Implementation

- `BarrelAddressing` maps stable IDs to the dense physical layout.
- `BarrelAllocation` records explicit origin, metadata, data, and free roles.
- `WritableBookCodec` encodes bounded binary records in Base64 book pages.
- `ContentBlockCodec` stores independent 1 MiB blocks as Zstandard level 3 or RAW and verifies SHA-256 hashes.
- `PagedIndex` stores copy-on-write metadata in bounded B+ tree pages.
- `OnlineArchive` implements archive initialization, file operations, uploads, downloads, task recovery, and reclamation.
- `MinecraftBookStore` connects the storage engine to observed client inventory and container state.
- `/cloudarchive` exposes backend operations while the file manager UI remains unfinished.

The configured default key for the unfinished main menu is `N`.

## Verification and Open Risks

`gradlew check build` compiles the client adapter and runs storage-core checks for addressing, compression, index persistence, file operations, recovery, and reclamation. The self-tests use a simulated book store and do not establish live server behavior.

The exact target server build has not been exercised. Effective writable-book NBT capacity, network and proxy limits, container synchronization, access to dense barrel layouts, and persistence ordering across chunks remain open integration checks. Client read-back does not prove that server data has reached durable storage. Multi-chunk publication is not a disk-level atomic transaction.

The shipped native compression dependency currently targets Windows x86_64. A separate build is needed for another operating system or architecture.

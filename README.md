# CloudArchive

CloudArchive is a client-side file archive mod for Minecraft 1.20.1, Fabric, and Yarn. It stores files in writable books placed in manually prepared barrels in a server world. The intended server setup uses creative mode, operator permissions, and Carpet Igny Addition with `disableChunkBan` enabled.

The storage engine supports directories, file upload and download, overwrite, rename, move, delete, merge upload, confirmed mirror sync, integrity checks, resumable tasks, and reclamation of unreferenced books. Data is stored using native writable-book NBT fields. The mod does not place or replace world blocks.

The file manager UI is not implemented. The backend is currently operated through `/cloudarchive` client commands. `N` is the configured default key for the unfinished main menu.

## Build

The current distributable embeds the Windows x86_64 `zstd-jni` native library. Other operating systems and architectures need a matching build before use.

```powershell
$env:JAVA_HOME = 'C:\applications\Java\jdk-21'
.\gradlew.bat check build
```

The project targets Java 17 bytecode. The distributable JAR is written to `build\libs`.

## Documentation

- [Usage and commands](docs/usage.md)
- [Confirmed requirements and implementation status](docs/design.md)
- [Online storage format](docs/online-format.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)

## Validation status

`gradlew check build` runs the Java build and storage-core self-tests. The client adapter has not yet been tested against the target Minecraft server and its exact Carpet Igny Addition build. Book NBT limits, network and proxy limits, dense barrel access, synchronization behavior, and world-save ordering remain unverified.

## License

CloudArchive is licensed under the MIT License. Third-party components retain their own licenses.

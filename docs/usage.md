# Usage

## Requirements

- Minecraft 1.20.1 with Fabric
- Windows x86_64 for the current distributable, which embeds the matching Zstandard native library
- Creative mode and operator permissions
- A server configured with Carpet Igny Addition and `disableChunkBan`
- Manually placed barrels laid out from a chosen origin

The UI is not implemented. Commands below run in the Minecraft client. The first bind and initialization should be performed while the player can access the origin barrel.

## Bind and Initialize

Bind the barrel at the given world coordinates as the archive origin:

```text
/cloudarchive bind <x> <y> <z>
```

Initialize the archive with the number of barrels available from the origin, including the origin itself:

```text
/cloudarchive init <barrel-count>
```

The origin is ID zero. The client only uses explicitly included barrels and does not discover or modify nearby barrels automatically. Add manually placed empty capacity later with:

```text
/cloudarchive include <barrel-count>
```

The value is the total included barrel count, not an increment. Barrel roles are assigned by the archive.

## Commands

Remote paths are archive-relative. Quote arguments containing spaces. Local paths should use forward slashes in command arguments.

| Command | Purpose |
| --- | --- |
| `/cloudarchive ls [remote-path]` | List a directory |
| `/cloudarchive mkdir <remote-path>` | Create a directory |
| `/cloudarchive rename <remote-path> <new-name>` | Rename a file or directory |
| `/cloudarchive move <remote-path> <destination-directory>` | Move a file or directory |
| `/cloudarchive delete <remote-path>` | Delete a file or directory |
| `/cloudarchive upload <local-path> <remote-path>` | Upload a file or merge-upload a directory |
| `/cloudarchive download <remote-path> <local-path>` | Download a file |
| `/cloudarchive verify <remote-path>` | Verify a file's contents |
| `/cloudarchive plan <local-directory> <remote-directory>` | Preview mirror changes and print a confirmation token |
| `/cloudarchive mirror <local-directory> <remote-directory> <token>` | Perform the confirmed mirror operation |
| `/cloudarchive tasks` | List pending transfer task IDs |
| `/cloudarchive resume <task-id>` | Resume a pending task |
| `/cloudarchive cancel <task-id>` | Cancel a task when remote state can be safely established |
| `/cloudarchive reclaim` | Reclaim books proven to be unreferenced |

Mirror sync deletes remote-only entries inside the selected remote directory after staging succeeds. Review the plan and use its exact token. Normal directory upload preserves remote-only entries.

## Recovery

Transfers run as a single background task. A disconnect or uncertain server response can leave a pending task. Reconnect to the same server and dimension, keep the archive binding unchanged, and run `tasks` followed by `resume <task-id>`. The client checks server-observed state before continuing. Do not manually alter staged slots while recovery is pending.

The client also preserves player staging-slot state if an operation stops unexpectedly. Restore or resolve this state before rebinding to another origin.

## Build and Tests

```powershell
$env:JAVA_HOME = 'C:\applications\Java\jdk-21'
.\gradlew.bat check build
```

This builds Java 17 bytecode and runs storage-core self-tests. It does not replace live testing against the exact server and Carpet Igny Addition build. In particular, the actual book size limit, proxy limits, barrel access, and persistence behavior remain unverified.

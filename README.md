# EpicAI Possession

Watch through a mob's eyes or control an EpicAI actor using a vanilla Minecraft
client. This Paper 26.3 plugin handles `/possess` commands.
[EpicAI-Core](https://github.com/Dragonswithin/epicai_core) handles movement,
camera, player isolation and restoration.

## Commands

| Command | Action |
| --- | --- |
| `/possess` | Enter selection mode. Left-click an eligible mob or actor to control it. |
| `/possess watch` | Select a mob or actor to observe without controlling it. |
| `/possess <id>` or `/possess watch <id>` | Target a Core actor ID or entity UUID directly. |
| `/possess status` | Check Core capabilities and your current session. |
| `/possess release` | Leave selection or possession and return to your player. |

## Build and test

Use JDK 25 and Bash. Clone both repositories into the same parent directory:

```bash
git clone https://github.com/Dragonswithin/epicai_core.git
git clone https://github.com/Dragonswithin/epicai-possession.git
(cd epicai_core && ./gradlew jar)
cd epicai-possession
scripts/build.sh
```

The script reads Core's Paper version, builds its API jar and runs the plugin
build, tests and dependency checks. Set `EPIC_AI_CORE_ROOT` to use another
Core checkout or `EPIC_AI_CORE_API_JAR` to supply a prebuilt API jar.

## Install and configure

Place the Core runtime jar and `build/libs/epicai-possession-0.1.0-SNAPSHOT.jar`
in the server's `plugins/` directory and restart. Core API 3.x is required.
The Core API jar is for compilation only.

Both permissions default to operators:

- `epicaipossession.possess` allows observation and control.
- `epicaipossession.possess.world` allows block interactions through the actor
  when Core's `world-actions.enabled` is also on.

To allow possession of actors owned by other plugins, add `epicai-possession`
to `possession.plugins` in Core's configuration. The list is empty by default.
An actor's owner can still refuse possession.

## License

[GNU General Public License version 3 only](LICENSE) (`GPL-3.0-only`).

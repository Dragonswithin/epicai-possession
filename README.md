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

Core must also allow this plugin. Add `epicai-possession` to
`possession.plugins` in `plugins/EpicAI-Core/config.yml` and run
`/epicaicore reload`. The list is empty by default. Core then refuses selection
mode and vanilla mobs with `not_authorized`, and also other plugins' actors
unless their plugin delegates control. An actor's owner can still refuse
possession.

## AI tools

While the server runs, an AI assistant on the same computer can ask the plugin
who possesses what and why a possession was refused. If you allow it, the
assistant can also release a player.

**The tools are off until you switch them on.** The plugin writes
`plugins/EpicAI-Possession/config.yml` at its first start, also after an update
from a version that had no such file. Set `ai-tools.access` there and restart
the server:

| `ai-tools.access` | What an assistant may do |
| --- | --- |
| `"off"` | Nothing. This is the default, also when the word is missing or unknown. |
| `"read"` | Use the reads below. |
| `"full"` | Use the reads and `release`. |

| Read | What it answers |
| --- | --- |
| `status` | The Core API version found and required, and which player watches or controls which actor or mob since when. |
| `possessable` | EpicAI actors that can be watched as far as the plugin can tell, which of them can also be controlled, and how near a player must be. Vanilla mobs are not listed. |
| `explain` | Why a player cannot watch or control a target: each rule, the value it saw and what would satisfy it. Also the player's last refusals since the server started. |

No read changes anything, loads a chunk or starts a possession. Core does not
publish every rule, for example whether `possession.plugins` names this plugin.
The answers call such a rule unknown.

| Change | What it does | How to undo it |
| --- | --- | --- |
| `release` | Returns a player from what they possess, watch or select, like `/possess release`. | Only the player can possess again. **A mob can be lost for good:** the server may remove it once no player is near, for example a zombie without a name tag. |

Calling `release` changes nothing yet. The assistant gets a plan that says what
will happen, and applying the plan is a second step. It is refused if the
possession has changed since. If the mob could be lost, the plan says
`permanent`, and applying it does nothing until the assistant confirms that too.
The plugin cannot see whether you agreed, so have your assistant's program ask
you before each `plugin_apply`. Each release is a line in the server log.

No tool starts a possession, moves a body or selects a target. Only players with
the permission can do that, in the game.

**What an assistant learns about your players.** Answers hold names and UUIDs.
They say who possesses what, whether a player is online, alive and permitted to
use `/possess`, how far away a target is, and in which world an actor is. They
hold no coordinates. An assistant whose model runs on somebody else's computers
sends the answers there, so switch the tools on only if that is all right for
you and your players.

### Connect an assistant

The plugin's jar is also the program that an assistant starts to reach the
running plugin: an MCP
([Model Context Protocol](https://modelcontextprotocol.io)) server on standard
input and output. It opens no port. With Claude Code, for example:

```bash
claude mcp add epicai-possession -- java -jar /path/to/server/plugins/epicai-possession-0.1.0-SNAPSHOT.jar mcp
```

Other assistants take the same command in their MCP settings. It needs Linux or
macOS, the Java version that runs the server, and the system account that runs
the server. The assistant gets three tools: `plugin_tools` lists the operations,
`plugin_call` reads or plans a change, and `plugin_apply` makes a planned change.
So you can allow the first two for good and be asked each time for the third. To
test the connection, run the `java` command with `check` in place of `mcp`.

The file name holds the version, so the command changes with the version. The
running plugin decides what is allowed, and no tool can change
`ai-tools.access`. The program reaches it through `ai-tools.sock`, a private file
in the plugin's folder that is there while the server runs with the tools on.

## License

[GNU General Public License version 3 only](LICENSE) (`GPL-3.0-only`).

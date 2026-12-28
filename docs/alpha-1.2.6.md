# Alpha 1.0.15–1.2.6 protocol work (experimental)

This feature is **incomplete and untested with a real Alpha client**. A
synthetic client has exercised selected actions against a real vanilla server,
not full gameplay or authentication. The Alpha protocol 13/14 and 1–6 experiment is enabled by
default; use it only on a disposable test server after obtaining a build. Beta
1.7.3 remains the normal supported path.
To disable the experimental Alpha route, start ViaProxy with:

```sh
java -Db2r.experimentalAlpha=false -jar ViaProxy.jar
```

The switch belongs before `-jar` and must be used on the ViaProxy JVM, not the
Minecraft client. Leaving the experiment enabled does not change authentication
or rewrite the client's protocol version. `strict-version-check` rejects all
Alpha routes, including Alpha protocol 14 (which shares the number used by
Beta 1.7.3); it defaults to false. Alpha 1.0.15 has no handshake and cannot
receive an authentication server ID, so it is rejected when `online-mode` is
enabled rather than attempting an unauthenticated login. Other Alpha online
authentication has not been verified. Do not turn off a
server's authentication or access controls to use this experiment.

## Current experimental path

* A fragmented old-style handshake is buffered without discarding bytes. With
  the switch enabled, a legacy ASCII/modified-UTF handshake selects the Alpha
  path; other Beta and modern connections keep their regular routes. Older
  Beta handshakes share that encoding, so the following login is checked for
  protocols 1–6 and 14; other versions with a recognized login layout receive a
  disconnect rather than being silently
  treated as Alpha. Only the first handshake and login are forwarded. Chat,
  inventory and gameplay are suppressed until the protocol is checked and the
  Beta login response arrives; keepalives and disconnects can still pass.
  Alpha 1.0.15 (protocol 13) starts directly with a short login; in offline
  mode the bridge synthesizes the internal Beta handshake and suppresses its
  response. Both initial protocols 13/14 use conservative protocol-1 gameplay
  filtering, and time updates are suppressed because those clients lack the
  packet. This is a synthetic-tested approximation, not established client
  compatibility. This gating does not implement or replace authentication.
* Alpha 1.0.17–1.1.x (protocols 1/2) has a shorter login without seed or dimension;
  the bridge synthesizes those fields toward Beta and removes them on the
  response. It only accepts an overworld login. Pre-Halloween blocks 86–91
  (and 85 for protocol 1) are replaced by stone in chunks and block changes,
  and later inventory items are hidden. Protocol 1 lacks full inventory and
  spawn-position packets; they and mob spawns are suppressed, and item selection
  and placement are disabled because no trusted inventory can be projected.
  This is a conservative approximation, not verified collision or inventory
  equivalence. Protocols 1–3 suppress unsupported entity velocity
  and attachment packets, suppress ambiguous sheep/cow spawns, and map chicken
  to the earlier ID 91 where mob spawns are enabled. Protocols 1/2 also
  suppress later Nether mobs. For protocols 1–4, metadata-derived animations are suppressed because older
  client handlers interpret animation IDs differently; ambiguous 1.2.2
  interaction packets have no action field and are suppressed. Health and
  respawn packets do not exist in protocols 1–4: positive health updates are
  hidden, and death or a server respawn/dimension change disconnects the client
  with a reconnect message instead of leaving it desynchronized. These clients
  therefore do not have working health or respawn support.
* For Alpha clients, formatting codes are removed from server-to-client chat
  and disconnect messages. Alpha's renderer can crash on a line ending in a
  color code, and chat wrapping can create such endings inside a message.
  This loses chat colors; handshake, login, player names and serverbound text
  are unchanged. It is not a general sanitizer for every client-rendered string.
* Alpha framing and the handshake/login/chat codecs sit around the existing
  Beta2Release codec. Health, movement, respawn, player/mob/item spawn, held
  items, pickup and selected entity updates are translated or forwarded where
  implemented. Selected Beta object spawns (boats, minecarts, TNT, arrows,
  snowballs and fishing hooks) use the Alpha layout; embedded Beta velocity is
  sent as a separate Alpha velocity packet. Protocols 4/5 multiply velocity
  components by four, saturating values outside the signed-short range. Protocols
  1–3 do not receive velocity or vehicle attachment packets. Since
  protocols 1–5 have no explosion packet, their visible exploded blocks are sent as
  individual air updates instead; explosion effects and knockback are not
  emulated by that conversion. Some giant, ghast and zombie pigman mob IDs are
  recognized when available in that protocol. Vehicle interactions are only
  attempted for protocols 5/6, and reliable riding, physics and projectile
  behavior are not established. Earlier clients suppress unsupported object types.
  Player-only equipment and swing updates are filtered for non-player entities,
  and item pickup packets with non-living collectors are converted to removal
  to avoid invalid casts in the Alpha client. If an unsupported object, mob or
  item spawn reuses a visible entity ID, the old entity is removed and can no
  longer be targeted instead of remaining as a ghost. Spawn and destroy packets
  cannot replace or remove the local player's tracked ID. Chunks and block updates receive
  the Alpha block fallback mapping. Unchanged chunks reuse their validated
  compressed stream rather than being compressed a second time; blocks that
  need a version-specific fallback still trigger a full rewrite. For protocols 2–6, player inventory packets
  are projected into an Alpha inventory;
  the main group has 37 entries, with the extra Alpha slot kept empty because
  it has no Beta player-inventory counterpart. Unknown items are hidden, and
  player inventory changes are not forwarded.
  Identical client inventory reports are ignored; conflicting reports receive
  a correction from the last trusted server snapshot, then item selection is
  disabled until another full snapshot arrives. Since Alpha updates a whole
  inventory group at once, partial Beta slot updates are suppressed when no
  full server snapshot is trusted; otherwise they could replay stale slots.
  This can leave the visible inventory out of date until a new full snapshot.
  This is not inventory editing.
  Dig start/finish and swing are forwarded. Interactions with visible entities
  are only attempted for protocols 5/6.
  Selecting and using an item
  is attempted only when a complete, unambiguous server inventory identifies
  its hotbar slot; duplicate IDs, unsupported hotbar items, client inventory
  edits, unsupported windows and respawns prevent this inference until the
  state is known again.
  The bridge has been tested with Netty embedded channels, including compiled
  upstream BetaProtocollib classes and the upstream Beta2Release encoder and
  decoder sources. The standalone codec test still stubs Beta2Release's logger
  and utility class; it does not run the actual ViaProxy installation, complete
  Beta2Release application, or published Beta2Release dependency.
* This is a **restricted prototype, not playable compatibility**. Inventory
  edits, item drops, windows, signs, unsupported object entities and various
  other packets are suppressed, not emulated. In contrast, chat and commands, movement,
  respawn, digging, sneaking, entity interactions, and some item use and
  placement do reach the server and can change the world. Alpha's digging
  finish action is translated to Beta's different finish code; Alpha's
  progress and abort packets are suppressed because this Beta2Release handler
  does not accept an abort code, and its own digging timeout handles
  cancellation. Alpha's sneak animations become Beta entity actions. Basic
  Beta entity fire flags and remote-player sneak flags are translated back to
  Alpha animations only for protocols 5/6; other entity metadata remains unsupported. This is not a
  spectator-mode or read-only security guarantee. Item selection is only a
  heuristic: Alpha does not send a hotbar index, and client/server inventories
  may still diverge.
  Recognized unsupported Beta window opens are suppressed and normally closed
  back to the server; invalid or unrepresentable window IDs are not auto-closed.
  Deferred closes are tied to the particular open event, including when the
  server reuses an ID, so an older close cannot target a newer window.
  This does not implement containers. Placing and interacting with containers
  cannot be relied on; missing entity metadata, blocks and UI can make the
  client behave incorrectly.
* Alpha's login contains a password field with no Beta equivalent; it is not
  forwarded. No authentication checks are added or bypassed. Authentication
  compatibility with historical clients has not been established.
* Alpha cannot represent all Beta block IDs or metadata. Approximate visual
  substitutions do not reconcile collision or server-side state. Individual
  block updates outside Y 0–127 are suppressed; mixed multi-block updates keep
  only visible-height entries in order. Explosion block records are also
  filtered to Y 0–127 using Alpha's signed offsets and integer-truncated center;
  invalid coordinates or nonpositive/non-finite radii are suppressed. Both
  Alpha 1.2.6 and Beta 1.7.3 read the multi-block count as unsigned; frames with
  up to 65,535 entries are accepted.
  Beta's byte-sized Y coordinate has
  already lost any higher bits by the time this bridge sees it, so this is not
  a general modern-world height translation. Chunks outside Y 0–127, invalid
  zlib data and unsupported chunk sizes are rejected and can close the
  connection. The chunk codec accepts regions of up to 16 × 128 × 16 with an
  even starting Y and even height, and imposes a 2 MiB compressed-packet limit.
  Alpha copies metadata and light in vertical pairs, so vertically unaligned
  regions are rejected. Regions crossing X/Z chunk edges are translated as
  separately packed segments, preserving their light arrays. Beta2Release's
  current full-chunk encoder produces aligned 16 × 128 × 16 regions. For a
  partial modern column, the plugin sends only its present 16-high sections,
  instead of replacing absent sections with the empty contents of a newly
  allocated full-height chunk. Full columns reset their cached state and are
  marked loaded even when entirely empty; non-cacheable replacements clear old
  cached door data, and cache reads/writes outside Y 0–127 are ignored. These
  changes also affect the normal Beta path. They do not recover earlier lost
  state or implement modern height translation.

## Tests and references

The Gradle `check` task includes `movementHeightIntegrationTest`,
`relativeTeleportIntegrationTest`, `modernInboundBridgeTest`,
`blockStorageMixinIntegrationTest`, `partialChunkSectionsTest`, `partialChunkMixinTransformTest`, `partialChunkTranslatorIntegrationTest`,
`transliterationTest`, `chatMixinTransformTest`, `startupMixinTransformTest`,
`configurationMixinIntegrationTest`, `positionLoginOrderingTest`,
`clientProtocolDetectorTest`, `alphaFramingTest`, `alphaLoginCodecTest`, `alphaWorldCodecTest`,
`alphaInventoryViewTest`, `alphaSessionBridgeTest`,
`alphaBetaCodecIntegrationTest`, and `alphaBeta173CodecIntegrationTest`.
The last two exercise the Beta 1.6.6 and Beta 1.7.3 registries in separate JVMs.
Packet layouts were cross-checked against
[ViaLegacy](https://github.com/ViaVersion/ViaLegacy/tree/main/src/main/java/net/raphimc/vialegacy/protocol/alpha/a1_2_3_5_1_2_6tob1_0_1_1_1/packet)
and [BetaProtocollib](https://github.com/DirtPowered/BetaProtocollib/tree/master/src/main/java/com/github/dirtpowered/betaprotocollib/packet/Version_B1_7).
The standalone codec runs used Beta2Release source revision
`667183457d278705341eb803a280542846498fe4` and BetaProtocollib source revision
`710b06f3e7f276f8c2809169ca5d04659f76bf9f`, not a verified build of the
configured Beta2Release snapshot. They cover the Netty codec boundary, not a
running Minecraft client, ViaProxy instance, or server. The unsigned multi-block
count was additionally checked at 32,767, 32,768 and 65,535 entries against an
isolated decompiled Alpha 1.2.6 packet reader. Cross-chunk block, metadata and
light results were compared using the decompiled Alpha 1.2.6 and
[Beta 1.7.3](https://github.com/qad3n/b1.7.3-decomp-client) chunk-copy methods
in isolated test fixtures with simplified surrounding objects. The actual
upstream chunk translator was transformed and executed with fixture packet and
session classes for full columns, all 256 partial-section masks, signs and
lighting. The upstream chat/title translators and language storage were also
transformed and executed with fixture text and session dependencies. The
upstream digging and entity-action handlers were executed behind the Alpha
bridge and Beta codec with fixture session and modern-packet
classes, checking start, progress, abort, finish and sneak transitions for both
Beta registry versions. The decompiled Alpha packet readers for digging and
animation were separately compiled with surrounding-class stubs and checked
against the relevant wire values. These fixtures do not reproduce a real
server session. The configured dependency and live clients were not exercised.

An additional offline Gradle 9.9.1 fixture compiled the entire plugin and all
standalone test sources against source-built Beta2Release and BetaProtocollib,
a verified ViaProxy 3.5.1 JAR, and source-built MCStructs and NightConfig. Its
`clean check` ran all suites and Checkstyle. The chunk integration test used the
transformed upstream translator, real Beta2Release session and chunk classes,
real BetaProtocollib packets, and a Netty embedded channel; it covered all 256
section masks, full columns, signs, missing skylight and full-column cache
reset. A separate transformed-cache test checks stale door replacements and
out-of-height reads and writes. All startup mixins were transformed together,
including a configuration integration test which
creates and reloads its file in an isolated temporary directory. The
configuration mixin avoids relying on local-variable debug information and
saves the initial defaults synchronously rather than leaving a pending write
when the constructor returns. The position translator marks the session logged
in before flushing the initial position, avoiding a race that could discard an
immediate movement packet. A transformed-method test checks this ordering.
The same position translator now resolves relative teleport components against
cached feet coordinates; another test covers all 32 flag combinations and
consecutive teleports. The upstream serverbound teleport response incorrectly
used legacy eye Y; it now uses feet Y, checked for all 32 flag combinations.
This fixes a concrete coordinate error, but is not proven to explain the
intermittent movement failure described below. Movement at Y=0 or below updates
the cache, except for vehicle sentinel packets. A channel test checks that a
late backend frame is released when the embedded session has closed. Embedded
inbound/outbound queues are also released on either side closing, and terminal
Beta kicks close and unregister their sessions after the packet is flushed.
The reference-count test repeats both close orders 1,000 times; a mutant without
queue cleanup fails that test. The MCProtocolLib used in this
fixture was built from the upstream 1.12.2-2 tag, with a local
`getRawMessage` compatibility change: the configured fixed artifact was not
available and equivalence is not established. The MCStructs 2.5.4 release is
likewise not the configured 2.5.4 snapshot. This fixture removed the unavailable
Gradle plugins and substituted local classpaths; it was not the project build.
Gradle's empty default `test` task is allowed to discover no tests because
`check` explicitly runs the standalone suites.

The Java 21.0.8 installation was linked from 69 JDK modules obtained from a
third-party repository, not an independently verified official distribution.
The Gradle installation was also independently obtained and differs from the
project's pinned Gradle 9.9.4. These checks do not substitute for the full
Gradle build: the pinned wrapper download failed, and the offline build could
not resolve the configured plugins and Beta2Release dependency. No release JAR
has been produced or tested.

### Optional local ViaProxy smoke tests

The following scripts exercise a **supplied packaged plugin JAR** and ViaProxy
JAR using loopback-only synthetic clients and mock backends. They run in
temporary directories, use offline-mode sessions, and terminate the processes
afterwards. They are not part of `check` because they require those JARs:

```sh
python3 scripts/legacy_login_smoke.py --viaproxy /path/to/ViaProxy.jar --plugin /path/to/plugin.jar

# Optional: Node.js 22+ and pinned mock-server dependencies for the play test.
npm ci --prefix scripts/play_mock --ignore-scripts
python3 scripts/legacy_play_smoke.py --viaproxy /path/to/ViaProxy.jar --plugin /path/to/plugin.jar
```

Pass `--java /path/to/java` or `--node /path/to/node` when needed. The login
smoke test checks fragmented Alpha and Beta handshakes, rejection of an
unsupported Alpha version without contacting the backend, the 1.20.4 login
handshake, and a synthetic disconnect. Optional `--strict-version-check` and
`--online-mode` login-smoke modes check rejection without a backend connection;
`--language-file /path/to/en_us.lang` additionally checks that startup loads a
non-empty English translation file without a network download;
the strict test also checks Beta 1.7.3 still connects. The play test uses a local
`minecraft-protocol` 1.20.4 peer with its pinned registry data. For all ten
protocol variants (Alpha 13/14 and 1–6, and Beta-format 13/14) it checks login, initial position,
an immediate movement, chat in both directions, scripted sneak start/stop,
dig start/finish, an all-air chunk and a
subsequent stone block update. It checks a modern multi-block update containing
a door and stone, including the exact outgoing coordinates and IDs, as well as
single-block updates outside the legacy height range. It also checks Alpha's
aborted-dig and foreign-entity-action filtering. ViaProxy
itself may still perform its own update checks; the mock backend and test
connections are restricted to loopback. Beta-format 13 is a limited synthetic
probe related to Beta 1.6–1.6.6, not verified compatibility: the test uses the
Beta 1.7.3 layout and has no real 1.6 client, and 1.7-only blocks and items are
not yet filtered. It requires `strict-version-check = false` and must not be
considered supported.

An optional disconnect stress test sends fragmented handshakes and alternates
client/server disconnects, with Netty paranoid leak detection. With JDK `jcmd`
it can compare live session and bridge object counts after garbage collection:

```sh
python3 scripts/legacy_login_smoke.py --viaproxy /path/to/ViaProxy.jar \
  --plugin /path/to/plugin.jar --disconnect-stress 500 --jcmd /path/to/jcmd
```

A 524-session run (including warmup) had zero live `ViaProxyBetaSession` and
`Alpha126GameplayBridge` instances in both heap histograms, and no Netty leak,
closed-channel or illegal-reference-count report. This is limited coverage, not
a proof of no leaks: it does not measure all class types, native memory,
long-running loaded worlds or real-client behavior. The chunk block cache uses
an empty loaded-column marker and sparse entries, promoting to a bounded short
array for dense cached blocks and releasing it again when entries are removed.
Integration tests check unloaded/reloaded columns, stale-door replacement,
20,000 randomized updates and promotion/demotion; these structural checks are
not a long-term heap benchmark.

Player-list entries are scoped to the session that received them and are
cleared on disconnect. When the dimension visible to Beta changes, cached
chunks and entities are cleared; the same-dimension respawn keeps the existing
world, matching the Beta client. The upstream End-to-Nether mapping still makes
those two dimensions indistinguishable to Beta, so transitions between them
remain a compatibility limitation. A scripted Beta-format client also passed
a Nether transition, chunk load and block update on the local vanilla server.

The optional loaded-world stress test creates 16 chunks and 64 player-list
entries for each connection, deliberately omits player-list removals, then
checks selected live class counts after GC:

```sh
python3 scripts/legacy_play_smoke.py --viaproxy /path/to/ViaProxy.jar \
  --plugin /path/to/plugin.jar --world-stress 128 --jcmd /path/to/jcmd
```

In one 129-session run, the selected session, player-list cache, chunk cache
and player-entry instance counts returned to zero. A deliberately reverted
global-cache variant retained 256 player entries and failed this test. These
are synthetic, sequential sessions and do not prove that all heap or native
memory leaks are absent.

A timed mixed-protocol soak can also be run with concurrent Alpha and Beta
sessions. Each batch is disconnected before sampling, so the JSON `SOAK`
lines compare post-GC object counts, heap histogram totals, process RSS,
thread count and JVM native-memory committed totals. RSS and native committed
memory include allocator caches and other JVM components; neither alone proves
or disproves a leak. The harness keeps a bounded log tail and separately
retains the first leak/reference-count/concurrent-modification diagnostic, so
long runs do not accumulate every log line or forget an earlier warning. On a
socket timeout it captures a JVM thread dump before closing the test socket;
that dump may contain thread names and paths, so review it before sharing.
This requires Linux `/proc` and a JDK with `jcmd` and native memory tracking.
The harness regression tests can be run with
`python3 -m unittest discover -s scripts -p 'test_*.py'`. For example:

```sh
python3 scripts/legacy_play_smoke.py --viaproxy /path/to/ViaProxy.jar \
  --plugin /path/to/plugin.jar --soak-seconds 300 --soak-clients 6 \
  --soak-sample-seconds 30 --jcmd /path/to/jcmd
```

A startup ordering guard installs the backend bridge only after its packet
pipeline is initialized. It did not eliminate occasional login timeouts: a
later instrumented ViaProxy 3.5.1 run captured two threads interleaving a
compression pause and a login pause. One thread read the backend's disabled
auto-read state while the other restored the previous state; both restores
then completed with an empty stack but auto-read still disabled. A test-only
forced interleaving reproduced the timeout before the workaround and passed
with it. The instrumented ViaProxy is not part of the plugin or release ZIP.

The workaround avoids negotiating frontend compression **only for this plugin's
in-process 1.12.2 bridge**. There is no network hop on that leg; backend
compression is still handled by ViaProxy. Normal 1.12.2 frontend connections
retain their configured compression, and custom compression handlers are not
replaced. This is a scoped workaround, not a general fix for ViaProxy's shared
`ChannelUtil` implementation; other clients or other causes could still see
a timeout. Compatibility with other ViaProxy versions or plugins is not
established.

With the workaround, an uninstrumented Java 25 fixture run completed 3,894
mixed Alpha/Beta sessions in 302.6 seconds with six concurrent clients. The
five selected session/world classes were zero at baseline and after each
drained sample. Live-heap totals changed from 226,583,440 to 226,729,048
bytes, RSS from 539,948 to 629,072 KiB, and native committed memory from
571,117 to 583,869 KiB. A second uninstrumented run on Java 21 completed
4,008 sessions in 303.2 seconds; the selected classes were also zero at each
drained sample. Its live heap changed from 225,905,944 to 226,075,904 bytes,
RSS from 520,816 to 617,612 KiB, and native committed memory from 560,434 to
582,962 KiB. These are individual measurements, not proof that all heap or
native memory leaks are absent. A separate instrumented run completed 4,026
sessions; instrumentation can alter timing.

A source review found a separate shutdown-lifecycle issue in the substituted
upstream Beta2Release: its `Server` creates a scheduled tick executor without
keeping it for shutdown, and `Main` registers a JVM shutdown hook. The plugin
now tracks these resources and attempts to close sessions and stop the worker
on disable or failed startup. Tests exercise the transformed shutdown and an
embedded active session; a separate runtime probe also observed the tick thread
stopping when disable was called. This does not establish that all resources or
classloaders can be unloaded, and complete hot reload remains unverified and
is not recommended. Restart the whole ViaProxy process instead.

These scripts passed against ViaProxy 3.5.1 and a **locally assembled fixture
plugin**, not the configured release build. The current fixture reuses the
previously assembled dependency classes and recompiles plugin sources with
Eclipse ECJ 3.45 targeting Java 21 and a test-only ASM relocation, rather than
the project's Gradle jar-transformer. All standalone Java test entry points,
including their Beta 1.7.3 variant, and Checkstyle 14.4.0 passed against this
substituted classpath on Java 21; the configured Gradle build itself was not
rerun. The mock peer is not a real Minecraft server.

### Optional vanilla-server test

`legacy_vanilla_smoke.py` starts a **supplied official Minecraft 1.20.4 server
JAR** and the supplied ViaProxy/plugin JARs in temporary directories, then runs
scripted Alpha and Beta clients against it. It verifies the server JAR against
Mojang's published 1.20.4 SHA-1 and requires Java 21+. Read the
[Minecraft EULA](https://aka.ms/MinecraftEULA) and pass `--accept-eula` only if
you agree to it:

```sh
python3 scripts/legacy_vanilla_smoke.py --server /path/to/server-1.20.4.jar \\
  --viaproxy /path/to/ViaProxy.jar --plugin /path/to/plugin.jar --accept-eula
```

Pass `--java /path/to/java` if needed. The script creates a throwaway world,
uses offline mode and a temporary RCON password, binds its test listeners to
loopback, and stops both processes. The server may itself attempt network
requests during startup. The test builds a platform at Y=63 because a modern
superflat spawn can be below the legacy world range. It checks a real join,
chunk contents, chat, movement, server-side block changes and digging, inventory
and placement, relative teleport, and movement at Y=0 for Alpha protocols 13/14
and 1–6 and Beta-format 13/14; inventory and placement are excluded for Alpha
13/14/1. Beta 13 here is a synthetic layout probe, not established Beta 1.6.6
support.
The script also verifies the safe death disconnect for Alpha 13/14 and 1–4.
It passed with ViaProxy 3.5.1 and the temporary fixture plugin
described above. One later run failed because the first movement did not reach
the expected server position; an immediate rerun passed all variants. After
the feet-Y acknowledgement correction, three subsequent full runs passed. A
later run during simultaneous stress tests again left Alpha 13 at the original
server position; an isolated rerun passed all variants. The cause is not
established, so this movement path remains potentially intermittent. In the
latest test a Beta Nether mob spawn exposed an unsupported packet in the test
client itself; after adding bounded metadata parsing and framing tests, an
isolated rerun passed, including the Nether chunk and block update. The synthetic
clients send only scripted packets: rendering, complete gameplay, other world
generation and authentication interoperability were not tested. In particular,
modern Y below 0 or above 127 is not generally translated into a playable
legacy world, even though the movement cache can retain those coordinates.

Before treating Alpha as supported, the adapter needs real-client/server tests,
full gameplay and inventory translation, block/item reconciliation, entity and
window support, error handling, and verified authentication interoperability.
Protocols 13/14 and 1–5 were added using ViaLegacy packet definitions and translators as
a reference. The short login, block registry and animation assumptions were
also compared with partial Alpha 1.2.2 client sources and a modified Alpha
1.1.2_01 client and an Alpha 1.0.16 browser port; these are not verified
original builds. No real Alpha 1.0.15–1.1.x,
1.2.0–1.2.2 or protocol 5 client/server has been tested, and shared block,
entity and inventory assumptions need independent verification. Other
Alpha/Beta releases and release versions through 1.6.4 require their own reverse adapters and protocol verification; they are not
supported by the Alpha route.

## Scope of further protocol work

The goal of covering earlier Alpha, the remaining Beta versions and releases up
to 1.6.4 is not implemented. ViaLegacy contains useful historical packet
definitions, but its translators are designed primarily for newer clients on
older servers, not the reverse direction needed here. Adding each group needs
independent framing, packet/state conversion and compatibility tests; simply
accepting its version number is unsafe. Protocol numbers also recur across
historical protocol types, and some releases share a number despite wire
differences, so routing cannot rely on the number alone. In particular, the
current detector does not provide a release 1.6.4 adapter. The Alpha route
rejects other recognized login versions rather than treating them as compatible; the separate Beta route is not a general pre-1.7 adapter either.

Additional historical references: [ViaLegacy Alpha 1.2.2 translator](https://github.com/ViaVersion/ViaLegacy/tree/main/src/main/java/net/raphimc/vialegacy/protocol/alpha/a1_2_2toa1_2_3_1_2_3_4),
[partial modified Alpha 1.2.2b client](https://github.com/LiEnby/a1.2.2b-hacked-client)
and [modified Alpha 1.1.2_01 client](https://github.com/Toriiiiiiiiii/Alpha-Advanced)
and [Alpha 1.0.16_02 browser port](https://github.com/EaglerPorts/a1.0.16_02).
These sources are references, not proof of vanilla behavior.

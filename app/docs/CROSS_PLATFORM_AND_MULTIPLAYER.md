# Cross-platform saves and multiplayer

## Shared code

The `core` module contains the simulation, the order rules, the per-seat views, and the network sessions. Android uses Jetpack Compose and Room. The desktop app uses Swing. Both clients call the same `Tables` API.

The desktop client provides host and guest lifecycle controls, required battle, invasion, and event decisions, and strategy turn completion. Its minimal order palette does not include every strategic order available on Android.

## Local saves

A local save contains the complete `GameState`. Android can export this JSON to the clipboard. The desktop app writes it to a file. The save format and the hotseat handoff rules remain separate from the network protocol.

Only an offline player or the playing host can save or export a campaign. The offline title screen cannot be manually saved. A guest cannot save, load, import, or export a seat view. An open online table blocks loading and importing on both clients. Host exports come from `HostedTable.snapshotForLocalSave()`, never from the UI-local view adapter.

## Online authority

The playing host owns the complete world. A guest sends a closed set of `Order` values. The orders cover empire settings, research, blueprints, colonies, fleets, diplomacy, combat, invasions, events, and turn completion. Custom blueprint creation and queueing are separate orders. The host derives blueprint IDs and stats.

The host applies orders on one serialized owner. It checks the live connection binding, seat, sequence, revision, decision owner, and game rules. A socket reader cannot mutate UI state. A guest never submits a `GameState`.

Each accepted order produces a new `SeatView` for every recipient. A view contains public contact cards and navigation beacons, the recipient's private state, surveys, current observations, and owned decisions. It does not contain rival research, build queues, routes, or private resources. Loss of sensor coverage stops live biome and ownership updates while preserving historical surveys. Views are not compressed.

## Direct games

A direct host creates a new TLS identity for each session. The host chooses a vacant seat and creates a private invitation. The invitation contains the protocol version, a concrete endpoint, the full certificate SHA-256 pin, a generated one-use ticket, the proposed seat, and an expiry. The room label is cosmetic.

The guest pastes the invitation. Standard JSSE TLS verifies the exact certificate pin during the handshake. The guest then presents the ticket. The host must explicitly approve the application before the guest receives a lobby or a seat. A blank label, a display name, or a discovery result grants no access.

UDP and Android NSD advertise only a label and an endpoint. These results are untrusted hints. Selecting one does not connect to a room. Joining always requires the private invitation.

Direct TLS protects traffic between the guest and the playing host without a relay.

## Trusted relay games

The relay accepts outbound TLS connections from the host and guests. Both pin the relay certificate. Generated room credentials authenticate transport membership. The per-seat ticket and host approval still control game admission.

A relay host also needs the 32-byte creator credential from the relay's hex-encoded `creator.key` file. This host-only capability authorizes room creation. Guests never receive it and do not need it to join. Share the file only with authorized hosts through a private channel. Anyone who obtains it can create rooms on that relay.

The Android and desktop hosting dialogs accept the 64 hexadecimal characters from `creator.key`. They do not save this input. Do not paste the credential into chat, invitations, shell commands, or logs. Keep `creator.key` readable only by its owner and the relay process.

TLS terminates at the relay. **The relay can read or alter commands, chat, and per-seat views that it routes.** Relay mode provides neither end-to-end secrecy nor end-to-end integrity from the relay operator. Use direct mode when this trust is unacceptable. The relay does not run game rules or authorize orders.

A connection has one role and one room. Owner loss dissolves the room. Guest loss removes only that guest. The relay never promotes a guest to host. Rejoining requires a fresh invitation and approval. An invitation is a bearer credential until its game ticket expires. A rejected holder can still consume relay transport slots briefly, so share invitations only with the intended player.

## Run a relay

The relay needs a persistent private key and certificate. Set a password in `ORION_RELAY_PASSWORD`, then create a PKCS#12 identity:

```sh
export ORION_RELAY_PASSWORD='a-long-private-password'
java -jar server.jar --init --keystore /private/orion/relay.p12 --creator-key /private/orion/creator.key
```

The command prints the certificate SHA-256 fingerprint and creates `creator.key` as 64 hexadecimal characters. Share that fingerprint with hosts through a private channel. Do not share the key store or its password. The creator credential requires the separate private channel described above.

Start the relay on a concrete address:

```sh
java -jar server.jar --keystore /private/orion/relay.p12 --creator-key /private/orion/creator.key --bind 192.0.2.10 --port 49490
```

`--version` prints the supported protocol major version. `--password-env NAME` selects a different environment variable for the key-store password. Rotating the certificate requires new trusted relay configuration and new invitations.

## Limits and lifecycle

Protocol version 2 rejects old snapshot peers without a compatibility fallback. Frames have direction-specific size limits. The reader checks the declared length before allocating the body. Handshake, frame, idle, connection, room, command, chat, mailbox, and writer queues have fixed limits. Slow or abusive peers lose their own connections.

Closing or rehosting a table invalidates its generation, closes its listener and accepted sockets, and cancels its readers, writers, timers, and callbacks. Old invitations and move handles cannot affect a new session. There is no plaintext fallback, trust-all manager, custom encryption, nested TLS, or guest state decoder.

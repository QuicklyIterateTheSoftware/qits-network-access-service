# qits-network-access-service

Who may reach the platform's private network through the **WireGuard gateway** (`qits-gateway`),
and as which tunnel address. This service owns the WireGuard peers — a person's devices and the
qits-system targets (nodes) that joined — allocates their addresses in the tunnel network, renders
their configs, and announces every registration and revocation on qits-events. The gateway reports
itself (`PUT /private-edges/qits-gateway`) and long-polls the peers it must hold.

The application is `qits-network-access` (wire alias `dev-qits-network-access`), image
`qits/qits-network-access`, served at `https://network-access.qits.<domain>/`: the API under
`/network-access/api`. The management page is in qits-landing-app. Epic qits-1977; the design pages are on that epic's dossier
(`design-names-and-values`, `qits-network-access-service`).

```
 landing app / qits CLI ──tunnel──▶ qits-gateway ──▶ qits-network-access (PRIVATE)
                         (wg 100.96.0.1/24)   │  ▲      │ owns na_peer / na_node / na_private_edge
                                              │  └──────┤ PUT /private-edges/qits-gateway (its report)
                                              └────────▶│ GET /private-edges/qits-gateway/peers (long poll)
                                                        ▼
                                                  qits-events (PeerRegistered, PeerRevoked)
```

## Why it is private

`exposure: private` in `.config/qits/deployments.yml` since qits-2740 (umbrella qits-2737; Firefox
breaks on mixed public and private hosts, qits-2736). The owner reversed the earlier ruling that this
service must survive a private-edge fault (2026-11-28): until qits-2749 (onboarding) ships, a device
or a node with no tunnel yet joins by hand, below. Every door still takes a bearer; there is no
anonymous door (`/network-access/q/health` is the platform's own).

## Joining by hand

For a device or a node with no tunnel yet, until qits-2749 replaces this path:

1. SSH to the platform server, and publish this service on the server's loopback with a throwaway
   container on the attachable `qits-private` overlay (`<env>` is `dev` on this estate; the
   service listens on Quarkus' default 8080):

       docker run --rm -d --name na-join --network qits-private -p 127.0.0.1:18080:8080 \
         alpine/socat TCP-LISTEN:8080,fork,reuseaddr TCP:<env>-qits-network-access:8080

2. On the joining machine, forward that port: `ssh -N -L 18080:127.0.0.1:18080 <server>`.

3. A **workstation** runs `qits network-access up --network-access-url http://127.0.0.1:18080`
   (or sets `QITS_NETWORK_ACCESS_URL`); the CLI takes an `http` URL as given. The CLI must already
   be signed in: qits-idp is private too, so `qits login` cannot reach it from a machine with no
   tunnel. A device with no tunnel and no sign-in is registered from a device that is connected,
   on the page (below; the key is made in the browser). Its config is downloaded there, or printed
   with `qits network-access config --peer <id>`, and copied over.

   A **node** follows qits-system-service's README
   ["Installing a target without a tunnel"](https://github.com/QuicklyIterateTheSoftware/qits-system-service#installing-a-target-without-a-tunnel):
   its install line also needs `install.sh` from qits-system, so it forwards both services' own
   TLS ports there (`target-join-system`, `target-join-na`), each with the real certificate,
   instead of `na-join`.

   If only the join failed (the install line warns and installs the runner without the tunnel),
   run the helper's join yourself through `na-join`, since the rendered install line carries the
   public `https` URL (qits-runner-javalib's `InstallScript` renders nothing else):

       curl -fsSL -H "Authorization: Bearer $TOKEN" -o /usr/local/bin/qits-node-tunnel \
         http://127.0.0.1:18080/network-access/api/nodes/qits-node-tunnel
       chmod 0755 /usr/local/bin/qits-node-tunnel
       QITS_SYSTEM_RUNNER_REGISTRATION_TOKEN="$TOKEN" qits-node-tunnel join \
         --url http://127.0.0.1:18080/network-access --target <target id> --name <name>

   `$TOKEN` is the target's registration token; the helper accepts `http` (`joinURL` in
   `access-client/cmd/qits-node-tunnel/join.go`).

4. Once the tunnel is up (`qits network-access status`, or `systemctl status qits-node-tunnel`),
   `docker rm -f na-join` on the server. From then on every call goes through the tunnel.

The registry is private as well (qits-2747), so a workstation's Docker daemon cannot pull the
companion image on its own. `up` therefore downloads nothing when the image is already present, and
with an older companion running it fetches the new image through that companion itself and loads it
with `docker load` (qits-2810). With no companion at all, load the image by hand first, then run `up`:

    ssh <server> docker save <image> | docker load

## The page

The page a person manages their devices on — register one with a key generated in the browser,
download its config or scan it as a QR code, revoke it — is in qits-landing-app. This service serves
the API only, and nothing at `/`. `PackagedSurfaceIT` proves an unknown path is a 404.

## The tunnel

| What | Value |
|---|---|
| Tunnel CIDR | `100.96.0.0/24` (`qits.network-access.tunnel.cidr`) |
| The gateway, also the tunnel DNS server | `100.96.0.1` |
| Peer addresses | `100.96.0.10`–`100.96.0.254` (`qits.network-access.tunnel.first-host=10`); `.2`–`.9` reserved |
| Peer side | `AllowedIPs = 100.96.0.1/32`, then the gateway's `routedCidrs` once it reports them (`100.96.0.1/32, 10.231.0.0/20`), no `PersistentKeepalive` (the companion and the node helper keep their own 25 s keepalive instead; see below) |
| Split DNS | the zone `${QITS_DOMAIN}`, as `~wohlben.eu` |

The endpoint, port, MTU and the gateway's key are whatever the gateway **reported** (stored in
`na_private_edge`); nothing about the gateway is configured here.

**Allocation** (`PeerAddresses`): the lowest address of the pool no ACTIVE peer holds, read inside
the insert's transaction. Two registrations racing for one address are settled by the partial unique
index `na_peer_active_tunnel_ip`; the loser is retried in a new transaction (`PeerRegistry`). A full
pool (245 ACTIVE peers) is `409 the tunnel address pool is exhausted`. A revoked peer's address is
free again at once.

## The data

`domain/src/main/resources/db/networkaccess/migration/V1__network_access.sql`, diagram in
`docs/database/`:

- `na_peer` — one WireGuard peer, DEVICE or NODE. Never deleted: revocation flips `status` to
  REVOKED with `revoked_at`, `revoked_by` and `revoke_reason` (REVOKED, USER_DELETED, NODE_DELETED,
  REPLACED). Among ACTIVE rows a public key, a tunnel address and a node's peer are unique, and so
  is a device's name per owner.
- `na_node` — a qits-system target that joined, keyed by the target's id.
- `na_private_edge` — what each application last reported through `PUT /private-edges/{application}`
  (`routed_cidrs`, V2, qits-3259). `event_id` was the event of the retired private edge's
  `PrivateEdgeAnnounced`; V5 (qits-3261) deleted the rows that had one, and nothing writes it.
- `na_peer.config_routed_cidrs` (V3) — the routed networks the peer's last served config, app
  config, tunnel answer or join answer carried; `configCurrent` compares it with the reported row's.
- `na_peer.management` (V4, qits-3503) — who keeps the peer's config current, set when it is made:
  `PLATFORM` for a NODE (its runner daemon), `CLI` for the companion of `qits network-access up`
  (the CLI brings it onto each new config), `MANUAL` for a config a person downloaded (a person
  downloads it again). V4 made every older DEVICE `MANUAL`: nothing stored told a companion from a
  phone. The CLI claims its own device (`POST /peers/{id}/claim`) on its next `up` or `status`.
- `na_peer.enrolled` (V6, qits-4229) — true for a device qits-onboarding registered for its owner
  (`POST /enrollments`); only such a device can be handed to another owner
  (`POST /enrollments/{peerId}/owner`). False for every other peer.

**Which row.** Configs and tunnel answers use the `qits-gateway` row when the gateway has
reported, however old it is; else the newest row by `announced_at` of another application that
reported for itself. Since the private edge is retired (qits-3261) only the gateway reports, so in practice
every config names the gateway. A report is validated: the
addresses are IPv4 inside `tunnelCidr`, `domain` is a DNS name, `publicAddress` an IP literal or
a host name, and each routed CIDR is an IPv4 network (/8 to /32) that overlaps neither the tunnel
network nor another routed one. No value may hold whitespace, a control character, `;`, `#` or `=`
(the key is strict base64 instead), because the values reach configs and a wg-quick `PostUp`
line. `PeerConfig` checks the stored row again and answers 409 rather than render a bad value.
Until the gateway reports, a config, tunnel answer or join is 409.

**Who may report.** Only the application's own service client: subject `<env>-<application>`
with the groups `qits:system` and `clients/<subject>` (qits-auth-core's `WorkloadPrincipal`), and
no `act` claim. The application comes from the path; nothing is configured.

**The peer poll** answers within a second of a change: a write signals the waiting polls after
its commit (`PeerChanges`), and a waiting poll reads again every second, which catches a change
another replica made. The revision is a hash of the answer's fields, the same on every replica.

A device's **owner** is the caller's `sub`: for a person, the idp user id that `UserDeleted` names;
for a desk or a service, that client's id, which no `UserDeleted` matches (revoked by hand only).
**No private key ever reaches this service**: a device generates its key where it is used.

## The doors (`/network-access/api`)

| Door | Answer | Roles |
|---|---|---|
| `GET /peers?kind=&management=&status=&owner=` | the peers, newest first; `owner=me` is the caller's `sub`. Each peer's `configCurrent` is false while the gateway routes networks its last served config did not carry: it must import again | read |
| `GET /peers/{id}` | one peer | read |
| `POST /peers` `{name, publicKey, management?}` | 201, a DEVICE peer owned by the caller, `management` `CLI` or `MANUAL` (the default); 400 bad name/key/management; 409 duplicate key, name, or full pool | write |
| `POST /peers/{id}/claim` | 200, the caller's device now `CLI`; idempotent; 403 another person's device; 409 a node or a revoked peer | write |
| `POST /peers/{id}/revoke` | 200, the peer REVOKED (reason REVOKED); idempotent | write |
| `GET /peers/{id}/config` | `text/plain`, the `wg-quick` config; 409 until the gateway reported | read |
| `GET /peers/{id}/app-config` | `text/plain`, the WireGuard apps' config (Android, iOS, macOS, Windows); 409 until the gateway reported | read |
| `GET /peers/{id}/tunnel` | `{peerId, tunnelIp, edge: {publicKey, publicAddress, listenPort, dnsAddress, tunnelCidr, mtu, domain, routedCidrs?}}`, the companion's input; `routedCidrs` only when the gateway routes networks | read |
| `GET /nodes`, `GET /nodes/{targetId}` | joined nodes with their ACTIVE peer | read |
| `POST /nodes/{targetId}/join` `{name, publicKey}` | 200, the node's tunnel answer (as `/peers/{id}/tunnel`); 403 another target's token; 409 no gateway report yet, a key another peer holds, or a full pool; 503 qits-system unreachable | write, or `qits:target-runner-registration` (checked) |
| `GET /nodes/{targetId}/tunnel` | the node's tunnel answer (as the join's), for its `tunnel.json` to follow the gateway; 403 another target's token or runner; 404 no such node or no active peer; 409 no gateway report yet | read; `qits:target-runner-registration` (checked as the join); or `qits:target-runner` whose idp claims `context_kind=target-runner` and `context_id=<targetId>` name this target (403 otherwise, and for a token without `context_id`) |
| `GET /nodes/qits-node-tunnel` | `application/octet-stream`, the static helper a node's install line runs; `ETag` is its SHA-256, `X-Qits-Version` this service's version, a matching `If-None-Match` is 304 | read, `qits:target-runner-registration`, or `qits:target-runner` (the node's system runner keeps the helper current, qits-2385) |
| `GET /companion` | `{image: "registry.qits.<domain>/qits/qits-network-access", version, entrypoint: "/work/companion/qits-access-companion", user: "65532:65532"}`, this service's own image and version | read |
| `GET /private-edge` | the reported row configs are rendered against (below), or 404; `routedCidrs` only when it routes networks | read |
| `PUT /private-edges/{application}` `{publicKey, publicAddress, listenPort, tunnelAddress, tunnelCidr, dnsAddress, mtu, domain, routedCidrs, reportedAt}` | 204, stored at this server's time (`reportedAt` is only logged); 400 a field missing or wrong; 403 a caller that is not the application's own service client | `qits:system`, as `<env>-<application>` |
| `DELETE /private-edges/{application}` | 204, the row is deleted and configs render against the next row (the rollback of the gateway cutover deletes `qits-gateway`, so configs render against the next row, or answer 409 when there is none); 400 not a DNS label; 404 no such row | `qits:admin`, `qits:system` |
| `GET /private-edges/{application}/peers?after=<revision>&wait=25s` | `{revision, peers: [{peerId, kind, name, publicKey, tunnelIp}]}`, the ACTIVE peers by id; with `after` equal to the current revision it waits up to `wait` (at most 30 s) for a change, and the same revision after the wait means none | `qits:system` |
| `POST /enrollments` `{ownerUserId, name, publicKey, management?}` | 201, the new ACTIVE DEVICE's tunnel answer (as `/peers/{id}/tunnel`), owned by `ownerUserId`, marked `enrolled`, `createdBy` qits-onboarding's client; `management` `MANUAL` (the default) or `CLI`; the same validation, uniqueness, allocation and `PeerRegistered` as `POST /peers`; 400 bad owner/name/key/management; 409 `{"error":"taken"}` duplicate key, name, or full pool; 503 `{"error":"no-edge"}` no edge has reported yet (retry); 403 any other caller | `qits:system`, as qits-onboarding's own client (`<env>-qits-onboarding`, `qits.network-access.onboarding-application`), no `act` claim |
| `POST /enrollments/{peerId}/owner` `{ownerUserId}` | 200, the peer now owned by `ownerUserId` (logged at INFO, old and new owner; no event); idempotent; 409 `{"error":"not-enrolled"}` for anything but an ACTIVE `enrolled` DEVICE (an unknown id included), `{"error":"taken"}` when the new owner already has an active peer of that name; 400 bad owner; 403 any other caller | as `POST /enrollments` |

- **read**: `qits:admin`, `qits:admin-agent`, `qits:desk-admin`, `qits:desk`, `qits:agent`,
  `qits:system`. A config holds no secret, so it is a read.
- **write**: the same without `qits:agent` (403).

**The node join.** A node's registration token (`qits:target-runner-registration`) is asked about at
qits-system — `POST /system/api/targets/{id}/registration-check {subject: <the token's sub>}`, with
this service's own `qits` client bearer (`system/RegistrationCheck`) — and only a 200 naming this
very target admits it; qits-system's target name then names the node. The write set skips the check
(an operator's repair) and names the node by the body. Then: the node row is upserted; an ACTIVE
peer of the node under the same key is answered unchanged (a re-run of the install line); otherwise
the old peer is revoked `REPLACED` and a new NODE peer registered, keeping the node's last address
when it is free. Nothing is written before the gateway reported itself (409).

Names are DNS labels (`^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$`); a public key is 44 characters of
base64 decoding to 32 bytes.

**The config** (`PeerConfig.render`) has no `DNS =` line, deliberately: wg-quick would send every
query to the tunnel resolver, and a Linux client keeps the internet's names off the tunnel with split
DNS, set with `resolvectl` in `PostUp`. `<PRIVATE_KEY>` is literal; the client replaces it. Nor does
it carry `PersistentKeepalive`: the gateway never starts a connection to a peer, so the
client's own packets hold its NAT mapping open.

**The apps' config** (`PeerConfig.renderApp`) is the same tunnel for the WireGuard apps, which run
no `PostUp`/`PreDown` and (Android, iOS) refuse an interface key they do not know at import: no
hooks, no Linux hint, and a `DNS = <dnsAddress>` line instead. The apps have no split DNS, and the
tunnel resolver forwards names outside the zone (qits-2262), so the client keeps the internet. It
carries no `PersistentKeepalive` either, for the same reason as above — a keepalive would only wake
a phone's radio every 25 s for nothing.

The tunnel resolver (`<dnsAddress>`, 100.96.0.1) answers every routed private name's tunnel address
inside the zone; outside it, it forwards the upstream's answer unchanged (qits-2262), and SERVFAILs
when the upstream fails or stays silent. Public DNS now answers the tunnel address for private names
too (qits-2273), but the `DNS =` line stays: a resolver with DNS-rebind protection (dnsmasq, a
FRITZ!Box) drops answers in 100.64.0.0/10, and the tunnel resolver is not affected. A browser
reaching the private apps from the public landing app (`qits.<domain>`) also needs Chrome's
local-network permission, which the landing app asks for (qits-2297); DNS alone is not enough.

## The events

Published through `QitsEventBus` in the transaction that writes the row, after its flush:

| Event | Payload |
|---|---|
| `PeerRegistered` | `peerId, kind, peerName, publicKey, tunnelIp, ownerUserId` + `ownerName` (DEVICE; the username, or the client id of an agent or service client, left out when qits-idp cannot be asked), `targetId` + `targetName` (NODE; the node's name) |
| `PeerRevoked` | `peerId, kind, peerName, publicKey, tunnelIp, reason` (a re-join's `REPLACED` precedes its `PeerRegistered`) |

`eventId` and `occurredAt` travel in the envelope. The peer's label is `peerName`, never `name`:
that is `QitsEvent.name()`, the event's own name, and the library hides it from every payload. Consumers decode private wire DTOs; there is no
shared events jar.

## The consumers

Durable listeners (`bus/`), each replaying from the epoch, selecting only frames of this service's
own environment (`qits.network-access.environment`, the deployer's `QITS_ENVIRONMENT`), idempotent
under replay, and settling a frame they cannot read with a WARN instead of throwing:

| consumerId | Event (publisher) | Effect |
|---|---|---|
| `network-access-user-deleted` | `UserDeleted` (qits-idp) | revoke every ACTIVE DEVICE peer whose owner is `userId`, `USER_DELETED`, by `qits-idp` |
| `network-access-target-deleted` | `TargetDeleted` (qits-system) | revoke the target's ACTIVE NODE peer, `NODE_DELETED`, by `qits-system`; set `na_node.deleted_at` |

Each decodes a private wire DTO. The payload carries neither `eventId` nor `occurredAt` (both are on
the frame) and no field called `name`.

## The node helper (`access-client/`)

A Go module (go 1.27, `golang.zx2c4.com/wireguard` at the commit of tag `0.0.20250522`, the retired private
edge's wireguard-go) built by `docker/Dockerfile`'s `access-client` stage into a static binary the service
image carries at `/work/node-tunnel/qits-node-tunnel`:

- `qits-node-tunnel join --url <base> --target <id> [--name <host>]`, as root, with the token in
  `QITS_SYSTEM_RUNNER_REGISTRATION_TOKEN`: checks systemd and `/dev/net/tun`, keeps its key in
  `/etc/qits/node-tunnel/private.key`, joins, writes `tunnel.json` and the systemd unit
  `qits-node-tunnel.service`, and enables it. Exit `0` joined, `2` usage, `3` refused or unreachable,
  `4` no systemd (the message names `/etc/wsl.conf` when the kernel is WSL's), `5` no usable
  `/dev/net/tun` (nothing is registered), `1` anything else.
- `qits-node-tunnel up` (the unit's `ExecStart`): TUN `qits0`, wireguard-go in-process, the address
  and the routes by netlink (the gateway's DNS address as a /32, then each of the gateway's
  `routedCidrs`, qits-3259), split DNS with `resolvectl` when systemd-resolved runs.

`qits0`'s MTU is the gateway's `mtu`, lowered to the link towards the gateway minus 80 (wg-quick's rule,
an IPv6 outer header's worst case) when that is smaller, and never below 576: a node whose link is
under `mtu + 80` (WSL's `eth0` at 1380) otherwise has every full-size packet refused by its own
kernel (`sendmmsg: message too long`) and TLS stalls. `up` asks the kernel for the route to the
endpoint (`ip route get`, by rtnetlink; a lower route MTU wins over the interface's), logs `qits0
mtu 1300 (edge 1380, eth0 1380 - 80)`, and keeps watching link and route events: a link that
changes later moves `qits0` with it, and wireguard-go follows. A failed measurement falls back to the
gateway's MTU with a warning. `tunnel.json` is never rewritten.

Shared code is in `access-client/internal/` (the key file, the tunnel JSON, the UAPI text and the
handshake read), and the companion below builds beside it.

How the Go code is built, tested and described (qits-3121):

- **Tests.** `./mvnw verify` runs `tools/go-qa.sh` last: `go vet` and the tests of every Go module
  here (`access-client/`, `tools/sbom/`), with gotestsum's JUnit in `.qits-reports/go-<module>.xml`
  and coverage in `.qits-reports/go-cover-<module>.out`. The java-service QA step submits both. In
  CI a missing `go` or `gotestsum` fails; elsewhere a missing `go` skips with one line.
  `-Dqits.go-qa.skip=true` skips it.
- **Modules.** The `access-client` stage downloads through the platform: GOPROXY is the registry's
  hosted Go modules, then qits-mirror's cache of proxy.golang.org, then `off`. A recipe's `GOPROXY`
  and `GONOSUMDB` build args win; otherwise both come from `QITS_DOMAIN`. The build's two secrets
  are the netrc for both hosts.
- **SBOM.** The `sbom` export also describes both Go binaries: `cyclonedx-gomod bin` (pinned in
  `tools/sbom/go.mod` as a `tool`) reads each binary's build info, standard library included, and
  `tools/sbom` merges them into the Maven SBOM. The release submits that one document.
- **Module path.** `qits.wohlben.eu/access-client` names the platform domain. A go.mod cannot
  template it, so it stays as written; changing the domain later is out of scope (epic qits-3101).

## The companion (`access-client/cmd/qits-access-companion`)

A person's way onto the tunnel from any machine with Docker: no TUN, no `NET_ADMIN`, no
`wg-quick`, no host DNS change. It is a static binary that rides **inside this service's own image**
at `/work/companion/qits-access-companion`, beside the node helper, with an empty `/state` owned by
uid 65532, mode 0700, so a fresh named volume inherits both. It is not a second image: qits-ci's
`CiReleaseConsistency` holds every docker artifact of a deployed repository to
`qits/<application>`. `GET /companion` answers the image, the version, the entrypoint and the user,
and `qits network-access up` runs it with them (`<run>` below is `docker run --user 65532:65532
--entrypoint /work/companion/qits-access-companion -v qits-network-access-companion:/state`):

    <run> --rm <image>:<version> keygen                       # prints the public key
    <run> --rm -i <image>:<version> configure < tunnel.json
    <run> -d --name qits-network-access-companion --restart unless-stopped \
      -p 127.0.0.1:47813:47813 <image>:<version> run

`run` also takes `--advertise` (default `127.0.0.1:47813`, env `QITS_COMPANION_ADVERTISE`): the
host-side address a browser's PAC file is told to use, since `0.0.0.0:47813` — what the proxy binds
inside the container — means nothing outside it. The default matches the `-p` above; pass
`--advertise` only when the publish differs.

`run` also takes `--link-mtu` (env `QITS_COMPANION_LINK_MTU`): the host link's MTU as the CLI
measured it, since the container's own `eth0` is docker's bridge, not the link the encrypted UDP
leaves the host by. The tunnel's MTU is the same rule as the node helper's — the gateway's, lowered to
the link's minus 80, at least 576 — logged as `mtu 1300 (edge 1380, host link 1380 - 80, as passed
by the CLI)`; with no value, or one that is not an integer in 576..9000 (a warning, never a
failure), the host link is unknown and the gateway's MTU is used. The known limit: the container runs
`--restart unless-stopped`, so its value is the one measured at the last `qits network-access up`; a
host link that shrinks later needs `up` again.

- **`keygen`** creates `/state/private.key` (0600) if it is absent and prints the base64 **public**
  key; it never prints the private one, and a second call prints the same key. An unreadable key
  file is an error, never replaced.
- **`configure`** reads the `GET /peers/{id}/tunnel` answer on stdin, validates it
  (`internal/tunnel`) and writes `/state/tunnel.json`.
- **`run`** brings up wireguard-go on gVisor's netstack (`golang.zx2c4.com/wireguard/tun/netstack`,
  the same wireguard-go commit as the node helper; gVisor at the version that commit requires):
  `Address = tunnelIp`, the gateway as the only peer at `publicAddress:listenPort`, `AllowedIPs =
  dnsAddress/32` plus each of the gateway's `routedCidrs`, the answer's MTU lowered for `--link-mtu`, keepalive 25. In front of it, on `0.0.0.0:47813` (docker
  publishes it to `127.0.0.1` only):

| Request | Answer |
|---|---|
| `CONNECT host:443` / `host:80`, `host` in the zone (`edge.domain`) | resolved by asking `dnsAddress:53` **through the tunnel** (UDP, TCP on truncation); an answer inside `tunnelCidr` or a routed network (`routedCidrs`) is dialled through the tunnel (`route=tunnel`), any other answer directly from the container by that address (`route=direct`). A name the tunnel cannot resolve is 502 — never retried through the container's resolver |
| `CONNECT host:443` / `host:80`, any other host | dialled directly, through the container's own resolver (`route=direct`) |
| `CONNECT` an IP literal | through the tunnel when inside `tunnelCidr` or a routed network, else directly |
| `CONNECT` any other port, any other method, an absolute-form (forward-proxy) request | 405, `Allow: CONNECT` — this is no open proxy |
| `GET /healthz` | `{peerId, tunnelIp, lastHandshake, endpoint}`; 200 when the device's last handshake (`IpcGet`'s `last_handshake_time_*`) is within 3 minutes, else 503 (`lastHandshake: null` before the first) |
| `GET` / `HEAD /proxy.pac`, origin-form | 200, `Content-Type: application/x-ns-proxy-autoconfig`, `Cache-Control: no-store`; a `FindProxyForURL` that sends every host in the zone (`.qits.<domain>`, and the bare `qits.<domain>`) to `PROXY <advertise>`, `DIRECT` otherwise, falling back to `DIRECT` if the companion is unreachable. `HEAD` answers the same headers with no body. Names no private host — a browser, not just the CLI, can now point its proxy auto-config at this URL. A zone that is not a bare `[a-z0-9.-]` name (there should be no such config) is 500, never spliced into the script unescaped |

One log line per request — `CONNECT host=<host:port> route=tunnel|direct status=<code>` — and
never a key. An upstream that cannot be dialled is 502.

The tests (`go test ./...`) cover the routing with a fake resolver and fake dialers (in-zone tunnel
answer, in-zone public answer, out of zone, IP literals, an unresolvable in-zone name), the 405
refusals, the healthz states, the `/proxy.pac` body (content type, `HEAD`'s empty body, a refused
unusable zone, an absolute-form `GET` still 405), `--advertise`'s default/override/env fallback, `--link-mtu`'s parsing and the MTU it chooses,
keygen persistence and `configure`'s validation, plus one end-to-end test with two in-process
netstack devices over loopback UDP: a stand-in gateway at `100.96.0.1` answering DNS and echoing on
`:443`, and the companion's own device, at the MTU a 1380 host link lowers it to.

It is built in docker/Dockerfile's `access-client` stage with the node helper, and
released with the service image by the packaged java-service recipe; there is no release step of its
own. The entrypoint and user in `application.properties` (`qits.network-access.companion.*`) move
together with the Dockerfile's runtime stage.

## Direct ingress (qits-3260)

The service takes its callers itself with `qits-ingress-core` (`tls: wildcard` and `ingress: direct`
are set); the edges are retired (qits-3261). How the two switches behave:

| `deployments.yml` | What happens |
| --- | --- |
| no `tls` key | Plain HTTP on 8080, no gate. It worked only behind an edge. With the edges retired, it is no longer an option. |
| `tls: wildcard` alone | The deployer hands over the platform certificate. At run time the library turns on TLS on 443 (`certificate_reload: restart`), the gate on 8080 and 443, CORS, 421 for a TLS request to another name, and a 5 s shutdown delay. This was the step while an edge still owned the name; now `ingress: direct` is the only mode. |
| `tls: wildcard` and `ingress: direct` | The cutover: qits-dns points the name at the service. Nothing changes inside it. |

**The gate** accepts a `qits-platform` JWT, a `qits_tok_` (as a bearer or a Basic password,
introspected at idp with this service's own idp client), `Basic oauth2:<JWT>` and a Basic client id
and secret. The routes always see `Authorization: Bearer <JWT>`, so `@RolesAllowed` judges as
before. Without a credential only `/network-access/q/health/*` answers, and the paths below; anything else is
401. If idp cannot be reached, the answer is 503. Inbound `X-Qits-*` headers are dropped unless the
caller holds a `qits:system` JWT.

**No anonymous path; session paths for swagger-ui.** `/network-access/q/swagger-ui` and
`/network-access/q/openapi` open with the `qits-session` cookie alone, as the retired edge let them. Tunnels
that are up do not pass this service: a 401 here stops joins and peer updates, not traffic.

**What the native image resolves.** A native image reads `application.properties` (and
`META-INF/microprofile-config.properties`) at ordinal 0; the JVM build at 250. A line there for one
of the library's keys could hold in every test and not ship. `NativeConfigResolutionTest` resolves
the configuration the way the native image does and fails on such a line.

**Every caller, proven on 8080 and 443** (`ingress/IngressCallersTest`), in the credential form its
code sends:

| Caller | Credential | What the test does |
| --- | --- | --- |
| qits-gateway's peer follower (`GET /private-edges/{application}/peers`, a long poll of up to 30 s) | its client-credentials JWT (`qits:system`) | a read, then a 1 s long poll held by the route, through the gate |
| qits-bootstrap's host join and qits-system's join (`POST /nodes/{targetId}/join`, wire alias) | `qits:system` JWT | reaches the route |
| A node's install line and qits-node-tunnel | the target's registration `qits_tok_` | `GET /nodes/qits-node-tunnel` reaches the route |
| The system runner (`GET /nodes/{targetId}/tunnel`) | its target-runner JWT | reaches the route |
| The landing app | a person's JWT, from the landing origin | CORS preflight and the peer list |
| The `qits` CLI and its MCP service | a person's JWT; a `qits_tok_` | the peer list |
| A signed-in browser (`api-docs`) | `qits-session` cookie | swagger-ui and the API document; the API stays refused |
| The deployer's probe | none | `/network-access/q/health/ready`; everything else is 401 |

The gate's idp calls are in the idp pact, made by the library's own `IdpCalls` in
`IngressIdpPactTest`.

**Revert:** delete `tls: wildcard`, or set `QITS_INGRESS_TLS_ENABLED=false` with `qits deployments
settings set` and deploy again.

## Building

`./mvnw verify` on a clone alone, with the platform Maven repository reachable. No docker: the suite
spawns real postgres binaries (zonky) as a child process. See `AGENTS.md`.

# qits-network-access-service

Who may reach the platform's **private edge**, and as which tunnel address. This service owns the
WireGuard peers — a person's devices and the qits-system targets (nodes) that joined — allocates
their addresses in the tunnel network, renders their configs, and announces every registration and
revocation on qits-events, which `qits-edge-private` applies to its `wg0` live.

The application is `qits-network-access` (wire alias `dev-qits-network-access`), image
`qits/qits-network-access`, served at `https://network-access.qits.<domain>/`: the management page
at `/`, the API under `/network-access/api`. Epic qits-1977; the design pages are on that epic's dossier
(`design-names-and-values`, `qits-network-access-service`).

```
 the page at / / qits CLI ──tunnel──▶ private edge ──▶ qits-network-access (PRIVATE)
                                                      │ owns na_peer / na_node / na_private_edge
                                                      │ publishes PeerRegistered, PeerRevoked
                                                      ▼
                                                  qits-events ──▶ qits-edge-private (wg0 100.96.0.1/24)
```

## Why it is private

PRIVATE since qits-2740 (umbrella qits-2737; Firefox mixed hosts, qits-2736): `.config/qits/deployments.yml`
now carries `exposure: private`. Owner ruling 2026-11-28 reverses the earlier ruling that this
service must survive a private-edge fault — the reason it used to be the one deployment kept public.
Until qits-2749 (onboarding) ships, a device or a node with no tunnel yet joins by hand over SSH
instead; see "Joining by hand" below. Every door still takes a bearer; there is no anonymous door
(`/network-access/q/health` is the platform's own).

## Joining by hand

For a device or a node with no tunnel at all yet — the gap qits-2749 (onboarding) is meant to
close. Until then:

1. SSH to the platform server.

2. Publish this service on the server's own loopback with a throwaway container on the attachable
   `qits-private` overlay:

       docker run --rm -d --name na-join --network qits-private -p 127.0.0.1:18080:8080 \
         alpine/socat TCP-LISTEN:8080,fork,reuseaddr TCP:<env>-qits-network-access:8080

   `<env>` is the environment — `dev` on this estate, so the wire alias is
   `dev-qits-network-access`. The target port, `8080`, is Quarkus' plain default: there is no
   `quarkus.http.port` in `service/src/main/resources/application.properties` (checked — the file
   sets `quarkus.http.non-application-root-path` and nothing that moves the listener), so the
   service answers there.

3. From the joining machine, over SSH to the same server:

       ssh -N -L 18080:127.0.0.1:18080 <server>

   Then, for a **workstation**:

       qits network-access up --network-access-url http://127.0.0.1:18080

   (or `QITS_NETWORK_ACCESS_URL=http://127.0.0.1:18080`). `PlatformUrls.resolve`
   (qits-platform-access-monorepo) puts no scheme check on `--network-access-url` or
   `QITS_NETWORK_ACCESS_URL` at all — it only trims the value — so the loopback `http://` URL is
   taken exactly as given.

   For a **node**, the rendered install line will not take this URL unedited: the install script
   is rendered server-side by qits-system from qits-runner-javalib's template
   (`runner-install.sh.tmpl`'s `{{NETWORK_ACCESS_URL}}`), and the Java that fills it
   (`InstallScript.NETWORK_ACCESS_URL` in qits-runner-javalib) refuses to render the placeholder at
   all unless the value is `https://…` — the rendered *shell script* itself has no such check,
   only a charset belt (`require()`). Two honest ways around that:

   - download the install line as usual, then edit the downloaded script's filled-in
     `url='https://network-access…'` line to `url='http://127.0.0.1:18080'` before piping it into
     `sh` — nothing past that point in the script cares which scheme it is;
   - or skip the install script's own `join_network` and run the node helper's join directly:

         curl -fsSL -H "Authorization: Bearer $QITS_SYSTEM_RUNNER_REGISTRATION_TOKEN" \
           http://127.0.0.1:18080/network-access/api/nodes/qits-node-tunnel \
           -o /usr/local/bin/qits-node-tunnel
         chmod 0755 /usr/local/bin/qits-node-tunnel
         QITS_SYSTEM_RUNNER_REGISTRATION_TOKEN=<token> \
           qits-node-tunnel join --url http://127.0.0.1:18080/network-access \
           --target <target id> --name <name>

     The Go helper's own flag parsing (`joinURL` in `access-client/cmd/qits-node-tunnel/join.go`)
     refuses only a `--url` whose scheme is neither `https` nor `http`, so
     `http://127.0.0.1:18080/network-access` is accepted outright — no edit needed there.

4. Once the tunnel is up (`qits network-access status` for a workstation, `systemctl status
   qits-node-tunnel` for a node), remove the throwaway container on the server:

       docker rm -f na-join

From then on the companion-based CLI, or the node helper's own `qits-node-tunnel up`, reaches
network-access through the real tunnel like every other caller; this loopback detour is only for
the one call that stands the tunnel up in the first place. qits-2749 is expected to replace this
whole path with something that does not need an operator at an SSH prompt.

**If the companion's image registry is also private by the time you read this** (raised in
qits-2747's refinement): `qits network-access up` always runs `docker pull` for the companion
image — `NetworkAccessCommand.UpCommand.execute` builds `pullArgv` from `DockerArgv.pull` and calls
`docker.run(pullArgv, ...)` unconditionally, with no check for the image already sitting in the
local docker — so a workstation that has never pulled
`registry.qits.<domain>/qits/qits-network-access:<version>` cannot finish `up` while that registry
is unreachable, even after loading the image by hand:

    curl -H "Authorization: Bearer <token>" http://127.0.0.1:18080/network-access/api/companion   # image, version
    ssh <server> docker save registry.qits.<domain>/qits/qits-network-access:<version> | docker load

This gets the image into the workstation's own docker, but it does **not** by itself make `up`
succeed: its pull is unconditional, so it still dials the registry and still fails while that host
is unreachable. It only helps once the registry's own host is reachable too — a second loopback
forward of the same shape as steps 2–3 above — or once a later ticket (tracked against qits-2747)
teaches `up` to skip the pull for an image already present. A node's install line needs the runner
image the same way while the registry is private; qits-2747 is expected to change the install line
itself to wait for the tunnel and point at this section.

## The page

The page a person manages their devices on — register one with a key generated in the browser,
download its config or scan it as a QR code, revoke it — is
[qits-network-access-frontend](https://github.com/QuicklyIterateTheSoftware/qits-network-access-frontend),
an Angular SPA nested as a submodule at `service/src/main/webui`. Quinoa builds it during
augmentation and serves it at `/` of this host (`quarkus.quinoa.*` in `application.properties`);
`/network-access` stays the wire prefix and is excluded from the SPA fallback, so a mistyped API path
is a 404, never the page. The page's own calls are same-origin, to `/network-access/api/...`, with a
bearer it obtains itself by PKCE as the `qits-spa` client; its static files are served without one,
because the edge gates the host for browsers by session.

It lives here rather than in qits-landing-app because the landing shell links to it by an external
link and nothing else needs the page to live anywhere else.

`./mvnw test` needs neither node nor the submodule (Quinoa is off in test mode). `./mvnw verify`
does: run `git submodule update --init` and `npm ci && npm run build` in `service/src/main/webui`
first. `PackagedSurfaceIT` proves the page is served at `/` and does not swallow the API.

## The tunnel

| What | Value |
|---|---|
| Tunnel CIDR | `100.96.0.0/24` (`qits.network-access.tunnel.cidr`) |
| Private edge, also the tunnel DNS server | `100.96.0.1` |
| Peer addresses | `100.96.0.10`–`100.96.0.254` (`qits.network-access.tunnel.first-host=10`); `.2`–`.9` reserved |
| Peer side | `AllowedIPs = 100.96.0.1/32`, no `PersistentKeepalive` (the companion and the node helper keep their own 25 s keepalive instead; see below) |
| Split DNS | the zone `${QITS_DOMAIN}`, as `~wohlben.eu` |

The endpoint, port, MTU and the edge's key are whatever the private edge **announced**
(`PrivateEdgeAnnounced`, stored in `na_private_edge`); nothing about the edge is configured here.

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
- `na_private_edge` — what each private edge last announced about itself.

A device's **owner** is the caller's `sub`: for a person, the idp user id that `UserDeleted` names;
for a desk or a service, that client's id, which no `UserDeleted` matches (revoked by hand only).
**No private key ever reaches this service**: a device generates its key where it is used.

## The doors (`/network-access/api`)

| Door | Answer | Roles |
|---|---|---|
| `GET /peers?kind=&status=&owner=` | the peers, newest first; `owner=me` is the caller's `sub` | read |
| `GET /peers/{id}` | one peer | read |
| `POST /peers` `{name, publicKey}` | 201, a DEVICE peer owned by the caller; 400 bad name/key; 409 duplicate key, name, or full pool | write |
| `POST /peers/{id}/revoke` | 200, the peer REVOKED (reason REVOKED); idempotent | write |
| `GET /peers/{id}/config` | `text/plain`, the `wg-quick` config; 409 until an edge announced itself | read |
| `GET /peers/{id}/app-config` | `text/plain`, the WireGuard apps' config (Android, iOS, macOS, Windows); 409 until an edge announced itself | read |
| `GET /peers/{id}/tunnel` | `{peerId, tunnelIp, edge: {publicKey, publicAddress, listenPort, dnsAddress, tunnelCidr, mtu, domain}}`, the companion's input | read |
| `GET /nodes`, `GET /nodes/{targetId}` | joined nodes with their ACTIVE peer | read |
| `POST /nodes/{targetId}/join` `{name, publicKey}` | 200, the node's tunnel answer (as `/peers/{id}/tunnel`); 403 another target's token; 409 no edge yet, a key another peer holds, or a full pool; 503 qits-system unreachable | write, or `qits:target-runner-registration` (checked) |
| `GET /nodes/qits-node-tunnel` | `application/octet-stream`, the static helper a node's install line runs; `ETag` is its SHA-256, `X-Qits-Version` this service's version, a matching `If-None-Match` is 304 | read, `qits:target-runner-registration`, or `qits:target-runner` (the node's system runner keeps the helper current, qits-2385) |
| `GET /companion` | `{image: "registry.qits.<domain>/qits/qits-network-access", version, entrypoint: "/work/companion/qits-access-companion", user: "65532:65532"}`, this service's own image and version | read |
| `GET /private-edge` | the announced edge, or 404 | read |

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
when it is free. Nothing is written before a private edge announced itself (409).

Names are DNS labels (`^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$`); a public key is 44 characters of
base64 decoding to 32 bytes.

**The config** (`PeerConfig.render`) has no `DNS =` line, deliberately: wg-quick would send every
query to the tunnel resolver, and a Linux client keeps the internet's names off the tunnel with split
DNS, set with `resolvectl` in `PostUp`. `<PRIVATE_KEY>` is literal; the client replaces it. Nor does
it carry `PersistentKeepalive`: the private edge never starts a connection to a peer, so the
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
| `PeerRegistered` | `peerId, kind, peerName, publicKey, tunnelIp, ownerUserId` (DEVICE), `targetId` (NODE) |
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
| `network-access-private-edge` | `PrivateEdgeAnnounced` (qits-edge-private) | upsert `na_private_edge` by `application`, only when the frame's `occurredAt` is newer |
| `network-access-user-deleted` | `UserDeleted` (qits-idp) | revoke every ACTIVE DEVICE peer whose owner is `userId`, `USER_DELETED`, by `qits-idp` |
| `network-access-target-deleted` | `TargetDeleted` (qits-system) | revoke the target's ACTIVE NODE peer, `NODE_DELETED`, by `qits-system`; set `na_node.deleted_at` |

Each decodes a private wire DTO. The payload carries neither `eventId` nor `occurredAt` (both are on
the frame) and no field called `name`.

## The node helper (`access-client/`)

A Go module (go 1.25, `golang.zx2c4.com/wireguard` at the commit of tag `0.0.20250522`, the edge's
wireguard-go) built by `docker/Dockerfile`'s `access-client` stage into a static binary the service
image carries at `/work/node-tunnel/qits-node-tunnel`:

- `qits-node-tunnel join --url <base> --target <id> [--name <host>]`, as root, with the token in
  `QITS_SYSTEM_RUNNER_REGISTRATION_TOKEN`: checks systemd and `/dev/net/tun`, keeps its key in
  `/etc/qits/node-tunnel/private.key`, joins, writes `tunnel.json` and the systemd unit
  `qits-node-tunnel.service`, and enables it. Exit `0` joined, `2` usage, `3` refused or unreachable,
  `4` no systemd (the message names `/etc/wsl.conf` when the kernel is WSL's), `5` no usable
  `/dev/net/tun` (nothing is registered), `1` anything else.
- `qits-node-tunnel up` (the unit's `ExecStart`): TUN `qits0`, wireguard-go in-process, the address
  and the one route by netlink, split DNS with `resolvectl` when systemd-resolved runs.

`qits0`'s MTU is the edge's `mtu`, lowered to the link towards the edge minus 80 (wg-quick's rule,
an IPv6 outer header's worst case) when that is smaller, and never below 576: a node whose link is
under `mtu + 80` (WSL's `eth0` at 1380) otherwise has every full-size packet refused by its own
kernel (`sendmmsg: message too long`) and TLS stalls. `up` asks the kernel for the route to the
endpoint (`ip route get`, by rtnetlink; a lower route MTU wins over the interface's), logs `qits0
mtu 1300 (edge 1380, eth0 1380 - 80)`, and keeps watching link and route events: a link that
changes later moves `qits0` with it, and wireguard-go follows. A failed measurement falls back to the
edge's MTU with a warning. `tunnel.json` is never rewritten.

Shared code is in `access-client/internal/` (the key file, the tunnel JSON, the UAPI text and the
handshake read), and the companion below builds beside it.

## The companion (`access-client/cmd/qits-access-companion`)

A person's way onto the private edge from any machine with Docker: no TUN, no `NET_ADMIN`, no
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
leaves the host by. The tunnel's MTU is the same rule as the node helper's — the edge's, lowered to
the link's minus 80, at least 576 — logged as `mtu 1300 (edge 1380, host link 1380 - 80, as passed
by the CLI)`; with no value, or one that is not an integer in 576..9000 (a warning, never a
failure), the host link is unknown and the edge's MTU is used. The known limit: the container runs
`--restart unless-stopped`, so its value is the one measured at the last `qits network-access up`; a
host link that shrinks later needs `up` again.

- **`keygen`** creates `/state/private.key` (0600) if it is absent and prints the base64 **public**
  key; it never prints the private one, and a second call prints the same key. An unreadable key
  file is an error, never replaced.
- **`configure`** reads the `GET /peers/{id}/tunnel` answer on stdin, validates it
  (`internal/tunnel`) and writes `/state/tunnel.json`.
- **`run`** brings up wireguard-go on gVisor's netstack (`golang.zx2c4.com/wireguard/tun/netstack`,
  the same wireguard-go commit as the node helper; gVisor at the version that commit requires):
  `Address = tunnelIp`, the edge as the only peer at `publicAddress:listenPort`, `AllowedIPs =
  dnsAddress/32`, the answer's MTU lowered for `--link-mtu`, keepalive 25. In front of it, on `0.0.0.0:47813` (docker
  publishes it to `127.0.0.1` only):

| Request | Answer |
|---|---|
| `CONNECT host:443` / `host:80`, `host` in the zone (`edge.domain`) | resolved by asking `dnsAddress:53` **through the tunnel** (UDP, TCP on truncation); an answer inside `tunnelCidr` is dialled through the tunnel (`route=tunnel`), any other answer directly from the container by that address (`route=direct`). A name the tunnel cannot resolve is 502 — never retried through the container's resolver |
| `CONNECT host:443` / `host:80`, any other host | dialled directly, through the container's own resolver (`route=direct`) |
| `CONNECT` an IP literal | through the tunnel when inside `tunnelCidr`, else directly |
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
netstack devices over loopback UDP: a stand-in edge at `100.96.0.1` answering DNS and echoing on
`:443`, and the companion's own device, at the MTU a 1380 host link lowers it to.

It is built and tested in docker/Dockerfile's `access-client` stage with the node helper, and
released with the service image by the packaged java-service recipe; there is no release step of its
own. The entrypoint and user in `application.properties` (`qits.network-access.companion.*`) move
together with the Dockerfile's runtime stage.

## Building

`./mvnw verify` on a clone alone, with the platform Maven repository reachable. No docker: the suite
spawns real postgres binaries (zonky) as a child process. See `AGENTS.md`.
